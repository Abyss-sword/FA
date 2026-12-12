# UI audit: in a real JavaFX toolkit, check every language x theme x page (and common dialogs)
# for truncated text and low contrast, and save snapshots. Run mvn package first (needs target\classes).
# Data is isolated under target\ui-audit; real user data is never touched.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ui\Run-UiAudit.ps1
param([string]$Out = "target\ui-audit\report")

$ErrorActionPreference = "Continue"
Set-Location (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
$repo = (Get-Location).Path
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "D:\Java\jdk-22" }
$java = Join-Path $jdk "bin\java.exe"
$javac = Join-Path $jdk "bin\javac.exe"
$mp = Join-Path $repo "lib\javafx-sdk-21\lib"
$mods = "javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base,javafx.swing"
$classes = Join-Path $repo "target\classes"
$sqlite = Join-Path $repo "lib\sqlite-jdbc-3.51.1.0.jar"
$work = Join-Path $repo "target\ui-audit"
$toolClasses = Join-Path $work "classes"
$data = Join-Path $work ("data-" + [Guid]::NewGuid().ToString("N").Substring(0, 8))
$tmp = Join-Path $work "tmp"
$outPath = if ([System.IO.Path]::IsPathRooted($Out)) { $Out } else { Join-Path $repo $Out }

New-Item -ItemType Directory -Force $work, $toolClasses, $data, $tmp, $outPath | Out-Null
& $javac -encoding UTF-8 --module-path $mp --add-modules $mods -cp "$classes;$sqlite" -d $toolClasses (Join-Path $repo "scripts\ui\UiAuditTool.java")
if ($LASTEXITCODE -ne 0) { Write-Error "UiAuditTool compile failed"; exit 1 }

$argsList = @(
  "--module-path", $mp,
  "--add-modules", $mods,
  "-Dfile.encoding=UTF-8",
  "-Djava.io.tmpdir=$tmp",
  "-Dfitnessanalyzer.dataDir=$data",
  "-cp", "$classes;$sqlite;$toolClasses",
  "UiAuditTool", $outPath
)
$output = & $java @argsList 2>&1
$output | Where-Object { $_ -match "^(LABELED_CHECKED|TRUNCATED|LOW_CONTRAST|SEED|SNAP_WARN|DIALOG_|AUDIT_TIMEOUT)" -or $_ -match "Exception|Error" } | ForEach-Object { Write-Output $_ }
if ($LASTEXITCODE -ne 0) { Write-Error "UiAuditTool run failed"; exit 1 }
Write-Output ("Report: " + $outPath)
