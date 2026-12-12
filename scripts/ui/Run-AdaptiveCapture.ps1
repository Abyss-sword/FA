# Adaptive UI capture: real JavaFX toolkit + software rendering + isolated synthetic data.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ui\Run-AdaptiveCapture.ps1 -Out target\capture\adaptive
# Requires lib\javafx-sdk-21 + lib\sqlite-jdbc-*.jar. Real user data is never touched.
param([string]$Out = "target\capture\adaptive")
$ErrorActionPreference = "Continue"
Set-Location (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
$repo = (Get-Location).Path
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "D:\Java\jdk-22" }
$java = Join-Path $jdk "bin\java.exe"
$javac = Join-Path $jdk "bin\javac.exe"
$mp = Join-Path $repo "lib\javafx-sdk-21\lib"
$mods = "javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base,javafx.swing"
$sqlite = (Get-ChildItem (Join-Path $repo "lib") -Filter "sqlite-jdbc-*.jar" | Select-Object -First 1).FullName
$zxing = (Get-ChildItem (Join-Path $env:USERPROFILE ".m2\repository\com\google\zxing\core") -Recurse -Filter "core-*.jar" -ErrorAction SilentlyContinue | Where-Object { $_.Name -notmatch "sources|javadoc" } | Select-Object -First 1).FullName
if (-not $zxing) { Write-Error "zxing core jar not found in local Maven repository"; exit 1 }
$deps = "$sqlite;$zxing"
$work = Join-Path $repo "target\adaptive-capture"
$tool = Join-Path $work "tool-classes"
$sourceRoot = Join-Path $repo "src"
$data = Join-Path $work ("data-" + [Guid]::NewGuid().ToString("N").Substring(0, 8))
$tmp = Join-Path $work "tmp"
$outPath = if ([System.IO.Path]::IsPathRooted($Out)) { $Out } else { Join-Path $repo $Out }
New-Item -ItemType Directory -Force $work, $tool, $data, $tmp, $outPath | Out-Null

# 把 src 直接放在 classpath 前面：截图始终使用最新的 properties 与 CSS，
# 不受上一次 mvn 构建遗留在 target\classes 里的旧资源影响。

$captureSource = Join-Path $repo "scripts\ui\AdaptiveCapture.java"
# 直接从源码编译截图工具及其依赖：不依赖上一次 mvn 构建的 target\classes，
# 也保证截图使用当前源码里的 UI（含未提交的改动）。
$compileLog = Join-Path $work "compile.log"
& $javac -encoding UTF-8 --module-path $mp --add-modules $mods -cp $deps -sourcepath $sourceRoot -d $tool $captureSource *> $compileLog
if ($LASTEXITCODE -ne 0) {
  Get-Content $compileLog -Encoding UTF8 | Select-Object -Last 30 | ForEach-Object { Write-Output $_ }
  Write-Error "AdaptiveCapture compile failed"; exit 1
}

$argsList = @(
  "--module-path", $mp,
  "--add-modules", $mods,
  "-Dfile.encoding=UTF-8",
  "-Dprism.order=sw",
  "-Dprism.forceGPU=false",
  "-Dfitnessanalyzer.adaptive.autoLifecycle.disabled=true",
  "-Djava.io.tmpdir=$tmp",
  "-Dfitnessanalyzer.dataDir=$data",
  "-cp", "$sourceRoot;$tool;$deps",
  "AdaptiveCapture", $outPath
)
$log = Join-Path $work "capture.log"
& $java @argsList *> $log
$code = $LASTEXITCODE
Get-Content $log -Encoding UTF8 | Where-Object {
  $_ -match "^(SNAP=|BLANK=|FAILED=|TOTAL=|SEED_PROGRESS=)" -or $_ -match "Exception|Error|CAPTURE_TIMEOUT"
} | Select-Object -First 80 | ForEach-Object { Write-Output $_ }
if ($code -ne 0) { Write-Error "AdaptiveCapture failed (blank, layout mismatch or failed screenshots); log: $log"; exit 1 }
$summary = Join-Path $outPath "summary.txt"
Write-Output ("Images: " + $outPath)
if (Test-Path $summary) { Get-Content $summary -Encoding UTF8 | ForEach-Object { Write-Output $_ } }