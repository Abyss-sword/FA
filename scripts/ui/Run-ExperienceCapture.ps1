# Experience capture: real JavaFX toolkit, software rendering, isolated synthetic data.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ui\Run-ExperienceCapture.ps1 -Out target\capture\before
# Requires: mvn package (target\classes) and lib\javafx-sdk-21 + lib\sqlite-jdbc-*.jar
param([string]$Out = "target\capture\latest")
$ErrorActionPreference = "Stop"
Set-Location (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
$repo = (Get-Location).Path
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "D:\Java\jdk-22" }
$mp = Join-Path $repo "lib\javafx-sdk-21\lib"
$mods = "javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base,javafx.swing"
$classes = Join-Path $repo "target\classes"
$sqlite = (Get-ChildItem (Join-Path $repo "lib") -Filter "sqlite-jdbc-*.jar" | Select-Object -First 1).FullName
$work = Join-Path $repo "target\experience-capture"
$tool = Join-Path $work "tool-classes"
$data = Join-Path $work ("data-" + [Guid]::NewGuid().ToString("N").Substring(0, 8))
$tmp = Join-Path $work "tmp"
$outPath = if ([System.IO.Path]::IsPathRooted($Out)) { $Out } else { Join-Path $repo $Out }
New-Item -ItemType Directory -Force $work, $tool, $data, $tmp, $outPath | Out-Null
& "$jdk\bin\javac.exe" -encoding UTF-8 --module-path $mp --add-modules $mods -cp "$classes;$sqlite" -d $tool (Join-Path $repo "scripts\ui\ExperienceCapture.java")
if ($LASTEXITCODE -ne 0) { Write-Error "ExperienceCapture compile failed"; exit 1 }
$argsList = @(
  "--module-path", $mp,
  "--add-modules", $mods,
  "-Dfile.encoding=UTF-8",
  "-Dprism.order=sw",
  "-Dprism.forceGPU=false",
  "-Djava.io.tmpdir=$tmp",
  "-Dfitnessanalyzer.dataDir=$data",
  "-cp", "$classes;$sqlite;$tool",
  "ExperienceCapture", $outPath
)
$output = & "$jdk\bin\java.exe" @argsList 2>&1
$output | Where-Object { $_ -match "^(TOTAL=|BLANK=|FAILED=|CAPTURE_TIMEOUT)" -or $_ -match "Exception|Error" } | Select-Object -First 40 | ForEach-Object { Write-Output $_ }
if ($LASTEXITCODE -ne 0) { Write-Error "ExperienceCapture failed (blank or failed screenshots)"; exit 1 }
Write-Output ("Captured: " + $outPath)