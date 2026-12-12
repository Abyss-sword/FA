param(
  [string]$Root = (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)),
  [string]$Version = '3.0',
  [string]$ReleaseName = '',
  [string]$JarPath = '',
  [switch]$SkipPortable
)
$ErrorActionPreference = 'Stop'
if (-not $ReleaseName) { $ReleaseName = "release-$Version" }
$release = Join-Path $Root "dist\$ReleaseName"
New-Item -ItemType Directory -Force $release | Out-Null
$msi = Join-Path $Root "dist\FitnessAnalyzer-$Version.msi"
if (-not (Test-Path $msi)) { throw "missing artifact: $msi" }
if (-not $JarPath) {
  $preferred = Join-Path $Root 'target\FitnessAnalyzer-3.0.jar'
  if (Test-Path $preferred) {
    $JarPath = $preferred
  } else {
    $candidate = Get-ChildItem (Join-Path $Root 'target') -Filter 'FitnessAnalyzer-*.jar' |
      Where-Object { $_.Name -notlike '*sources*' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $candidate) { throw 'missing artifact: target/FitnessAnalyzer-3.0.jar' }
    $JarPath = $candidate.FullName
  }
}
Copy-Item $msi $release -Force
Copy-Item $JarPath (Join-Path $release (Split-Path -Leaf $JarPath)) -Force

$portable = Join-Path $Root 'dist\FitnessAnalyzer'
if (-not $SkipPortable -and (Test-Path (Join-Path $portable 'FitnessAnalyzer.exe'))) {
  $zip = Join-Path $release "FitnessAnalyzer-$Version-portable-win-x64.zip"
  Remove-Item $zip -Force -ErrorAction SilentlyContinue
  Compress-Archive -Path (Join-Path $portable '*') -DestinationPath $zip -CompressionLevel Optimal
  Write-Output "PORTABLE_ZIP=$zip"
}

$notes = @("FitnessAnalyzer $Version release bundle", '',
  'Main installer: FitnessAnalyzer-' + $Version + '.msi (per-machine, includes bundled Java runtime AND JavaFX native libraries).',
  'Portable: FitnessAnalyzer-' + $Version + '-portable-win-x64.zip (unzip and run FitnessAnalyzer.exe; no Java required).',
  'Optional Pi agent component: NOT installed by the MSI, default off; AppContainer isolation remains unverified.',
  'Signing: production CA signature is not available on this machine; artifacts are unsigned.',
  'Build metadata: BUILD_INFO.json records the exact git SHA, build time, Java version and artifact SHA-256.',
  'RC3 (3.0.0) is withdrawn: its installer is missing JavaFX native DLLs and must not be distributed.',
  'Verify SHA256SUMS.txt before installing.',
  '',
  'RC3.1 packaging fix: RC3 (3.0.0) installers were missing JavaFX native DLLs (prism_sw.dll/glass.dll),',
  'so every launch failed with "no suitable pipeline found" / "Failed to launch JVM".',
  'This bundle (3.0.1) bundles the JavaFX natives into runtime\bin and was verified by clean install + launch.')
Set-Content -Path (Join-Path $release 'RELEASE_NOTES.txt') -Value $notes -Encoding UTF8
& (Join-Path $PSScriptRoot 'write-build-info.ps1') -ReleaseDir $release -Version $Version -Root $Root
Get-ChildItem $release -File | Select-Object Name,Length
Write-Output "RELEASE_DIR=$release"
