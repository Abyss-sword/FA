param(
  [string]$Root = "",
  [string]$Commit = "",
  [string]$ReleaseName = "release-3.5-beta",
  [string]$Version = "3.5.0",
  [string]$Stage = "3.5-Beta",
  [string]$MavenSettings = "D:/Java/_m2settings.xml",
  [string]$BuildLog = "",
  [switch]$Force
)
$ErrorActionPreference = "Stop"
if (-not $Root) {
  if ($PSScriptRoot) { $Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot) } else { $Root = (Get-Location).Path }
}
$Root = (Resolve-Path -LiteralPath $Root).Path
Set-Location $Root
$releaseDir = Join-Path $Root ("dist/" + $ReleaseName)
$tmpRoot = Join-Path $Root ".runtime-tmp/assemble"
New-Item -ItemType Directory -Force $tmpRoot | Out-Null
$checks = [ordered]@{}
$limitations = @()
function Write-Step([string]$text) { Write-Host ("[assemble] " + $text) }
function Fail([string]$msg) { throw ("[assemble] " + $msg) }
function Get-FileSha([string]$path) { (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLower() }
function Get-Text([string]$path) { if (Test-Path -LiteralPath $path) { return (Get-Content -LiteralPath $path -Raw -ErrorAction SilentlyContinue) } return "" }

# ---- preflight
if (-not $Commit) { $Commit = (& git rev-parse HEAD).Trim() }
$Commit = $Commit.Trim()
$head = (& git rev-parse HEAD).Trim()
$status = @(& git status --porcelain=v1)
if ($status.Count -gt 0) { Fail ("working tree not clean:`n" + ($status -join "`n")) }
if ($head -ne $Commit) { Write-Step ("note: assembling build commit " + $Commit + " while HEAD is " + $head + " (post-build verification commits only; jar provenance check below)") }
$branch = (& git rev-parse --abbrev-ref HEAD).Trim()
$jar = Join-Path $Root ("target/FitnessAnalyzer-" + $Version + ".jar")
if (-not (Test-Path -LiteralPath $jar)) { Fail ("built jar missing: " + $jar + " (run mvn clean package -Pexe first)") }
$appImage = Join-Path $Root "dist/FitnessAnalyzer"
$appExe = Join-Path $appImage "FitnessAnalyzer.exe"
if (-not (Test-Path -LiteralPath $appExe)) { Fail ("app image missing: " + $appExe) }
$requiredDlls = @("prism_sw.dll", "glass.dll", "javafx_font.dll", "msvcp140.dll", "vcruntime140.dll")
foreach ($d in $requiredDlls) {
  if (-not (Test-Path -LiteralPath (Join-Path $appImage ("runtime/bin/" + $d)))) { Fail ("app image runtime/bin missing required DLL: " + $d) }
}
$cfg = Join-Path $appImage "app/FitnessAnalyzer.cfg"
if (-not (Test-Path -LiteralPath $cfg)) { Fail "app image cfg missing" }
$cfgText = Get-Text $cfg
if ($cfgText -notmatch ("-Djpackage.app-version=" + [regex]::Escape($Version))) { Fail ("app image cfg does not record app version " + $Version) }
$appImageJar = @(Get-ChildItem -LiteralPath (Join-Path $appImage "app") -Filter "FitnessAnalyzer-*.jar" | Where-Object { $_.Name -notmatch "sources|javadoc" } | Select-Object -First 1)
if ($appImageJar.Count -ne 1) { Fail "app image jar not found" }
$jarSha = Get-FileSha $jar
$appImageJarSha = Get-FileSha $appImageJar[0].FullName
if ($appImageJarSha -ne $jarSha) { Fail ("app image jar sha " + $appImageJarSha + " != target jar sha " + $jarSha) }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$vpText = ""
$manifestText = ""
$jarZip = [System.IO.Compression.ZipFile]::OpenRead($jar)
try {
  $vpEntry = $jarZip.GetEntry("version.properties")
  if ($vpEntry) { $reader = New-Object IO.StreamReader($vpEntry.Open()); $vpText = $reader.ReadToEnd(); $reader.Close() }
  $mfEntry = $jarZip.GetEntry("META-INF/MANIFEST.MF")
  if ($mfEntry) { $reader2 = New-Object IO.StreamReader($mfEntry.Open()); $manifestText = $reader2.ReadToEnd(); $reader2.Close() }
} finally { $jarZip.Dispose() }
$jarCommit = ""
if ($vpText -match "gitCommit=([0-9a-fA-F]{7,40})") { $jarCommit = $Matches[1] }
if ($jarCommit -ne $Commit) { Fail ("jar version.properties gitCommit=" + $jarCommit + " != requested build commit " + $Commit) }
if ($manifestText -notmatch "Main-Class:\s*app\.Launcher") { Fail "jar Main-Class is not app.Launcher" }
Write-Step ("jar provenance OK: version.properties gitCommit=" + $jarCommit + " Main-Class=app.Launcher")
$exeVersion = (Get-Item -LiteralPath $appExe).VersionInfo.FileVersion
Write-Step ("commit=" + $Commit + " branch=" + $branch + " assembledAtHead=" + $head)
Write-Step ("jar=" + $jar + " sha256=" + $jarSha + " bytes=" + (Get-Item $jar).Length)
Write-Step ("appImageJarSha256=" + $appImageJarSha + " exeVersion=" + $exeVersion)

# ---- test summary from surefire
$surefire = Join-Path $Root "target/surefire-reports"
$testTotal = 0; $testFailures = 0; $testErrors = 0; $testSkipped = 0; $testFiles = 0
$failedSuites = @()
if (Test-Path -LiteralPath $surefire) {
  foreach ($tf in @(Get-ChildItem -LiteralPath $surefire -Filter "TEST-*.xml" -ErrorAction SilentlyContinue)) {
    try {
      [xml]$xml = Get-Content -LiteralPath $tf.FullName -Encoding UTF8
      $testTotal += [int]$xml.testsuite.tests; $testFailures += [int]$xml.testsuite.failures
      $testErrors += [int]$xml.testsuite.errors; $testSkipped += [int]$xml.testsuite.skipped; $testFiles++
      if ([int]$xml.testsuite.failures -gt 0 -or [int]$xml.testsuite.errors -gt 0) { $failedSuites += $tf.BaseName }
    } catch { }
  }
}
$testSummary = ("tests=" + $testTotal + " failures=" + $testFailures + " errors=" + $testErrors + " skipped=" + $testSkipped + " suites=" + $testFiles)
if ($testTotal -le 0) { Fail "no surefire test results found; final artifacts must come from a build that ran the full test suite" }
if ($testFailures -ne 0 -or $testErrors -ne 0) { Fail ("test suite had failures/errors: " + $testSummary + " failedSuites=" + ($failedSuites -join ", ")) }
if ($testSkipped -gt 0) { $limitations += ("test suite skipped=" + $testSkipped + " (see surefire reports)") }
Write-Step ("testSummary=" + $testSummary)

# ---- release dir
if (Test-Path -LiteralPath $releaseDir) {
  if (-not $Force) { Fail ("release dir exists: " + $releaseDir + " (rerun with -Force to archive it)") }
  $archive = Join-Path $Root ("dist/_archive-" + $ReleaseName + "-" + (Get-Date -Format "yyyyMMdd-HHmmss"))
  Move-Item -LiteralPath $releaseDir -Destination $archive
  Write-Step ("archived previous release dir to " + $archive)
}
New-Item -ItemType Directory -Force $releaseDir | Out-Null

# ---- jar
$jarName = "FitnessAnalyzer-" + $Version + ".jar"
Copy-Item -LiteralPath $jar -Destination (Join-Path $releaseDir $jarName) -Force
Write-Step ("copied jar -> " + $jarName)

# ---- portable zip (top folder FitnessAnalyzer/, matches 3.5-A layout)
$portableName = "FitnessAnalyzer-" + $Version + "-portable-win-x64.zip"
$portablePath = Join-Path $releaseDir $portableName
Add-Type -AssemblyName System.IO.Compression.FileSystem
if (Test-Path -LiteralPath $portablePath) { Remove-Item -LiteralPath $portablePath -Force }
[System.IO.Compression.ZipFile]::CreateFromDirectory($appImage, $portablePath, [System.IO.Compression.CompressionLevel]::Optimal, $true)
$portableSha = Get-FileSha $portablePath
Write-Step ("portable=" + $portableName + " sha256=" + $portableSha + " bytes=" + (Get-Item $portablePath).Length)

# verify jar inside portable by real extraction
$peek = Join-Path $tmpRoot "portable-peek"
if (Test-Path -LiteralPath $peek) { Remove-Item -LiteralPath $peek -Recurse -Force }
[System.IO.Compression.ZipFile]::ExtractToDirectory($portablePath, $peek)
$innerJar = @(Get-ChildItem -LiteralPath $peek -Recurse -Filter ("FitnessAnalyzer-" + $Version + ".jar") | Select-Object -First 1)
if ($innerJar.Count -ne 1) { Fail "portable zip does not contain expected app jar" }
$portableInnerJarSha = Get-FileSha $innerJar[0].FullName
if ($portableInnerJarSha -ne $jarSha) { Fail ("portable inner jar sha " + $portableInnerJarSha + " != " + $jarSha) }
Write-Step ("portable inner jar sha256=" + $portableInnerJarSha + " OK")

# ---- MSI (per-user, WiX 3.14 user MSI built from the app image)
$msiName = "FitnessAnalyzer-" + $Version + "-user.msi"
$msiPath = Join-Path $releaseDir $msiName
$msiExit = -1
$prevEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
try {
  $msiBuildOut = & (Join-Path $PSScriptRoot "build-msi-user.ps1") -Root $Root -AppImage $appImage -Version $Version -OutputName ($ReleaseName + "/" + $msiName) 2>&1
  $msiExit = $LASTEXITCODE
} finally { $ErrorActionPreference = $prevEap }
$msiBuildOut | Out-Host
if ($msiExit -ne 0 -or -not (Test-Path -LiteralPath $msiPath)) { Fail ("MSI build failed exit=" + $msiExit) }
$msiSha = Get-FileSha $msiPath
Write-Step ("msi=" + $msiName + " sha256=" + $msiSha + " bytes=" + (Get-Item $msiPath).Length)

# verify app jar inside MSI via administrative install (/a, no machine install)
$msiExtract = Join-Path $tmpRoot "msi-peek"
$msiAdminLog = Join-Path $tmpRoot "msi-admin-extract.log"
$msiInnerJarSha = ""
$msiExtractMethod = "none"
try {
  if (Test-Path -LiteralPath $msiExtract) { Remove-Item -LiteralPath $msiExtract -Recurse -Force }
  New-Item -ItemType Directory -Force $msiExtract | Out-Null
  $argLine = "/a `"" + $msiPath + "`" /qn TARGETDIR=`"" + $msiExtract + "`" /l*v `"" + $msiAdminLog + "`""
  $p = Start-Process -FilePath "msiexec.exe" -ArgumentList $argLine -Wait -PassThru
  if ($p.ExitCode -eq 0) {
    $adminJar = @(Get-ChildItem -LiteralPath $msiExtract -Recurse -Filter ("FitnessAnalyzer-" + $Version + ".jar") -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($adminJar.Count -eq 1) { $msiInnerJarSha = Get-FileSha $adminJar[0].FullName; $msiExtractMethod = "msiexec /a administrative extract" }
    else { $limitations += "MSI administrative extract succeeded but app jar was not found; jar hash will be verified from the per-user install during acceptance." }
  } else {
    $limitations += ("MSI administrative extract exit=" + $p.ExitCode + "; jar hash will be verified from the per-user install during acceptance.")
  }
} catch {
  $limitations += ("MSI administrative extract failed: " + $_.Exception.Message)
}
if ($msiInnerJarSha) {
  if ($msiInnerJarSha -ne $jarSha) { Fail ("MSI inner jar sha " + $msiInnerJarSha + " != " + $jarSha) }
  Write-Step ("MSI inner jar sha256=" + $msiInnerJarSha + " OK (" + $msiExtractMethod + ")")
} else {
  Write-Step "MSI inner jar hash not verified by administrative extract; acceptance install will verify it"
}

# ---- source archive from the exact build commit
$sourceName = "FitnessAnalyzer-" + $Version + "-source.zip"
$sourcePath = Join-Path $releaseDir $sourceName
if (Test-Path -LiteralPath $sourcePath) { Remove-Item -LiteralPath $sourcePath -Force }
& git -C $Root archive --format=zip --output $sourcePath $Commit
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $sourcePath)) { Fail "git archive failed" }
$sourceSha = Get-FileSha $sourcePath
Write-Step ("source=" + $sourceName + " sha256=" + $sourceSha + " bytes=" + (Get-Item $sourcePath).Length + " commit=" + $Commit)

# source archive self-check: regenerate second archive from same commit and compare sha
$sourceCheck = Join-Path $tmpRoot "source-check.zip"
if (Test-Path -LiteralPath $sourceCheck) { Remove-Item -LiteralPath $sourceCheck -Force }
& git -C $Root archive --format=zip --output $sourceCheck $Commit
$sourceSha2 = Get-FileSha $sourceCheck
if ($sourceSha2 -ne $sourceSha) {
  $limitations += "git archive zip output is not byte-reproducible on this host; source archive recorded by sha256 and commit."
  Write-Step ("source archive regeneration sha differs (non-deterministic zip metadata): " + $sourceSha + " vs " + $sourceSha2)
} else {
  $checks.sourceArchiveReproducible = $true
}

# ---- BUILD_INFO.txt
$artifactRows = @()
foreach ($name in @($msiName, $portableName, $jarName, $sourceName)) {
  $p = Join-Path $releaseDir $name
  $artifactRows += ("  " + $name + " bytes=" + (Get-Item $p).Length + " sha256=" + (Get-FileSha $p))
}
$javaLine = ""
try {
  $prev = $ErrorActionPreference; $ErrorActionPreference = "Continue"
  $javaLine = [string]((& "D:/Java/jdk-22/bin/java.exe" -version 2>&1) | Select-Object -First 1)
  $ErrorActionPreference = $prev
} catch { }
$mvnLine = ""
try {
  $prev = $ErrorActionPreference; $ErrorActionPreference = "Continue"
  $mvnLine = ((& mvn.cmd -v 2>&1 | Select-Object -First 3) -join " ")
  $ErrorActionPreference = $prev
} catch { }
$buildTime = ""
if ($BuildLog -and (Test-Path -LiteralPath $BuildLog)) { $buildTime = (Get-Item -LiteralPath $BuildLog).LastWriteTime.ToString("o") }
if (-not $buildTime) { $buildTime = (Get-Item -LiteralPath $jar).LastWriteTime.ToString("o") }
$os = [System.Environment]::OSVersion.VersionString
$buildInfoLines = @(
  "product=FitnessAnalyzer",
  ("version=" + $Version),
  ("stage=" + $Stage + " (beta candidate; pom/app version intentionally kept at " + $Version + ")"),
  ("commit=" + $Commit),
  ("gitBranch=" + $branch),
  ("assembledAtHead=" + $head),
  ("buildTime=" + $buildTime),
  "buildCommand=mvn -B -s D:/Java/_m2settings.xml -Pexe -Dgit.commit=<commit> clean package (full tests + jpackage app-image)",
  ("javaVersion=" + $javaLine),
  "javaHome=D:/Java/jdk-22",
  ("maven=" + $mvnLine),
  ("os=" + $os),
  ("tests=" + $testSummary),
  ("jar=" + $jarName),
  ("jarSha256=" + $jarSha),
  ("portable=" + $portableName),
  ("portableSha256=" + $portableSha),
  ("msi=" + $msiName),
  ("msiSha256=" + $msiSha),
  ("source=" + $sourceName),
  ("sourceSha256=" + $sourceSha),
  ("sourceArchiveCommit=" + $Commit),
  ("appImageJarSha256=" + $appImageJarSha),
  ("portableInnerJarSha256=" + $portableInnerJarSha),
  ("msiInnerJarSha256=" + $(if ($msiInnerJarSha) { $msiInnerJarSha } else { "not-verified-by-admin-extract; see docs/3.5-R_A1 acceptance" })),
  ("msiAppImageExeVersion=" + $exeVersion),
  "signing=none (artifacts are unsigned; no production code-signing certificate on the build host)",
  "installScope=perUser (MSI InstallScope=perUser, InstallPrivileges=limited; no admin required)",
  "notes=3.5-Beta candidate from commit " + $Commit + "; full test suite run by the same Maven build; JavaFX native DLLs verified in app-image runtime/bin; see docs/3.5-R_A1_制品与安装验收.md"
)
if ($limitations.Count -gt 0) { foreach ($lim in $limitations) { $buildInfoLines += ("limitation=" + $lim) } }
$buildInfoPath = Join-Path $releaseDir "BUILD_INFO.txt"
Set-Content -LiteralPath $buildInfoPath -Value $buildInfoLines -Encoding UTF8

$notesLines = @(
  ("FitnessAnalyzer " + $Version + " " + $Stage + " candidate"),
  "",
  ("Commit: " + $Commit + " (branch " + $branch + ")"),
  ("Build time: " + $buildTime),
  "",
  "Artifacts:",
  ("  " + $jarName + " - fat JAR (Main-Class app.Launcher; requires Java 22 + JavaFX 21 when run directly)"),
  ("  " + $msiName + " - per-user MSI (no admin required), includes bundled runtime and JavaFX native DLLs"),
  ("  " + $portableName + " - portable app image zip (unzip and run FitnessAnalyzer.exe; no Java required)"),
  ("  " + $sourceName + " - source archive from the exact build commit"),
  "  BUILD_INFO.txt / SHA256SUMS.txt - provenance and hashes",
  "",
  "Verification: see docs/3.5-R_A1_制品与安装验收.md for real launch, workflow, restart, install and uninstall evidence.",
  "Signing: unsigned (no production certificate on the build host).",
  "Verify SHA256SUMS.txt before distributing or installing."
)
$notesPath = Join-Path $releaseDir "RELEASE_NOTES.txt"
Set-Content -LiteralPath $notesPath -Value $notesLines -Encoding UTF8

# ---- SHA256SUMS.txt over everything except itself; then recompute check
$sumPath = Join-Path $releaseDir "SHA256SUMS.txt"
$sumLines = @()
foreach ($file in @(Get-ChildItem -LiteralPath $releaseDir -File | Where-Object { $_.Name -ne "SHA256SUMS.txt" } | Sort-Object Name)) {
  $sumLines += ((Get-FileSha $file.FullName) + "  " + $file.Name)
}
Set-Content -LiteralPath $sumPath -Value $sumLines -Encoding ASCII
$recheckErrors = @()
foreach ($line in (Get-Content -LiteralPath $sumPath -Encoding ASCII)) {
  if (-not $line.Trim()) { continue }
  $parts = $line -split "\s+", 2
  if ($parts.Count -ne 2) { $recheckErrors += ("bad line: " + $line); continue }
  $expect = $parts[0]; $name = $parts[1]
  $actual = Get-FileSha (Join-Path $releaseDir $name)
  if ($actual -ne $expect) { $recheckErrors += ($name + " sha mismatch") }
}
if ($recheckErrors.Count -gt 0) { Fail ("SHA256SUMS self-check failed: " + ($recheckErrors -join "; ")) }
$sumSha = Get-FileSha $sumPath

# ---- dump machine-readable summary
$summary = [ordered]@{
  releaseDir = $releaseDir
  commit = $Commit
  branch = $branch
  jar = @{ name = $jarName; sha256 = $jarSha; bytes = (Get-Item (Join-Path $releaseDir $jarName)).Length }
  portable = @{ name = $portableName; sha256 = $portableSha; bytes = (Get-Item $portablePath).Length; innerJarSha256 = $portableInnerJarSha }
  msi = @{ name = $msiName; sha256 = $msiSha; bytes = (Get-Item $msiPath).Length; innerJarSha256 = $msiInnerJarSha; method = $msiExtractMethod }
  source = @{ name = $sourceName; sha256 = $sourceSha; bytes = (Get-Item $sourcePath).Length; archiveCommit = $Commit }
  testSummary = $testSummary
  signing = "none"
  limitations = $limitations
  sha256sums = @{ sha256 = $sumSha; entries = (Get-Content -LiteralPath $sumPath).Count }
}
$summaryPath = Join-Path $tmpRoot "assemble-summary.json"
$summary | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $summaryPath -Encoding UTF8
Write-Step ("BUILD_INFO=" + $buildInfoPath)
Write-Step ("SHA256SUMS=" + $sumPath + " sha256=" + $sumSha)
Write-Step ("summary=" + $summaryPath)
Write-Host ""
Write-Host "=== ASSEMBLE PASSED ==="
Write-Output ("RELEASE_DIR=" + $releaseDir)
Write-Output ("GIT_SHA=" + $Commit)
Write-Output ("JAR_SHA256=" + $jarSha)
Write-Output ("MSI_SHA256=" + $msiSha)
Write-Output ("PORTABLE_SHA256=" + $portableSha)
Write-Output ("SOURCE_SHA256=" + $sourceSha)
Write-Output ("TESTS=" + $testSummary)
