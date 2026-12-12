#requires -Version 5.1
<#
.SYNOPSIS
  Builds and starts the FitnessAnalyzer cloud-server MVP on the local machine.

.DESCRIPTION
  Local-development helper only. It never deploys to the public internet and never
  touches the real %APPDATA% FitnessAnalyzer data directory.

  Configuration:
    * environment variables already set in the current shell win;
    * otherwise cloud-server/local.env.ps1 (dot-sourced, optional);
    * otherwise .local-cloud/cloud-server.env (KEY=VALUE lines, optional);
    * otherwise .local-cloud/env.json (JSON object, optional);
    * otherwise the local defaults below (Keycloak 8180, PostgreSQL 55432, port 8081).

.PARAMETER SkipBuild
  Reuse the existing target/fitnessanalyzer-cloud-server.jar.

.PARAMETER Foreground
  Run java in the current console instead of as a background process.

.EXAMPLE
  .\run.ps1
  .\run.ps1 -SkipBuild
  .\run.ps1 -Foreground
#>
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [switch]$Foreground
)

$ErrorActionPreference = "Stop"
$cloudDir = $PSScriptRoot
$repoRoot = Split-Path -Parent $cloudDir
$logDir = Join-Path $cloudDir "logs"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$pidFile = Join-Path $logDir "cloud-server.pid"
$outLog = Join-Path $logDir "cloud-server.log"
$errLog = Join-Path $logDir "cloud-server.err.log"
$jar = Join-Path $cloudDir "target\fitnessanalyzer-cloud-server.jar"

function Import-KeyValueEnvFile([string]$path) {
    if (-not (Test-Path $path)) { return }
    Get-Content -LiteralPath $path | ForEach-Object {
        $line = $_.Trim()
        if ($line -eq "" -or $line.StartsWith("#")) { return }
        $idx = $line.IndexOf("=")
        if ($idx -lt 1) { return }
        $name = $line.Substring(0, $idx).Trim()
        $value = $line.Substring($idx + 1).Trim().Trim('"').Trim("'")
        if ([Environment]::GetEnvironmentVariable($name) -eq $null -or
            [Environment]::GetEnvironmentVariable($name) -eq "") {
            [Environment]::SetEnvironmentVariable($name, $value, "Process")
        }
    }
}

# 1) optional PowerShell env file inside cloud-server (gitignored)
$psEnv = Join-Path $cloudDir "local.env.ps1"
if (Test-Path $psEnv) { . $psEnv }

# 2) optional KEY=VALUE env file maintained by the local-infra task
Import-KeyValueEnvFile (Join-Path $repoRoot ".local-cloud\cloud-server.env")

# 3) optional JSON env file maintained by the local-infra task
$jsonEnv = Join-Path $repoRoot ".local-cloud\env.json"
if (Test-Path $jsonEnv) {
    $json = Get-Content -LiteralPath $jsonEnv -Raw | ConvertFrom-Json
    $json.PSObject.Properties | ForEach-Object {
        $current = [Environment]::GetEnvironmentVariable($_.Name)
        if ($current -eq $null -or $current -eq "") {
            [Environment]::SetEnvironmentVariable($_.Name, [string]$_.Value, "Process")
        }
    }
}

function Use-Default([string]$name, [string]$value) {
    if ([Environment]::GetEnvironmentVariable($name) -eq $null -or
        [Environment]::GetEnvironmentVariable($name) -eq "") {
        [Environment]::SetEnvironmentVariable($name, $value, "Process")
    }
}
Use-Default "FA_CLOUD_PORT" "8081"
Use-Default "FA_CLOUD_DB_URL" "jdbc:postgresql://127.0.0.1:55432/fitnessanalyzer"
Use-Default "FA_CLOUD_DB_USER" "fa"
Use-Default "FA_CLOUD_DB_PASSWORD" "fa_dev_password"
Use-Default "FA_OIDC_ISSUER_URI" "http://127.0.0.1:8180/realms/fitnessanalyzer"
Use-Default "FA_OIDC_AUDIENCE" "fitnessanalyzer-cloud-api"

if (Test-Path $pidFile) {
    $existingPid = (Get-Content -LiteralPath $pidFile -Raw).Trim()
    if ($existingPid -match '^[0-9]+$' -and (Get-Process -Id ([int]$existingPid) -ErrorAction SilentlyContinue)) {
        Write-Host "cloud-server already appears to be running (PID $existingPid). Use stop.ps1 first."
        exit 0
    }
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
}

if (-not $SkipBuild) {
    Write-Host "Building cloud-server (mvn -f cloud-server/pom.xml -DskipTests package) ..."
    & mvn.cmd -f (Join-Path $cloudDir "pom.xml") -B -DskipTests package
    if ($LASTEXITCODE -ne 0) { throw "Maven build failed (exit $LASTEXITCODE)" }
}
if (-not (Test-Path $jar)) { throw "JAR not found: $jar. Run without -SkipBuild first." }

Write-Host ("Starting cloud-server: port={0} issuer={1} audience={2}" -f $env:FA_CLOUD_PORT, $env:FA_OIDC_ISSUER_URI, $env:FA_OIDC_AUDIENCE)
if ($Foreground) {
    & java.exe -jar $jar
    exit $LASTEXITCODE
}

$process = Start-Process -FilePath "java.exe" -ArgumentList @("-jar", $jar) -PassThru `
    -RedirectStandardOutput $outLog -RedirectStandardError $errLog -WindowStyle Hidden
Set-Content -LiteralPath $pidFile -Value ([string]$process.Id) -Encoding ascii

$healthUrl = "http://127.0.0.1:$env:FA_CLOUD_PORT/health"
$ready = $false
for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Seconds 1
    if ($process.HasExited) { break }
    try {
        $health = Invoke-RestMethod -Uri $healthUrl -TimeoutSec 2
        if ($health.status -eq "UP") { $ready = $true; break }
    } catch { }
}

if (-not $ready) {
    Write-Host "cloud-server did not become healthy within 60s. Recent stderr:"
    if (Test-Path $errLog) { Get-Content -LiteralPath $errLog -Tail 40 }
    if (-not $process.HasExited) { Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue }
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
    exit 1
}

Write-Host "cloud-server is UP at $healthUrl (PID $($process.Id))."
Write-Host "  stdout: $outLog"
Write-Host "  stderr: $errLog"
