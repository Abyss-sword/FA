#requires -Version 5.1
<#
.SYNOPSIS
  3.5-A real cloud backup end-to-end acceptance (JUnit): Keycloak + PostgreSQL + Cloud Server + local object storage.
.DESCRIPTION
  Requires the local auth/cloud environment and cloud-server already running (never started here).
  Runs e2e.RealCloudBackupE2ETest with FA_E2E=1 and writes evidence to test/e2e/evidence/.
  The test uses isolated @TempDir data roots and synthetic data; it never touches %APPDATA%.
.EXAMPLE
  $env:FA_E2E=1; powershell -NoProfile -ExecutionPolicy Bypass -File scripts/e2e/Run-Backup-E2E.ps1
#>
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $repo
if ($env:FA_E2E_BACKUP -ne '1') { Write-Host 'FA_E2E_BACKUP != 1: skip real backup E2E (set $env:FA_E2E_BACKUP=1 to run)'; exit 0 }

function Assert-Up([string]$url, [string]$name) {
    try { $null = Invoke-WebRequest -Uri $url -TimeoutSec 5 -UseBasicParsing; Write-Host "OK  $name <- $url" }
    catch { throw "$name is not reachable: $url (start the local auth/cloud environment first)" }
}
Assert-Up 'http://127.0.0.1:8180/realms/fitnessanalyzer/.well-known/openid-configuration' 'Keycloak'
Assert-Up 'http://127.0.0.1:8025/api/v2/messages?limit=1' 'MailHog'
Assert-Up 'http://127.0.0.1:8081/health' 'Cloud Server'

$evidenceDir = Join-Path $repo 'test\e2e\evidence'
New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$evidence = Join-Path $evidenceDir ("backup-e2e-" + $stamp + ".log")
$started = Get-Date
$env:FA_E2E_BACKUP = '1'

Write-Host '== run real cloud backup E2E JUnit =='
$previousPreference = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
$output = & mvn.cmd -B -s 'D:\Java\_m2settings.xml' '-Djacoco.skip=true' '-Dtest=RealCloudBackupE2ETest' test 2>&1
$code = $LASTEXITCODE
$ErrorActionPreference = $previousPreference
$output | Out-File -FilePath $evidence -Encoding utf8
$output | Select-Object -Last 80 | ForEach-Object { Write-Host $_ }
$finished = Get-Date
Add-Content -LiteralPath $evidence -Value ('--- started=' + $started.ToString('yyyy-MM-dd HH:mm:ss zzz') + ' finished=' + $finished.ToString('yyyy-MM-dd HH:mm:ss zzz') + ' exit=' + $code + ' ---')
Write-Host ("evidence: " + $evidence)
exit $code
