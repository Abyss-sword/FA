#requires -Version 5.1
<#
.SYNOPSIS
  Runs the real local website BFF account E2E (Keycloak + MailHog + Cloud Server + PostgreSQL).

.DESCRIPTION
  - verifies the local services are listening (does not start/stop shared services);
  - runs scripts/dev/Configure-WebClient.ps1 (idempotent) so the OIDC client and local
    secret file are present;
  - starts website-server/run.ps1 if the BFF is not already running;
  - executes website-server/e2e/website-account-e2e.mjs and stores console output and the
    generated evidence log under website-server/evidence/;
  - stops the BFF again only when this script started it.

  LOCAL ONLY. No public deployment, no Maven build, no real %APPDATA% data.
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$e2eDir = $PSScriptRoot
$serverRoot = Split-Path -Parent $e2eDir
$repoRoot = Split-Path -Parent $serverRoot
$evidenceDir = Join-Path $serverRoot 'evidence'
New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$runLog = Join-Path $evidenceDir ('run-' + $stamp + '.log')

function Test-Port([int]$port) {
    $listener = Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue | Select-Object -First 1
    return $null -ne $listener
}

$required = @(8180, 8025, 8081)
$missing = @()
foreach ($port in $required) {
    if (-not (Test-Port $port)) { $missing += $port }
}
if ($missing.Count -gt 0) {
    throw ('本地服务未就绪：端口 {0} 未监听。请先运行 scripts/dev/Start-LocalCloud.ps1 与 cloud-server/run.ps1。' -f ($missing -join ', '))
}

Write-Host '[e2e] 1/4 配置 fitnessanalyzer-web（幂等）'
& powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $repoRoot 'scripts\dev\Configure-WebClient.ps1') | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Configure-WebClient.ps1 失败' }

$bffStartedHere = $false
$healthUrl = 'http://127.0.0.1:8090/healthz'
try {
    $health = Invoke-RestMethod -Uri $healthUrl -TimeoutSec 2
    if ($health.service -ne 'website-bff') { throw '8090 端口被其他服务占用' }
    Write-Host '[e2e] 2/4 website BFF 已在运行'
} catch {
    Write-Host '[e2e] 2/4 启动 website BFF'
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $serverRoot 'run.ps1')
    if ($LASTEXITCODE -ne 0) { throw 'website-server/run.ps1 启动失败' }
    $bffStartedHere = $true
}

$node = Get-Command node.exe -ErrorAction Stop
Write-Host ('[e2e] 3/4 运行真实联调（日志：{0}）' -f $runLog)
Push-Location $serverRoot
try {
    & $node.Source (Join-Path $e2eDir 'website-account-e2e.mjs') 2>&1 | Tee-Object -FilePath $runLog
    $code = $LASTEXITCODE
} finally {
    Pop-Location
}

if ($bffStartedHere) {
    Write-Host '[e2e] 4/4 停止本次启动的 website BFF'
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $serverRoot 'stop.ps1') | Out-Null
} else {
    Write-Host '[e2e] 4/4 保留外部已运行的 website BFF'
}

if ($code -ne 0) {
    Write-Host ('E2E 失败（exit {0}）。Console log: {1}' -f $code, $runLog)
    exit $code
}
Write-Host ('E2E 通过。Console log: {0}' -f $runLog)
exit 0
