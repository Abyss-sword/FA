#requires -Version 5.1
<#
  build-rc1.ps1 - reproducible RC1 release build for FitnessAnalyzer.

  Hard guarantees:
  * Refuses to build unless the checked-out HEAD equals the requested target SHA
    and the working tree is clean. The only tolerated untracked files are the
    pre-existing release/3.2.3/** historical artifacts.
  * Refuses to run while another Maven build for this repository or a running
    FitnessAnalyzer instance is detected.
  * Records Git HEAD/status, Java/Maven versions, the source archive SHA-256 and
    every artifact SHA-256, then re-checks Git before publishing the release dir.
  * Never deletes existing release directories (a -Force rebuild archives the old
    directory under .runtime-tmp/rc1/history/).

  Output layout (default):
    dist/release-3.4-rc1/
      FitnessAnalyzer-3.4.1-rc1.jar
      FitnessAnalyzer-3.4.1-rc1-user.msi
      FitnessAnalyzer-3.4.1-rc1-portable-win-x64.zip
      FitnessAnalyzer-3.4.1-rc1-source.zip
      RELEASE_NOTES.txt
      BUILD_INFO.json
      SHA256SUMS.txt

  Example:
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/release/build-rc1.ps1 -TargetSha <commit-sha> -Version 3.4.1
#>
[CmdletBinding()]
param(
  [string]$Root = '',
  [string]$Version = '3.4.1',
  [string]$DisplayVersion = '3.4.1-rc1',
  [string]$ReleaseName = 'release-3.4-rc1',
  [string]$TargetSha = '',
  [switch]$SkipTests,
  [switch]$Force,
  [switch]$ValidateOnly,
  [string]$Maven = 'mvn',
  [string]$MavenSettings = 'D:\Java\_m2settings.xml',
  [string]$JavaHome = 'D:\Java\jdk-22',
  [int]$BuildTimeoutSec = 3600
)

$ErrorActionPreference = 'Stop'
try { Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force -ErrorAction Stop } catch { }
if (-not $Root) { $Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot) }
$scriptStartedAt = (Get-Date)
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$Root = (Resolve-Path $Root).Path
$tmpRoot = Join-Path $Root '.runtime-tmp\rc1'
New-Item -ItemType Directory -Force $tmpRoot | Out-Null
$expectedUpgradeCode = '{8B4E1D3C-7A92-4F6B-BE21-5C9D8E7A2F43}'

function Write-Step([string]$text) { Write-Host ('[build-rc1] ' + $text) }
function Fail([string]$message) { Write-Host ('[build-rc1] ERROR: ' + $message) -ForegroundColor Red; exit 1 }
function Get-FullSha([string]$sha) { return ((& git -C $Root rev-parse ($sha + '^{commit}') 2>$null) | Select-Object -First 1) }
function Get-StatusLines { return @(& git -C $Root status --porcelain=v1 --untracked-files=all 2>$null) }
function Test-AllowedStatusLine([string]$line) {
  if ($line -match '^\?\? release/3\.2\.3/') { return $true }
  return $false
}
function Get-MsiProperties([string]$msiPath) {
  $result = @{}
  $installer = New-Object -ComObject WindowsInstaller.Installer
  $database = $installer.GetType().InvokeMember('OpenDatabase', 'InvokeMethod', $null, $installer, @($msiPath, 0))
  $view = $database.GetType().InvokeMember('OpenView', 'InvokeMethod', $null, $database, @('SELECT Property,Value FROM Property'))
  [void]$view.GetType().InvokeMember('Execute', 'InvokeMethod', $null, $view, $null)
  while ($true) {
    $record = $view.GetType().InvokeMember('Fetch', 'InvokeMethod', $null, $view, $null)
    if ($record -eq $null) { break }
    $name = $record.GetType().InvokeMember('StringData', 'GetProperty', $null, $record, @(1))
    $value = $record.GetType().InvokeMember('StringData', 'GetProperty', $null, $record, @(2))
    $result[$name] = $value
  }
  return $result
}
function Get-FileSha([string]$path) { return (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() }

Write-Step ('root=' + $Root)
Write-Step ('version=' + $Version + ' display=' + $DisplayVersion + ' release=' + $ReleaseName)
if (-not (Test-Path (Join-Path $Root '.git'))) { Fail 'not a git checkout: .git missing' }
if (-not (Test-Path (Join-Path $Root 'pom.xml'))) { Fail 'pom.xml missing' }

# --- internal Maven version (kept at 3.3.0 by project convention) ---
$pomText = [IO.File]::ReadAllText((Join-Path $Root 'pom.xml'))
$pomVersionMatch = [regex]::Match($pomText, '<artifactId>FitnessAnalyzer</artifactId>\s*<version>([^<]+)</version>')
if (-not $pomVersionMatch.Success) { $pomVersionMatch = [regex]::Match($pomText, '<version>([^<]+)</version>') }
if (-not $pomVersionMatch.Success) { Fail 'cannot read internal Maven version from pom.xml' }
$internalMavenVersion = $pomVersionMatch.Groups[1].Value.Trim()
Write-Step ('internal Maven version=' + $internalMavenVersion)
if (-not ($Version -match '^\d+\.\d+\.\d+$')) { Fail ('MSI/ProductVersion must be three numeric fields, got: ' + $Version) }
if (-not ($DisplayVersion -match '^\d+\.\d+\.\d+-rc\d+$')) { Fail ('DisplayVersion must look like 3.4.1-rc1, got: ' + $DisplayVersion) }

# --- git preflight ---
$head = ((& git -C $Root rev-parse HEAD) | Select-Object -First 1).Trim()
if (-not $TargetSha) { $TargetSha = $head }
$targetFull = Get-FullSha $TargetSha
if (-not $targetFull) { Fail ('target commit not found: ' + $TargetSha) }
if ($targetFull -ne $head) { Fail ('HEAD ' + $head + ' does not match requested target SHA ' + $targetFull + '; check out the target commit first') }
$branch = ((& git -C $Root rev-parse --abbrev-ref HEAD) | Select-Object -First 1).Trim()
$treeSha = ((& git -C $Root rev-parse ($targetFull + '^{tree}')) | Select-Object -First 1).Trim()
Write-Step ('target=' + $targetFull + ' branch=' + $branch + ' tree=' + $treeSha)
$statusLines = Get-StatusLines
$allowedLines = @()
$blockedLines = @()
foreach ($line in $statusLines) {
  if ([string]::IsNullOrWhiteSpace($line)) { continue }
  if (Test-AllowedStatusLine $line) { $allowedLines += $line } else { $blockedLines += $line }
}
if ($blockedLines.Count -gt 0) {
  Write-Host '[build-rc1] dirty working tree; the following entries are not allowed for an RC1 build:' -ForegroundColor Red
  $blockedLines | ForEach-Object { Write-Host ('  ' + $_) -ForegroundColor Red }
  Fail 'clean the working tree (commit or stash) before building RC1'
}
$statusText = if ($allowedLines.Count -eq 0) { 'clean' } else { 'clean except ' + $allowedLines.Count + ' allowed pre-existing untracked file(s) under release/3.2.3/' }
Write-Step ('git status: ' + $statusText)

# --- build tool preflight ---
if (Test-Path $JavaHome) { $env:JAVA_HOME = $JavaHome }
if (-not $env:JAVA_HOME) { Fail 'JAVA_HOME is not set and JavaHome does not exist' }
$javaExe = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path $javaExe)) { Fail ('java.exe missing under JAVA_HOME: ' + $env:JAVA_HOME) }
$prevEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
$javaVersion = ((& $javaExe -version 2>&1) | Select-Object -First 1).ToString().Trim()
$mvnCmd = Get-Command $Maven -ErrorAction SilentlyContinue
if (-not $mvnCmd) { Fail ('Maven not found: ' + $Maven) }
$mvnVersion = ((& $Maven -v 2>&1) | Select-Object -First 3) -join ' | '
$ErrorActionPreference = $prevEap
if (-not $javaVersion) { Fail 'failed to read java -version' }
if (-not $mvnVersion) { Fail 'failed to read mvn -v' }
Write-Step ('java=' + $javaVersion)
Write-Step ('maven=' + $mvnVersion)
$settingsArgs = @()
if ($MavenSettings -and (Test-Path $MavenSettings)) { $settingsArgs = @('-s', $MavenSettings); Write-Step ('maven settings=' + $MavenSettings) } else { Write-Step 'maven settings=default (no explicit settings file)' }

# --- concurrency guards ---
$otherMaven = @(Get-CimInstance Win32_Process -Filter "Name='java.exe'" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -and $_.CommandLine -like '*org.codehaus.plexus.classworlds.launcher.Launcher*' -and $_.CommandLine -like '*FitnessAnalyzer*' })
if ($otherMaven.Count -gt 0) {
  $otherMaven | ForEach-Object { Write-Host ('  maven pid=' + $_.ProcessId + ' ' + $_.CommandLine) -ForegroundColor Red }
  Fail 'another Maven build for FitnessAnalyzer is running; wait for it to finish'
}
$runningApp = @(Get-Process -Name 'FitnessAnalyzer' -ErrorAction SilentlyContinue)
if ($runningApp.Count -gt 0) { Fail 'FitnessAnalyzer is running; close it before building (the app image/JAR may be locked)' }
$lockPath = Join-Path $tmpRoot 'build.lock'
if (Test-Path $lockPath) {
  $lockPid = 0
  $lockText = Get-Content $lockPath -ErrorAction SilentlyContinue | Select-Object -First 1
  [void][int]::TryParse($lockText, [ref]$lockPid)
  if ($lockPid -gt 0 -and (Get-Process -Id $lockPid -ErrorAction SilentlyContinue)) { Fail ('another build-rc1.ps1 is running (pid=' + $lockPid + ')') }
  Remove-Item $lockPath -Force
}
Set-Content -LiteralPath $lockPath -Value (($PID.ToString()) + "`n" + $stamp) -Encoding ASCII

$releaseDir = Join-Path $Root ('dist\' + $ReleaseName)
$stage = Join-Path $tmpRoot ('stage-' + $DisplayVersion + '-' + $stamp)
$buildLog = Join-Path $tmpRoot ('build-' + $DisplayVersion + '-' + $stamp + '.log')
$msiWorkRelative = '_rc1-work-' + $stamp
$msiWork = Join-Path $Root ('dist\' + $msiWorkRelative)
$mavenArgs = @('-B') + $settingsArgs + @('clean', 'package', '-Pexe', ('-Dapp.version=' + $Version))
if ($SkipTests) { $mavenArgs += @('-DskipTests', '-Djacoco.skip=true') }
$buildCommand = $Maven + ' ' + ($mavenArgs -join ' ')
Write-Step ('build command: ' + $buildCommand)
Write-Step ('build log: ' + $buildLog)
if ($ValidateOnly) {
  Write-Step 'ValidateOnly: preflight passed; no build executed.'
  Remove-Item $lockPath -Force
  exit 0
}

$published = $false
try {
  New-Item -ItemType Directory -Force $stage | Out-Null
  New-Item -ItemType Directory -Force $msiWork | Out-Null
  $sourceZipName = 'FitnessAnalyzer-' + $DisplayVersion + '-source.zip'
  $sourceZip = Join-Path $stage $sourceZipName
  Write-Step 'creating source archive from the target commit (git archive)'
  & git -C $Root archive --format=zip ('--prefix=FitnessAnalyzer-' + $DisplayVersion + '-src/') $targetFull -o $sourceZip 2>&1 | Out-Null
  if ($LASTEXITCODE -ne 0 -or -not (Test-Path $sourceZip)) { Fail 'git archive failed' }
  $sourceSha = Get-FileSha $sourceZip
  Write-Step ('source archive sha256=' + $sourceSha)

  Write-Step 'running Maven build (this can take several minutes)'
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = 'Continue'
  $buildOutput = & $Maven @mavenArgs 2>&1
  $mvnExit = $LASTEXITCODE
  $ErrorActionPreference = $prevEap
  $buildOutput | Tee-Object -FilePath $buildLog | Out-Host
  if ($mvnExit -ne 0) { Fail ('Maven build failed with exit code ' + $mvnExit + '; see ' + $buildLog) }
  $testSummary = ''
  $surefireDir = Join-Path $Root 'target\surefire-reports'
  if (Test-Path $surefireDir) {
    $testFiles = @(Get-ChildItem $surefireDir -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)
    $testTotal = 0; $testFailures = 0; $testErrors = 0; $testSkipped = 0
    foreach ($tf in $testFiles) {
      try {
        [xml]$xml = Get-Content -LiteralPath $tf.FullName -Encoding UTF8
        $testTotal += [int]$xml.testsuite.tests
        $testFailures += [int]$xml.testsuite.failures
        $testErrors += [int]$xml.testsuite.errors
        $testSkipped += [int]$xml.testsuite.skipped
      } catch { }
    }
    $testSummary = ('tests=' + $testTotal + ' failures=' + $testFailures + ' errors=' + $testErrors + ' skipped=' + $testSkipped)
    Write-Step ('test summary: ' + $testSummary)
  }

  $jarCandidates = @(Get-ChildItem (Join-Path $Root 'target') -Filter 'FitnessAnalyzer-*.jar' -ErrorAction Stop | Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object LastWriteTime -Descending)
  if ($jarCandidates.Count -eq 0) { Fail 'built JAR not found under target/' }
  $builtJar = $jarCandidates[0].FullName
  $builtJarName = $jarCandidates[0].Name
  $expectedJarName = 'FitnessAnalyzer-' + $internalMavenVersion + '.jar'
  if ($builtJarName -ne $expectedJarName) { Write-Step ('warning: built jar name ' + $builtJarName + ' differs from expected internal name ' + $expectedJarName) }
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $jarZip = [IO.Compression.ZipFile]::OpenRead($builtJar)
  try {
    $manifestEntry = $jarZip.GetEntry('META-INF/MANIFEST.MF')
    if (-not $manifestEntry) { Fail 'built JAR has no MANIFEST.MF' }
    $reader = New-Object IO.StreamReader($manifestEntry.Open())
    $manifestText = $reader.ReadToEnd(); $reader.Close()
  } finally { $jarZip.Dispose() }
  if ($manifestText -notmatch 'Main-Class:\s*app\.Launcher') { Fail 'built JAR Main-Class is not app.Launcher' }
  $jarSha = Get-FileSha $builtJar
  Write-Step ('jar sha256=' + $jarSha)

  $appImage = Join-Path $Root 'dist\FitnessAnalyzer'
  $appExe = Join-Path $appImage 'FitnessAnalyzer.exe'
  if (-not (Test-Path $appExe)) { Fail ('app image missing: ' + $appExe) }
  foreach ($dll in @('prism_sw.dll', 'glass.dll', 'jfxwebkit.dll')) {
    if (-not (Test-Path (Join-Path $appImage ('runtime\bin\' + $dll)))) { Fail ('app image runtime\bin missing JavaFX native: ' + $dll) }
  }
  $cfgPath = Join-Path $appImage 'app\FitnessAnalyzer.cfg'
  if (-not (Test-Path $cfgPath)) { Fail 'app image app/FitnessAnalyzer.cfg missing' }
  $cfgText = [IO.File]::ReadAllText($cfgPath)
  if ($cfgText -notmatch ('-Djpackage\.app-version=' + [regex]::Escape($Version))) { Fail ('app image cfg does not record app version ' + $Version) }
  $exeVersion = (Get-Item $appExe).VersionInfo.FileVersion
  Write-Step ('app image exe file version=' + $exeVersion)

  $jarOutName = 'FitnessAnalyzer-' + $DisplayVersion + '.jar'
  $jarOut = Join-Path $stage $jarOutName
  Copy-Item -LiteralPath $builtJar -Destination $jarOut -Force
  $portableName = 'FitnessAnalyzer-' + $DisplayVersion + '-portable-win-x64.zip'
  $portableOut = Join-Path $stage $portableName
  Write-Step 'creating portable zip'
  Compress-Archive -Path (Join-Path $appImage '*') -DestinationPath $portableOut -CompressionLevel Optimal -Force
  if (-not (Test-Path $portableOut)) { Fail 'portable zip was not created' }
  $portableSha = Get-FileSha $portableOut
  Write-Step ('portable sha256=' + $portableSha)

  $msiName = 'FitnessAnalyzer-' + $DisplayVersion + '-user.msi'
  $msiRelative = Join-Path $msiWorkRelative $msiName
  $msiOut = Join-Path $Root ('dist\' + $msiRelative)
  Write-Step ('building MSI ProductVersion=' + $Version)
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = 'Continue'
  $msiBuildOutput = & (Join-Path $PSScriptRoot 'build-msi-user.ps1') -Root $Root -AppImage $appImage -Version $Version -OutputName $msiRelative 2>&1
  $msiExit = $LASTEXITCODE
  $ErrorActionPreference = $prevEap
  $msiBuildOutput | Out-Host
  if ($msiExit -ne 0 -or -not (Test-Path $msiOut)) { Fail ('MSI build failed; see output above (exit ' + $msiExit + ')') }
  $msiProps = Get-MsiProperties $msiOut
  foreach ($required in @('ProductVersion', 'ProductCode', 'UpgradeCode', 'ProductName', 'Manufacturer')) {
    if (-not $msiProps.ContainsKey($required)) { Fail ('MSI property missing: ' + $required) }
  }
  if ($msiProps['ProductVersion'] -ne $Version) { Fail ('MSI ProductVersion ' + $msiProps['ProductVersion'] + ' != requested ' + $Version) }
  if ($msiProps['UpgradeCode'] -ne $expectedUpgradeCode) { Fail ('MSI UpgradeCode ' + $msiProps['UpgradeCode'] + ' != expected ' + $expectedUpgradeCode) }
  $devMsi = Join-Path $Root 'dist\release-3.4-dev\FitnessAnalyzer-3.4.0-dev-user.msi'
  $devMsiProductCode = ''
  if (Test-Path $devMsi) { $devMsiProductCode = (Get-MsiProperties $devMsi)['ProductCode'] }
  if ($devMsiProductCode -and $devMsiProductCode -eq $msiProps['ProductCode']) { Fail 'RC1 ProductCode equals the 3.4-dev ProductCode; UpgradeCode/MajorUpgrade would be invalid' }
  Write-Step ('msi ProductVersion=' + $msiProps['ProductVersion'] + ' ProductCode=' + $msiProps['ProductCode'] + ' UpgradeCode=' + $msiProps['UpgradeCode'])
  $msiSha = Get-FileSha $msiOut
  Write-Step ('msi sha256=' + $msiSha)
  Copy-Item -LiteralPath $msiOut -Destination (Join-Path $stage $msiName) -Force
  Remove-Item -Recurse -Force $msiWork -ErrorAction SilentlyContinue

  $notesName = 'RELEASE_NOTES.txt'
  $notesLines = @(
    'FitnessAnalyzer ' + $DisplayVersion + ' (3.4-C RC1 candidate; release MSI version ' + $Version + ')',
    '',
    ('Git target: ' + $targetFull),
    ('Internal Maven artifact version: ' + $internalMavenVersion),
    ('Build time: ' + (Get-Date).ToString('o')),
    ('Builder tests: ' + $(if ($SkipTests) { 'SKIPPED by -SkipTests (see full-build evidence from Lead)' } else { 'executed by this build' })),
    '',
    'Contents:',
    ('  ' + $jarOutName + ' - fat JAR (Main-Class app.Launcher)'),
    ('  ' + $msiName + ' - per-user MSI, ProductVersion ' + $Version + ', same UpgradeCode as 3.3/3.4-dev'),
    ('  ' + $portableName + ' - portable app image (bundled runtime, JavaFX natives)'),
    ('  ' + $sourceZipName + ' - source archive produced by git archive from the target commit'),
    '  BUILD_INFO.json / SHA256SUMS.txt - build provenance and hashes',
    '',
    'Install/upgrade:',
    '  The MSI is per-user (InstallScope=perUser, InstallPrivileges=limited) and does not require elevation.',
    ('  It uses MajorUpgrade with the fixed UpgradeCode ' + $expectedUpgradeCode + '.'),
    '  ProductVersion 3.4.1 upgrades an installed 3.4.0 (3.4-dev) and 3.3.0 package on the same user profile.',
    '  Same-version 3.4.0 to 3.4.0 is intentionally NOT supported; use 3.4.1 for RC1.',
    '',
    'Limitations:',
    '  Unsigned build (no production code-signing certificate on the build machine).',
    '  Cloud access is optional and disabled by default for local-first use; no production IdP/Cloud Server is deployed.',
    '  Verify SHA256SUMS.txt before installing. Do not distribute as a final signed production release.',
    '  See docs/3.4-C_RC1构建与安装验收.md for build and install/upgrade acceptance evidence.'
  )
  Set-Content -LiteralPath (Join-Path $stage $notesName) -Value $notesLines -Encoding UTF8

  $artifactNames = @($jarOutName, $msiName, $portableName, $sourceZipName, $notesName)
  $artifacts = @()
  foreach ($name in $artifactNames) {
    $path = Join-Path $stage $name
    if (-not (Test-Path $path)) { Fail ('staged artifact missing: ' + $name) }
    $artifacts += [ordered]@{ name = $name; bytes = (Get-Item $path).Length; sha256 = (Get-FileSha $path) }
  }
  $buildFinishedAt = (Get-Date)
  $info = [ordered]@{
    schemaVersion = 2
    product = 'FitnessAnalyzer'
    version = $Version
    displayVersion = $DisplayVersion
    releaseName = $ReleaseName
    phase = '3.4-C RC1'
    internalMavenVersion = $internalMavenVersion
    gitHead = $head
    targetSha = $targetFull
    gitBranch = $branch
    gitTree = $treeSha
    sourceClean = $true
    allowedUntracked = 'release/3.2.3/** (pre-existing historical artifacts)'
    allowedUntrackedCount = $allowedLines.Count
    sourceDirty = $false
    buildStartedAt = $scriptStartedAt.ToString('o')
    buildFinishedAt = $buildFinishedAt.ToString('o')
    buildCommand = $buildCommand
    testsRunByBuilder = (-not $SkipTests)
    testSummary = $testSummary
    javaVersion = $javaVersion
    javaHome = $env:JAVA_HOME
    mavenVersion = $mvnVersion
    os = [System.Environment]::OSVersion.VersionString
    sourceArchive = [ordered]@{ name = $sourceZipName; bytes = (Get-Item $sourceZip).Length; sha256 = $sourceSha; method = 'git archive --format=zip'; commit = $targetFull }
    appImage = [ordered]@{ appVersion = $Version; executable = 'FitnessAnalyzer.exe'; exeFileVersion = $exeVersion; javaFxNatives = @('prism_sw.dll', 'glass.dll', 'jfxwebkit.dll') }
    msi = [ordered]@{ name = $msiName; productVersion = $msiProps['ProductVersion']; productCode = $msiProps['ProductCode']; upgradeCode = $msiProps['UpgradeCode']; productName = $msiProps['ProductName']; manufacturer = $msiProps['Manufacturer']; devProductCodeCompared = $devMsiProductCode }
    artifacts = $artifacts
    notes = 'Built from a clean Git tree at targetSha. Artifacts are unsigned.'
  }
  $info | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $stage 'BUILD_INFO.json') -Encoding UTF8
  $sumLines = @()
  foreach ($file in (Get-ChildItem $stage -File | Where-Object { $_.Name -ne 'SHA256SUMS.txt' } | Sort-Object Name)) {
    $sumLines += ((Get-FileSha $file.FullName) + '  ' + $file.Name)
  }
  Set-Content -LiteralPath (Join-Path $stage 'SHA256SUMS.txt') -Value $sumLines -Encoding ASCII
  $manifestSha = Get-FileSha (Join-Path $stage 'SHA256SUMS.txt')

  # --- post-build git re-check: refuse to publish if source moved ---
  $headAfter = ((& git -C $Root rev-parse HEAD) | Select-Object -First 1).Trim()
  $statusAfter = Get-StatusLines
  $blockedAfter = @($statusAfter | Where-Object { -not [string]::IsNullOrWhiteSpace($_) -and -not (Test-AllowedStatusLine $_) })
  if ($headAfter -ne $head -or $blockedAfter.Count -gt 0) {
    $invalid = @('BUILD INVALID: source changed during the build.', ('headBefore=' + $head), ('headAfter=' + $headAfter), 'blocked status after build:') + $blockedAfter
    Set-Content -LiteralPath (Join-Path $stage 'BUILD_INVALID.txt') -Value $invalid -Encoding UTF8
    Fail ('source changed during the build; refusing to publish. Evidence kept at ' + $stage)
  }

  if (Test-Path $releaseDir) {
    if (-not $Force) { Fail ('release directory already exists: ' + $releaseDir + ' (use -Force to archive it first)') }
    $historyDir = Join-Path $tmpRoot 'history'
    New-Item -ItemType Directory -Force $historyDir | Out-Null
    $backup = Join-Path $historyDir ($ReleaseName + '-' + $stamp)
    Move-Item -LiteralPath $releaseDir -Destination $backup
    Write-Step ('archived existing release directory to ' + $backup)
  }
  New-Item -ItemType Directory -Force (Split-Path -Parent $releaseDir) | Out-Null
  Move-Item -LiteralPath $stage -Destination $releaseDir
  $published = $true

  Write-Host ''
  Write-Host '=== RC1 BUILD PASSED ===' -ForegroundColor Green
  Write-Output ('RELEASE_DIR=' + $releaseDir)
  Write-Output ('GIT_SHA=' + $targetFull)
  Write-Output ('JAR=' + $jarOutName + ' SHA256=' + $jarSha)
  Write-Output ('MSI=' + $msiName + ' SHA256=' + $msiSha + ' ProductVersion=' + $msiProps['ProductVersion'])
  Write-Output ('PORTABLE=' + $portableName + ' SHA256=' + $portableSha)
  Write-Output ('SOURCE_ARCHIVE=' + $sourceZipName + ' SHA256=' + $sourceSha)
  Write-Output ('BUILD_INFO=' + (Join-Path $releaseDir 'BUILD_INFO.json'))
  Write-Output ('SHA256SUMS=' + (Join-Path $releaseDir 'SHA256SUMS.txt') + ' SHA256=' + $manifestSha)
} finally {
  if (Test-Path $lockPath) { Remove-Item $lockPath -Force -ErrorAction SilentlyContinue }
  if (-not $published -and (Test-Path $stage)) { Write-Host ('[build-rc1] failed stage retained for diagnosis: ' + $stage) -ForegroundColor Yellow }
}