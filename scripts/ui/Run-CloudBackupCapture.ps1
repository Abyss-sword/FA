param(
    [string]$Out = "docs\evidence\3.5-a\ui",
    [string]$Classes = "target\classes"
)
$ErrorActionPreference = "Stop"
Set-Location (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
$repo = (Get-Location).Path
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "D:\Java\jdk-22" }
$mp = Join-Path $repo "lib\javafx-sdk-21\lib"
$mods = "javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base,javafx.swing"
$sqlite = (Get-ChildItem (Join-Path $repo "lib") -Filter "sqlite-jdbc-*.jar" | Select-Object -First 1).FullName
if (-not (Test-Path $mp)) { throw "JavaFX SDK not found: $mp" }
if (-not (Test-Path $sqlite)) { throw "sqlite-jdbc jar not found under lib/" }
$work = Join-Path $repo "target\cloud-backup-capture"
$tool = Join-Path $work "tool"
$resources = Join-Path $work "resources"
$data = Join-Path $work "data"
$tmp = Join-Path $work "tmp"
$outPath = if ([System.IO.Path]::IsPathRooted($Out)) { $Out } else { Join-Path $repo $Out }
New-Item -ItemType Directory -Force $work, $tool, $resources, $data, $tmp, $outPath | Out-Null
Copy-Item (Join-Path $repo "src\messages_zh_CN.properties") $resources -Force
Copy-Item (Join-Path $repo "src\messages_en_US.properties") $resources -Force

Write-Output "Compiling CloudBackupCapture..."
$args = @("-encoding", "UTF-8", "--module-path", $mp, "--add-modules", $mods,
    "-cp", "$Classes;$sqlite", "-d", $tool,
    (Join-Path $repo "scripts\ui\CloudBackupCapture.java"))
$previous = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& "$jdk\bin\javac.exe" @args
$compileExit = $LASTEXITCODE
$ErrorActionPreference = $previous
if ($compileExit -ne 0) { throw "CloudBackupCapture compile failed" }

Write-Output "Rendering cloud backup page (real JavaFX, software rendering)..."
$runArgs = @(
    "--module-path", $mp,
    "--add-modules", $mods,
    "-Dfile.encoding=UTF-8",
    "-Dprism.order=sw",
    "-Dprism.forceGPU=false",
    "-Djava.io.tmpdir=$tmp",
    "-Dfitnessanalyzer.dataDir=$data",
    "-cp", "$tool;$resources;$Classes;$sqlite",
    "CloudBackupCapture", $outPath
)
$previous = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$output = & "$jdk\bin\java.exe" @runArgs 2>&1
$runExit = $LASTEXITCODE
$ErrorActionPreference = $previous
$output | Where-Object { $_ -match "^(TOTAL=|PROBLEMS=|PROBLEM=|OUT=)" -or $_ -match "Exception|Error" } |
    Select-Object -First 40 | ForEach-Object { Write-Output $_ }
if ($runExit -ne 0) {
    $output | Select-Object -Last 40 | ForEach-Object { Write-Output $_ }
    throw ("CloudBackupCapture failed (exit " + $runExit + ")")
}
$count = (Get-ChildItem $outPath -Filter 'cloud-backup-*.png' | Measure-Object).Count
Write-Output ("Captured " + $count + " PNG files: " + $outPath)
