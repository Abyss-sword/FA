param(
  [Parameter(Mandatory = $true)][string]$ReleaseDir,
  [string]$Version = '',
  [string]$GitSha = '',
  [string]$BuildTime = '',
  [string]$JavaVersion = '',
  [switch]$SourceClean,
  [string]$Root = ''
)
$ErrorActionPreference = 'Stop'
if (-not $Root) { $Root = (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) }
if (-not (Test-Path $ReleaseDir)) { throw "release dir missing: $ReleaseDir" }
$ReleaseDir = (Resolve-Path $ReleaseDir).Path
if (-not $Version) {
  $Version = Split-Path -Leaf $ReleaseDir
}
if (-not $GitSha) {
  $GitSha = (& git -C $Root rev-parse HEAD 2>$null)
  if (-not $GitSha) { $GitSha = 'UNKNOWN' }
}
$branch = (& git -C $Root rev-parse --abbrev-ref HEAD 2>$null)
$dirty = @(& git -C $Root status --porcelain=v1 2>$null) -join "`n"
if (-not $BuildTime) {
  $newest = Get-ChildItem $ReleaseDir -File |
    Where-Object { $_.Name -notin @('BUILD_INFO.json', 'SHA256SUMS.txt') } |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  $BuildTime = if ($newest) { $newest.LastWriteTime.ToString('o') } else { (Get-Date).ToString('o') }
}
$java = ''
try { $java = ((& java -version 2>&1) | Select-Object -First 1) } catch { }
if (-not $java) {
  $bundledJava = Join-Path $Root 'dist\FitnessAnalyzer\runtime\bin\java.exe'
  if (Test-Path $bundledJava) {
    try { $java = ((& $bundledJava -version 2>&1) | Select-Object -First 1) } catch { }
  }
}
if ($JavaVersion) { $java = $JavaVersion }
$artifacts = @()
foreach ($file in (Get-ChildItem $ReleaseDir -File | Where-Object { $_.Name -notin @('BUILD_INFO.json', 'SHA256SUMS.txt') } | Sort-Object Name)) {
  $artifacts += [ordered]@{
    name = $file.Name
    size = $file.Length
    sha256 = (Get-FileHash $file.FullName -Algorithm SHA256).Hash.ToLower()
  }
}
$info = [ordered]@{
  schemaVersion = 1
  product = 'FitnessAnalyzer'
  version = $Version
  releaseDir = $ReleaseDir
  gitSha = $GitSha.Trim()
  gitBranch = if ($branch) { $branch.Trim() } else { 'UNKNOWN' }
  sourceDirty = if ($SourceClean) { $false } else { [bool]($dirty -ne '') }
  sourceDirtyNote = if ($SourceClean) { '' } elseif ($dirty -ne '') { 'Working tree had uncommitted changes when the bundle was assembled; artifacts still recorded by SHA-256.' } else { '' }
  metadataNote = if ($SourceClean) { 'Metadata generated from the recorded source commit after the artifacts were built; artifacts were not rebuilt.' } else { '' }
  buildTime = $BuildTime
  assembledAt = (Get-Date).ToString('o')
  javaVersion = $java
  os = [System.Environment]::OSVersion.VersionString
  artifacts = $artifacts
}
$info | ConvertTo-Json -Depth 6 | Set-Content -Path (Join-Path $ReleaseDir 'BUILD_INFO.json') -Encoding UTF8
$lines = foreach ($file in (Get-ChildItem $ReleaseDir -File | Where-Object { $_.Name -ne 'SHA256SUMS.txt' } | Sort-Object Name)) {
  $hash = (Get-FileHash $file.FullName -Algorithm SHA256).Hash.ToLower()
  "$hash  $($file.Name)"
}
Set-Content -Path (Join-Path $ReleaseDir 'SHA256SUMS.txt') -Value $lines -Encoding ASCII
Write-Output ('BUILD_INFO=' + (Join-Path $ReleaseDir 'BUILD_INFO.json'))
Write-Output ('GIT_SHA=' + $info.gitSha)
Write-Output ('ARTIFACTS=' + $artifacts.Count)
