param([switch]$SkipInstall, [switch]$SkipZip)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$module = Join-Path $root 'agent-sidecar'
$production = Join-Path $module 'production'
$app = Join-Path $production 'app'
Write-Output "ROOT=$root"
$nodeCmd = Get-Command node -ErrorAction Stop; $nodeExe = $nodeCmd.Source
$npmCmd = (Get-Command npm.cmd -ErrorAction Stop).Source
$nodeVersion = & $nodeExe --version
Write-Output "NODE=$nodeExe $nodeVersion"
$gcc = Get-Command gcc -ErrorAction SilentlyContinue
$gccPath = if ($gcc) { $gcc.Source } else { 'C:\mingw\w64devkit\bin\gcc.exe' }
if (-not (Test-Path $gccPath)) { throw "gcc not found: $gccPath" }
New-Item -ItemType Directory -Force $production | Out-Null
& $gccPath -O2 -s -municode -o (Join-Path $production 'fa-pi-supervisor.exe') (Join-Path $module 'native\fa-pi-supervisor.c') -luserenv -ladvapi32 -lole32
if ($LASTEXITCODE -ne 0) { throw 'supervisor compile failed' }
& $gccPath -O2 -s -municode -o (Join-Path $production 'fa-pi-appcontainer-setup.exe') (Join-Path $module 'native\fa-pi-appcontainer-setup.c') -luserenv -ladvapi32
if ($LASTEXITCODE -ne 0) { throw 'appcontainer setup compile failed' }
Push-Location $module
if (-not $SkipInstall) {
  if (-not (Test-Path (Join-Path $module 'node_modules'))) { & $npmCmd ci }
  & $npmCmd run build
  if ($LASTEXITCODE -ne 0) { throw 'npm run build failed' }
}
Pop-Location
if (Test-Path $app) { Remove-Item $app -Recurse -Force }
New-Item -ItemType Directory -Force $app | Out-Null
Copy-Item (Join-Path $module 'dist') (Join-Path $app 'dist') -Recurse
Copy-Item (Join-Path $module 'package.json') $app
Copy-Item (Join-Path $module 'package-lock.json') $app
Copy-Item (Join-Path $module 'README.md') $app -ErrorAction SilentlyContinue
if (Test-Path (Join-Path $module 'sbom')) { Copy-Item (Join-Path $module 'sbom') (Join-Path $app 'sbom') -Recurse }
Push-Location $app
if (-not $SkipInstall) {
  & $npmCmd ci --omit=dev --no-audit --no-fund
  if ($LASTEXITCODE -ne 0) { throw 'npm ci --omit=dev failed' }
}
Pop-Location
Copy-Item $nodeExe (Join-Path $production 'node.exe') -Force
$licenseCandidates = @('C:\Program Files\nodejs\LICENSE', 'C:\Program Files\nodejs\LICENSE.txt')
foreach ($license in $licenseCandidates) { if (Test-Path $license) { Copy-Item $license (Join-Path $production 'NODE-LICENSE.txt') -Force; break } }
$bundleVersion = (Get-Content (Join-Path $module 'package.json') -Raw | ConvertFrom-Json).version
$files = Get-ChildItem $production -Recurse -File | Where-Object { $_.FullName -notlike '*\app\node_modules\*' }
$manifest = [ordered]@{
  artifact = 'fa-pi-agent-sidecar';
  bundleVersion = $bundleVersion;
  nodeVersion = $nodeVersion.Trim();
  platform = 'win32-x64';
  builtAt = (Get-Date).ToUniversalTime().ToString('o');
  supervisor = $null;
  files = @()
}
foreach ($file in $files) {
  $rel = $file.FullName.Substring($production.Length + 1).Replace('\','/')
  $hash = (Get-FileHash $file.FullName -Algorithm SHA256).Hash.ToLower()
  $entry = [ordered]@{ path = $rel; sha256 = $hash; size = $file.Length }
  if ($rel -eq 'fa-pi-supervisor.exe') { $manifest.supervisor = $entry }
  $manifest.files += $entry
}
$manifestJson = $manifest | ConvertTo-Json -Depth 5
[System.IO.File]::WriteAllText((Join-Path $production 'manifest.json'), $manifestJson, (New-Object System.Text.UTF8Encoding($false)))
$runtimeBytes = (Get-ChildItem $production -Recurse -File | Measure-Object Length -Sum).Sum
Write-Output ('PRODUCTION_DIR=' + $production)
Write-Output ('RUNTIME_MB=' + [math]::Round($runtimeBytes / 1MB, 1))
if (-not $SkipZip) {
  $zip = Join-Path $root 'target\FitnessAnalyzer-3.0-pi-sidecar-win-x64.zip'
  Remove-Item $zip -Force -ErrorAction SilentlyContinue
  Compress-Archive -Path (Join-Path $production '*') -DestinationPath $zip -CompressionLevel Optimal
  Write-Output ('ZIP=' + $zip)
  Write-Output ('ZIP_MB=' + [math]::Round((Get-Item $zip).Length / 1MB, 1))
}
