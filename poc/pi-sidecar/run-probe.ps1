# FA 3.0 M0 Pi Agent sidecar PoC - one-command probe runner (PowerShell)
# Usage:  .\run-probe.ps1
$ErrorActionPreference = "Stop"
$root = $PSScriptRoot
Set-Location $root

# 1) resolve node: system node first, then the DSH bundled runtime
$node = $null
$cmd = Get-Command node -ErrorAction SilentlyContinue
if ($cmd -and $cmd.Source) { $node = $cmd.Source }
if (-not $node) {
  $fallback = Join-Path $env:USERPROFILE ".dsh\dsh-runtimes\dsh-primary-runtime\dependencies\node\bin\node.exe"
  if (Test-Path -LiteralPath $fallback) { $node = $fallback }
}
if (-not $node) { throw "node.exe not found on PATH and no DSH fallback runtime" }

# 2) build the sidecar with the locally installed TypeScript (no global tools)
& $node "node_modules\typescript\bin\tsc" -p tsconfig.json
if ($LASTEXITCODE -ne 0) { throw "sidecar TypeScript build failed" }

# 3) resolve java/javac from JAVA_HOME or PATH
$javaHome = $env:JAVA_HOME
if (-not $javaHome) {
  $javaCmd = Get-Command java -ErrorAction SilentlyContinue
  if ($javaCmd -and $javaCmd.Source) { $javaHome = Split-Path -Parent (Split-Path -Parent $javaCmd.Source) }
}
if (-not $javaHome) { throw "JAVA_HOME not set and java not on PATH" }
$javac = Join-Path $javaHome "bin\javac.exe"
$java = Join-Path $javaHome "bin\java.exe"

# 4) compile the pure-JDK probe into build/ (never target/) and run it
New-Item -ItemType Directory -Force -Path "build" | Out-Null
& $javac -encoding UTF-8 -nowarn -d build java\PiSidecarProbe.java
if ($LASTEXITCODE -ne 0) { throw "javac failed" }
& $java "-Dfile.encoding=UTF-8" "-Dprobe.root=$root" "-Dprobe.node=$node" -cp build PiSidecarProbe
exit $LASTEXITCODE
