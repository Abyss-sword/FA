#requires -Version 5.1
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $repo
if ($env:FA_E2E -ne '1') { Write-Host 'FA_E2E != 1: skip real E2E smoke (set $env:FA_E2E=1 to run)'; exit 0 }

$build = Join-Path $env:TEMP 'fa-e2e-build'
New-Item -ItemType Directory -Force -Path $build,(Join-Path $build 'classes'),(Join-Path $build 'test-classes') | Out-Null

function Assert-Up([string]$url, [string]$name) {
    try { $null = Invoke-WebRequest -Uri $url -TimeoutSec 5 -UseBasicParsing; Write-Host "OK  $name <- $url" }
    catch { throw "$name is not reachable: $url (start the local auth/cloud environment first)" }
}
Assert-Up 'http://127.0.0.1:8180/realms/fitnessanalyzer/.well-known/openid-configuration' 'Keycloak'
Assert-Up 'http://127.0.0.1:8025/api/v2/messages?limit=1' 'MailHog'
Assert-Up 'http://127.0.0.1:8081/health' 'Cloud Server'

$m2 = Join-Path $env:USERPROFILE '.m2\repository'
$junit = @(
  "$m2\org\junit\jupiter\junit-jupiter-api\5.10.2\junit-jupiter-api-5.10.2.jar",
  "$m2\org\junit\jupiter\junit-jupiter-engine\5.10.2\junit-jupiter-engine-5.10.2.jar",
  "$m2\org\junit\jupiter\junit-jupiter-params\5.10.2\junit-jupiter-params-5.10.2.jar",
  "$m2\org\junit\platform\junit-platform-commons\1.10.2\junit-platform-commons-1.10.2.jar",
  "$m2\org\junit\platform\junit-platform-engine\1.10.2\junit-platform-engine-1.10.2.jar",
  "$m2\org\junit\platform\junit-platform-launcher\1.10.2\junit-platform-launcher-1.10.2.jar",
  "$m2\org\opentest4j\opentest4j\1.3.0\opentest4j-1.3.0.jar",
  "$m2\org\apiguardian\apiguardian-api\1.1.2\apiguardian-api-1.1.2.jar"
)
foreach ($jar in $junit) { if (-not (Test-Path $jar)) { throw "missing dependency: $jar" } }
$base = New-Object System.Collections.Generic.List[string]
$base.Add((Join-Path $repo 'target\classes'))
$fatJar = Get-ChildItem (Join-Path $repo 'target') -Filter 'FitnessAnalyzer-*.jar' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
if (Test-Path $fatJar) { $base.Add($fatJar) }
$base.Add((Join-Path $repo 'lib\sqlite-jdbc-3.51.1.0.jar'))
$cp = (@($junit) + @((Join-Path $build 'classes'), (Join-Path $build 'test-classes')) + $base) -join ';'

Write-Host '== compile util + application/cloud (OIDC + API + session) =='
$sources = New-Object System.Collections.Generic.List[string]
$sources.Add((Join-Path $repo 'src\util\SimpleJson.java'))
$sources.Add((Join-Path $repo 'src\application\cloud\CloudTokens.java'))
$sources.Add((Join-Path $repo 'src\application\cloud\CloudTokenStore.java'))
foreach ($dir in @('oidc','api','session')) {
  Get-ChildItem (Join-Path $repo ("src\application\cloud\" + $dir)) -Filter *.java |
    Where-Object { $_.Name -ne 'CloudAccountCoordinator.java' } |
    ForEach-Object { $sources.Add($_.FullName) }
}
& javac.exe -encoding UTF-8 -source 22 -target 22 -cp $cp -d (Join-Path $build 'classes') $sources
if ($LASTEXITCODE -ne 0) { throw 'cloud source compilation failed' }

Write-Host '== compile test support + smoke =='
$support = New-Object System.Collections.Generic.List[string]
$support.Add((Join-Path $repo 'test\cloud\support\ScriptedBrowser.java'))
$support.Add((Join-Path $repo 'test\cloud\support\InMemoryTokenStore.java'))
$support.Add((Join-Path $repo 'test\e2e\support\MailHogMailbox.java'))
$support.Add((Join-Path $repo 'test\e2e\E2ESmokeMain.java'))
& javac.exe -encoding UTF-8 -source 22 -target 22 -cp $cp -d (Join-Path $build 'test-classes') $support
if ($LASTEXITCODE -ne 0) { throw 'E2E support/smoke compilation failed' }

Write-Host '== run real E2E smoke =='
$evidenceDir = Join-Path $repo 'test\e2e\evidence'
New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$evidence = Join-Path $evidenceDir ("smoke-" + $stamp + ".log")
$stdout = Join-Path $build 'smoke-stdout.log'
$stderr = Join-Path $build 'smoke-stderr.log'
$cmdLine = 'java.exe -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -cp "' + $cp + '" e2e.E2ESmokeMain > "' + $stdout + '" 2> "' + $stderr + '"'
& cmd.exe /d /c $cmdLine
$code = $LASTEXITCODE
Copy-Item -LiteralPath $stdout -Destination $evidence -Force
if (Test-Path $stderr) {
    $errTail = Get-Content -LiteralPath $stderr -Tail 10 -Encoding UTF8
    if ($errTail) { Add-Content -LiteralPath $evidence -Value '--- STDERR TAIL ---'; Add-Content -LiteralPath $evidence -Value $errTail }
}
Get-Content -LiteralPath $evidence -Encoding UTF8
Write-Host ("evidence: " + $evidence)
exit $code