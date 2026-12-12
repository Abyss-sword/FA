param(
  [string]$Root = (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)),
  [string]$AppImage = '',
  [string]$Version = '3.0'
)
$ErrorActionPreference = 'Stop'
$wix = 'C:\Program Files (x86)\WiX Toolset v3.14\bin'
if (-not (Test-Path (Join-Path $wix 'heat.exe'))) { throw "WiX 3.14 not found: $wix" }
if (-not $AppImage) { $AppImage = Join-Path $Root 'dist\FitnessAnalyzer' }
if (-not (Test-Path (Join-Path $AppImage 'FitnessAnalyzer.exe'))) {
  throw "App image missing; run: mvn -Pexe -DskipTests package (expected $AppImage)"
}
$work = Join-Path $Root '.runtime-tmp\wix'
New-Item -ItemType Directory -Force $work | Out-Null
$appFiles = Join-Path $work 'AppFiles.wxs'

$msi = Join-Path $Root "dist\FitnessAnalyzer-$Version.msi"
$productVersion = $Version
if ($productVersion -match '^\d+\.\d+$') { $productVersion = "$productVersion.0" }
$mainSource = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot 'main.wxs')).Replace('__PRODUCT_VERSION__', $productVersion)
$mainGenerated = Join-Path $work 'main.generated.wxs'
[System.IO.File]::WriteAllText($mainGenerated, $mainSource, (New-Object System.Text.UTF8Encoding($false)))
Remove-Item $msi -Force -ErrorAction SilentlyContinue
Write-Output "HARVEST $AppImage"
& (Join-Path $wix 'heat.exe') dir $AppImage -cg AppFiles -gg -g1 -srd -dr INSTALLDIR -var var.AppDir -sreg -scom -arch x64 -out $appFiles
if ($LASTEXITCODE -ne 0) { throw 'heat failed' }
# Mark harvested components as 64-bit to satisfy ICE80.
$harvest = [System.IO.File]::ReadAllText($appFiles)
$harvest = $harvest -replace '<Component Id="([^"]+)" Directory="([^"]+)" Guid="([^"]+)"', '<Component Id="$1" Directory="$2" Guid="$3" Win64="yes"'
[System.IO.File]::WriteAllText($appFiles, $harvest, (New-Object System.Text.UTF8Encoding($false)))
& (Join-Path $wix 'candle.exe') -out (Join-Path $work 'main.wixobj') $mainGenerated
if ($LASTEXITCODE -ne 0) { throw 'candle main failed' }
& (Join-Path $wix 'candle.exe') "-dAppDir=$AppImage" -out (Join-Path $work 'AppFiles.wixobj') $appFiles
if ($LASTEXITCODE -ne 0) { throw 'candle AppFiles failed' }
& (Join-Path $wix 'light.exe') -out $msi (Join-Path $work 'main.wixobj') (Join-Path $work 'AppFiles.wixobj')
if ($LASTEXITCODE -ne 0) { throw 'light failed' }
Get-Item $msi | Select-Object FullName,Length
