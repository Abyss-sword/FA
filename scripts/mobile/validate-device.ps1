param(
  [string]$ApiUrl = 'https://127.0.0.1:47831',
  [string]$CertPath = ''
  [string]$Serial = ''
)
$ErrorActionPreference = 'Continue'
Write-Output '=== FitnessAnalyzer 3.0 real-device validation checklist ==='
Write-Output "API: $ApiUrl"
if ($CertPath) { Write-Output "Certificate: $CertPath" }
$adb = Get-Command adb -ErrorAction SilentlyContinue
if (-not $adb) {
  Write-Output 'ADB=NOT_FOUND (install Android platform-tools or use iOS)';
} else {
  $args = @('devices','-l'); if ($Serial) { $args = @('-s',$Serial) + $args }
  $devices = & adb @args 2>&1
  Write-Output 'ADB_DEVICES:'; $devices | ForEach-Object { Write-Output ('  ' + $_) }
  if (($devices | Select-String 'device$|device\s').Count -eq 0) {
    Write-Output 'NO_ANDROID_DEVICE: connect USB, enable USB debugging, accept RSA prompt';
  }
}
Write-Output ''
Write-Output 'Manual steps (must be recorded as evidence):'
Write-Output '1. Generate cert: scripts/api/create-dev-cert.ps1 -BindAddress <LAN-IP>; start API in Settings -> Mobile API.'
Write-Output '2. Android: Settings > Security > Install unknown certs / CA certificate; iOS: install profile + trust in Certificate Trust Settings.'
Write-Output '3. Open https://<LAN-IP>:<port>/mobile/; verify no cert warning; install to Home Screen.'
Write-Output '4. Generate one-time pairing code on desktop; pair on phone; confirm token stored only on that device.'
Write-Output '5. Today/plan load; focused workout: record sets, rest timer, finish; refresh app; draft/session persists.'
Write-Output '6. Airplane mode: finish another workout offline; then online; verify Outbox sync 200/ALREADY_APPLIED.'
Write-Output '7. Conflict: create a desktop session for the same date, then sync mobile; verify 409 CONFLICT and no desktop overwrite.'
Write-Output '8. Revoke device on desktop; verify API returns 401 and phone returns to pairing.'
Write-Output '9. Capture device model/OS/browser version, screenshots, API logs, and save under docs/evidence/m5-device/<device>/.'
Write-Output ''
Write-Output 'Do not mark M5-2/M5-3 passed until all steps have device evidence.'
