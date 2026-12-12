#requires -Version 5.1
<#
.SYNOPSIS
  Real IdP-outage revocation rehearsal: Cloud Server revokes a device while the Keycloak
  admin endpoint is unreachable through a real TCP proxy, proving fail-closed denial and
  automatic convergence after the network returns. No mocked IdP client.
#>
[CmdletBinding()]
param(
  [string]$Root = '',
  [int]$CloudPort = 8082,
  [int]$ProxyPort = 8544
)
$ErrorActionPreference = 'Stop'
if (-not $Root) { $Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot) }
$Root = (Resolve-Path $Root).Path
$logDir = Join-Path $Root 'logs\qual-3.4'
New-Item -ItemType Directory -Force $logDir | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$runLog = Join-Path $logDir ('B-revocation-outage-' + $stamp + '.log')
$cloudLog = Join-Path $logDir ('B-cloud-8082-' + $stamp + '.log')
$cloudErr = Join-Path $logDir ('B-cloud-8082-' + $stamp + '.err.log')
function Log([string]$m) { $line = (Get-Date -Format 'HH:mm:ss') + ' ' + $m; Write-Host $line; Add-Content -LiteralPath $runLog -Value $line }
function Wait-Health([string]$url, [int]$timeoutSec) {
  $deadline = (Get-Date).AddSeconds($timeoutSec)
  while ((Get-Date) -lt $deadline) {
    try { $r = Invoke-WebRequest -Uri $url -TimeoutSec 3 -UseBasicParsing; if ($r.StatusCode -eq 200) { return $true } } catch { }
    Start-Sleep -Milliseconds 700
  }
  return $false
}
$secret = (Select-String -LiteralPath (Join-Path $Root 'cloud-server\local.env.ps1') -Pattern "FA_DEVICE_ADMIN_CLIENT_SECRET\s*=\s*'([^']+)'").Matches[0].Groups[1].Value
if (-not $secret) { throw 'device admin secret not found' }
$env:FA_DEVICE_ADMIN_CLIENT_SECRET = $secret
$java = 'D:\Java\jdk-22\bin\java.exe'
$jar = Join-Path $Root 'cloud-server\target\fitnessanalyzer-cloud-server.jar'
if (-not (Test-Path $jar)) { throw ('cloud jar missing: ' + $jar) }
$cloudPid = $null
try {
  Log ('starting cloud ' + $CloudPort + ' with admin base URL http://127.0.0.1:' + $ProxyPort)
  $javaArgs = @('-jar', $jar, ('--server.port=' + $CloudPort), ('--fa.keycloak-admin.base-url=http://127.0.0.1:' + $ProxyPort))
  $p = Start-Process -FilePath $java -ArgumentList $javaArgs -PassThru -RedirectStandardOutput $cloudLog -RedirectStandardError $cloudErr -WindowStyle Hidden
  $cloudPid = $p.Id
  if (-not (Wait-Health ('http://127.0.0.1:' + $CloudPort + '/health') 120)) { throw 'cloud ' + $CloudPort + ' did not become healthy' }
  Log ('cloud ' + $CloudPort + ' healthy pid=' + $cloudPid)
  $mainPidFile = Join-Path $Root 'cloud-server\logs\cloud-server.pid'
  if (Test-Path $mainPidFile) {
    $mainPid = [int](Get-Content -LiteralPath $mainPidFile | Select-Object -First 1)
    $main = Get-Process -Id $mainPid -ErrorAction SilentlyContinue
    if ($main) { Stop-Process -Id $mainPid -Force; Log ('stopped cloud 8081 pid=' + $mainPid + ' so only 8082 schedules the retry'); Start-Sleep -Seconds 2 }
  }
  $env:FA_OUTAGE_CLOUD_BASE = 'http://127.0.0.1:' + $CloudPort
  $env:FA_OUTAGE_PROXY_PORT = [string]$ProxyPort
  $env:FA_OUTAGE_EVIDENCE = 'docs/evidence/3.4-qual/B/revocation-outage.json'
  Log 'running node outage driver'
  $driverLog = Join-Path $logDir ('B-revocation-driver-' + $stamp + '.log')
  cmd /d /c ('node scripts\e2e\RevocationOutageDriver.mjs > "' + $driverLog + '" 2>&1') | Out-Null
  $driverExit = $LASTEXITCODE
  Log ('node driver exit=' + $driverExit)
  Get-Content -LiteralPath $driverLog -ErrorAction SilentlyContinue | ForEach-Object { Add-Content -LiteralPath $runLog -Value $_ }
} catch {
  Log ('ERROR ' + $_.Exception.Message)
  $driverExit = 1
} finally {
  try { if ($cloudPid) { Stop-Process -Id $cloudPid -Force -ErrorAction SilentlyContinue; Log ('stopped cloud ' + $CloudPort) } } catch { }
  try {
    Log 'restarting cloud 8081'
    powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Root 'cloud-server\run.ps1') -SkipBuild *>> $runLog
    if (Wait-Health 'http://127.0.0.1:8081/health' 120) { Log 'cloud 8081 healthy again' } else { Log 'cloud 8081 restart FAILED'; $driverExit = 1 }
  } catch { Log ('cloud 8081 restart error: ' + $_.Exception.Message); $driverExit = 1 }
}
Add-Content -LiteralPath $runLog -Value ('OUTAGE_RUN_EXIT=' + $driverExit)
Write-Host ('OUTAGE_RUN_EXIT=' + $driverExit + ' log=' + $runLog)
exit $driverExit