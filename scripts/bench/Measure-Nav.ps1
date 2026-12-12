# M2 navigation latency: switch 5 top-level tabs in a real JavaFX toolkit (TabPane.select + applyCss + layout).
# Writes only target/bench; data dir is isolated to target/bench/nav-data.
param([string]$Runs = "10")

$ErrorActionPreference = "Continue"
Set-Location (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
$repo = (Get-Location).Path
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "D:\Java\jdk-22" }
$java = Join-Path $jdk "bin\java.exe"
$javac = Join-Path $jdk "bin\javac.exe"
$mp = Join-Path $repo "lib\javafx-sdk-21\lib"
$mods = "javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base"
$classes = Join-Path $repo "target\classes"
$sqlite = Join-Path $repo "lib\sqlite-jdbc-3.51.1.0.jar"
$bench = Join-Path $repo "target\bench"
$probeClasses = Join-Path $bench "nav-probe-classes"
$data = Join-Path $bench "nav-data"
$tmp = Join-Path $bench "nav-tmp"
$jsonPath = Join-Path $bench "nav-latest.json"

New-Item -ItemType Directory -Force $bench, $probeClasses, $data, $tmp | Out-Null
Write-Output "==> M2 navigation switch measurement"
Write-Output ("JAVA: " + $java)

& $javac -encoding UTF-8 --module-path $mp --add-modules $mods -cp "$classes;$sqlite" -d $probeClasses (Join-Path $repo "scripts\bench\NavProbe.java")
if ($LASTEXITCODE -ne 0) { Write-Error "NavProbe compile failed"; exit 1 }

$argsList = @(
  "--module-path", $mp,
  "--add-modules", $mods,
  "-Dfile.encoding=UTF-8",
  "-Djava.io.tmpdir=$tmp",
  "-Dfitnessanalyzer.dataDir=$data",
  "-cp", "$classes;$sqlite;$probeClasses",
  "NavProbe", $jsonPath
)
$output = & $java @argsList 2>&1
$output | ForEach-Object { Write-Output $_ }
if ($LASTEXITCODE -ne 0) { Write-Error "NavProbe run failed"; exit 1 }

$p50 = ($output | Where-Object { $_ -match "^NAV_P50_MS=" } | Select-Object -First 1) -replace "^NAV_P50_MS=", ""
$p95 = ($output | Where-Object { $_ -match "^NAV_P95_MS=" } | Select-Object -First 1) -replace "^NAV_P95_MS=", ""
Write-Output ""
Write-Output ("Navigation: P50=" + $p50 + " ms, P95=" + $p95 + " ms (target <=300 ms; TabPane.select+applyCss+layout)")
Write-Output ("Result: " + $jsonPath)