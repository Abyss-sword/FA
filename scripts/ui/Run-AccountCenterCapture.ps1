param(
    [string]$Out = "docs\evidence\3.4-c",
    [string]$Classes = "target\classes"
)
$ErrorActionPreference = "Stop"
Set-Location (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
$repo = (Get-Location).Path
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "D:\Java\jdk-22" }
$mp = Join-Path $repo "lib\javafx-sdk-21\lib"
$mods = "javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base,javafx.swing"
$sqlite = (Get-ChildItem (Join-Path $repo "lib") -Filter "sqlite-jdbc-*.jar" | Select-Object -First 1).FullName
$work = Join-Path $repo "target\account-center-capture"
$support = Join-Path $work "support"
$tool = Join-Path $work "tool"
$resources = Join-Path $work "resources"
$data = Join-Path $work "data"
$tmp = Join-Path $work "tmp"
$outPath = if ([System.IO.Path]::IsPathRooted($Out)) { $Out } else { Join-Path $repo $Out }
New-Item -ItemType Directory -Force $work, $support, $tool, $resources, $data, $tmp, $outPath | Out-Null

# 最新文案优先于构建产物，避免 target/classes 里是旧 properties。
Copy-Item (Join-Path $repo "src\messages_zh_CN.properties") $resources -Force
Copy-Item (Join-Path $repo "src\messages_en_US.properties") $resources -Force

Write-Output "Compiling fake IdP/Cloud support classes..."
$supportFiles = Get-ChildItem (Join-Path $repo "test\cloud\support") -Filter "*.java" | ForEach-Object { $_.FullName }
$supportArgs = @("-encoding", "UTF-8", "-cp", "$Classes;$sqlite", "-d", $support) + $supportFiles
$previousEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& "$jdk\bin\javac.exe" @supportArgs
$supportExit = $LASTEXITCODE
$ErrorActionPreference = $previousEap
if ($supportExit -ne 0) { Write-Error "Fake cloud support compile failed"; exit 1 }

Write-Output "Compiling AccountCenterCapture..."
$toolArgs = @("-encoding", "UTF-8", "--module-path", $mp, "--add-modules", $mods,
    "-cp", "$support;$Classes;$sqlite", "-d", $tool,
    (Join-Path $repo "scripts\ui\AccountCenterCapture.java"))
$previousEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& "$jdk\bin\javac.exe" @toolArgs
$toolExit = $LASTEXITCODE
$ErrorActionPreference = $previousEap
if ($toolExit -ne 0) { Write-Error "AccountCenterCapture compile failed"; exit 1 }

Write-Output "Rendering account center states (real JavaFX toolkit, software rendering)..."
$runArgs = @(
    "--module-path", $mp,
    "--add-modules", $mods,
    "-Dfile.encoding=UTF-8",
    "-Dprism.order=sw",
    "-Dprism.forceGPU=false",
    "-Djava.io.tmpdir=$tmp",
    "-Dfitnessanalyzer.dataDir=$data",
    "-cp", "$tool;$support;$resources;$Classes;$sqlite",
    "AccountCenterCapture", $outPath
)
$previousEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$output = & "$jdk\bin\java.exe" @runArgs 2>&1
$runExit = $LASTEXITCODE
$ErrorActionPreference = $previousEap
$output | Where-Object {
    $_ -match "^(TOTAL=|FAILED=|SENSITIVE=|OUT=|PROBLEM=|CAPTURE_TIMEOUT)" -or
    $_ -match "Exception|Error"
} | Select-Object -First 60 | ForEach-Object { Write-Output $_ }
if ($runExit -ne 0) {
    Write-Error "AccountCenterCapture failed (non-zero exit)"
    exit 1
}
Write-Output ("Captured: " + $outPath)
