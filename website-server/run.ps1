#requires -Version 5.1
<#
.SYNOPSIS
  Starts the FitnessAnalyzer website BFF on 127.0.0.1:8090 (local development only).
#>
[CmdletBinding()]
param(
    [switch]$Foreground,
    [switch]$SkipHealthWait
)

$ErrorActionPreference = 'Stop'
$serverDir = $PSScriptRoot
$repoRoot = Split-Path -Parent $serverDir
$envFile = Join-Path $repoRoot '.local-cloud\website-server.env'
$logDir = Join-Path $serverDir 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$pidFile = Join-Path $logDir 'website-server.pid'
$outLog = Join-Path $logDir 'website-server.log'
$errLog = Join-Path $logDir 'website-server.err.log'
$serverScript = Join-Path $serverDir 'server.mjs'

function Import-KeyValueEnvFile([string]$path) {
    if (-not (Test-Path $path)) { return }
    Get-Content -LiteralPath $path | ForEach-Object {
        $line = $_.Trim()
        if ($line -eq '' -or $line.StartsWith('#')) { return }
        $idx = $line.IndexOf('=')
        if ($idx -lt 1) { return }
        $name = $line.Substring(0, $idx).Trim()
        $value = $line.Substring($idx + 1).Trim().Trim('"').Trim("'")
        if ([Environment]::GetEnvironmentVariable($name) -eq $null -or
            [Environment]::GetEnvironmentVariable($name) -eq '') {
            [Environment]::SetEnvironmentVariable($name, $value, 'Process')
        }
    }
}

Import-KeyValueEnvFile $envFile

function Use-Default([string]$name, [string]$value) {
    if ([Environment]::GetEnvironmentVariable($name) -eq $null -or
        [Environment]::GetEnvironmentVariable($name) -eq '') {
        [Environment]::SetEnvironmentVariable($name, $value, 'Process')
    }
}
Use-Default 'FA_WEB_PORT' '8090'
Use-Default 'FA_WEB_BIND' '127.0.0.1'
Use-Default 'FA_WEB_OIDC_ISSUER' 'http://127.0.0.1:8180/realms/fitnessanalyzer'
Use-Default 'FA_WEB_OIDC_CLIENT_ID' 'fitnessanalyzer-web'
Use-Default 'FA_WEB_CLOUD_API_BASE' 'http://127.0.0.1:8081'

$node = Get-Command node.exe -ErrorAction SilentlyContinue
if ($null -eq $node) { throw 'Node.js 24+ 未找到（需要 node.exe 在 PATH 中）。' }
$nodeVersion = (& $node.Source --version).Trim()
$major = 0
if ($nodeVersion -match '^v(\d+)\.') { $major = [int]$Matches[1] }
if ($major -lt 24) { throw ('需要 Node.js 24+，当前：{0}' -f $nodeVersion) }

$port = [int]$env:FA_WEB_PORT
$healthUrl = ('http://127.0.0.1:{0}/healthz' -f $port)
$baseUrl = ('http://127.0.0.1:{0}' -f $port)

if (Test-Path $pidFile) {
    $existingPid = (Get-Content -LiteralPath $pidFile -Raw).Trim()
    if ($existingPid -match '^[0-9]+$' -and (Get-Process -Id ([int]$existingPid) -ErrorAction SilentlyContinue)) {
        try {
            $health = Invoke-RestMethod -Uri $healthUrl -TimeoutSec 2
            if ($health.service -eq 'website-bff') {
                Write-Host ('website-server 已在运行：{0}（PID {1}）' -f $baseUrl, $existingPid)
                exit 0
            }
        } catch { }
        throw ('PID 文件存在且进程仍在运行，但 /healthz 不匹配。请先运行 website-server/stop.ps1。PID={0}' -f $existingPid)
    }
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
}

$listener = Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue | Select-Object -First 1
if ($null -ne $listener) {
    throw ('端口 {0} 已被占用（PID {1}）。请先停止占用进程。' -f $port, $listener.OwningProcess)
}

if (-not (Test-Path $envFile)) {
    Write-Warning ('未找到 {0}。页面可以打开，但登录会返回"服务尚未配置"。请先运行 scripts/dev/Configure-WebClient.ps1。' -f $envFile)
}

Write-Host ('启动 website BFF：{0}（issuer={1}, client={2}）' -f $baseUrl, $env:FA_WEB_OIDC_ISSUER, $env:FA_WEB_OIDC_CLIENT_ID)
if ($Foreground) {
    & $node.Source $serverScript
    exit $LASTEXITCODE
}

$process = Start-Process -FilePath $node.Source -ArgumentList @($serverScript) -PassThru -RedirectStandardOutput $outLog -RedirectStandardError $errLog -WindowStyle Hidden
Set-Content -LiteralPath $pidFile -Value ([string]$process.Id) -Encoding ascii

if ($SkipHealthWait) {
    Write-Host ('已启动（PID {0}），跳过健康等待。日志：{1}' -f $process.Id, $outLog)
    exit 0
}

$ready = $false
for ($i = 0; $i -lt 40; $i++) {
    Start-Sleep -Milliseconds 500
    if ($process.HasExited) { break }
    try {
        $health = Invoke-RestMethod -Uri $healthUrl -TimeoutSec 2
        if ($health.status -eq 'UP') { $ready = $true; break }
    } catch { }
}

if (-not $ready) {
    Write-Host 'website BFF 未能在 20 秒内就绪。最近 stderr：'
    if (Test-Path $errLog) { Get-Content -LiteralPath $errLog -Tail 40 }
    if (-not $process.HasExited) { Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue }
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
    exit 1
}

Write-Host ('website BFF 已就绪：{0}（PID {1}）' -f $baseUrl, $process.Id)
Write-Host ('  healthz : {0}' -f $healthUrl)
Write-Host ('  account : {0}/account' -f $baseUrl)
Write-Host ('  login   : {0}/login' -f $baseUrl)
Write-Host ('  log     : {0}' -f $outLog)
if ($health.configured -eq $false) {
    Write-Warning 'OIDC client secret 未配置：登录页会返回 503。请运行 scripts/dev/Configure-WebClient.ps1。'
}
