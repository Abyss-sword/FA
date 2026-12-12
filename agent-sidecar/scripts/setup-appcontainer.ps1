param(
  [string]$Profile = 'FitnessAnalyzer.PiAgent',
  [string]$ReadDir,
  [string]$WorkDir
)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$production=Join-Path $root 'agent-sidecar\production'
if (-not $ReadDir) { $ReadDir=$production }
if (-not $WorkDir) { $WorkDir=Join-Path $env:LOCALAPPDATA 'FitnessAnalyzer\pi-sidecar\work' }
$isAdmin=([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $isAdmin) { throw 'AppContainer setup must run elevated (Run as administrator)' }
$setupExe=Join-Path $production 'fa-pi-appcontainer-setup.exe'
if (-not (Test-Path $setupExe)) { throw "missing $setupExe; run build-production.ps1" }
$out=& $setupExe $Profile 2>&1
$out | ForEach-Object { Write-Output $_ }
$sidLine=$out | Select-String -Pattern '^APPCONTAINER_SID='
if (-not $sidLine) { throw 'CreateAppContainerProfile failed; see output above' }
$sid=($sidLine -replace '^APPCONTAINER_SID=','').Trim()
Write-Output "APPCONTAINER_SID=$sid"
New-Item -ItemType Directory -Force $WorkDir | Out-Null
& icacls $ReadDir /grant "*$sid`:(OI)(CI)RX" /T /C /Q | Select-Object -Last 3
if ($LASTEXITCODE -ne 0) { throw "icacls read grant failed: $LASTEXITCODE" }
& icacls $WorkDir /grant "*$sid`:(OI)(CI)M" /T /C /Q | Select-Object -Last 3
if ($LASTEXITCODE -ne 0) { throw "icacls work grant failed: $LASTEXITCODE" }
Write-Output 'APPCONTAINER_READY=1'
Write-Output "Set PI_SIDECAR_APPCONTAINER_PROFILE=$Profile and PI_SIDECAR_WORKDIR=$WorkDir"
