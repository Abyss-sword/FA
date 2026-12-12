#requires -Version 5.1
<#
.SYNOPSIS
  3.4-C 真实浏览器端到端验收（JUnit）：真实 Chrome/Edge + Keycloak 8180 + Cloud Server 8081。
.DESCRIPTION
  1) 校验本地 Keycloak/MailHog/Cloud Server 与 node/playwright-core/系统浏览器可用；
  2) 用 javac 私有编译 util/application.cloud/application.identity/storage.identity + test/e2e；
  3) 通过 JUnit 运行 RealBrowserIdentityE2ETest（默认）或 -Tests 指定的测试类；
  4) 证据写入 test/e2e/evidence/run-D-<timestamp>.log 与 evidence/browser/<run>/ 截图。
  不 mock IdP；不写真实 %APPDATA%；不记录密码/令牌/授权 URL。
.EXAMPLE
  $env:FA_E2E=1; powershell -NoProfile -ExecutionPolicy Bypass -File scripts/e2e/Run-C-E2E.ps1
.EXAMPLE
  $env:FA_E2E=1; powershell -NoProfile -ExecutionPolicy Bypass -File scripts/e2e/Run-C-E2E.ps1 -Tests e2e.RealBrowserIdentityE2ETest
#>
[CmdletBinding()]
param(
    [string[]]$Tests = @(
        'e2e.RealBrowserIdentityE2ETest',
        'e2e.RealSessionStateE2ETest',
        'e2e.RealAccountOwnershipE2ETest',
        'e2e.RealDeviceSessionE2ETest',
        'e2e.WebsiteDesktopIdentityE2ETest',
        'e2e.RealAccountLifecycleE2ETest'
    ),
    [switch]$SkipCloudHealth,
    [switch]$CompileOnly
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $repo
if ($env:FA_E2E -ne '1') { Write-Host 'FA_E2E != 1: skip real E2E (set $env:FA_E2E=1 to run)'; exit 0 }

function Assert-Up([string]$url, [string]$name) {
    try { $null = Invoke-WebRequest -Uri $url -TimeoutSec 5 -UseBasicParsing; Write-Host "OK  $name <- $url" }
    catch { throw "$name is not reachable: $url (start the local auth/cloud environment first)" }
}
Assert-Up 'http://127.0.0.1:8180/realms/fitnessanalyzer/.well-known/openid-configuration' 'Keycloak'
Assert-Up 'http://127.0.0.1:8025/api/v2/messages?limit=1' 'MailHog'
if (-not $SkipCloudHealth) { Assert-Up 'http://127.0.0.1:8081/health' 'Cloud Server' }

$node = Get-Command node -ErrorAction SilentlyContinue
if (-not $node) { throw 'node is required for the real browser driver' }
$playwright = Join-Path $repo '.runtime-tmp\e2e-browser\node_modules\playwright-core'
if (-not (Test-Path $playwright)) { throw "playwright-core missing: $playwright" }
$chrome = 'C:\Program Files\Google\Chrome\Application\chrome.exe'
$edge = 'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
if (-not (Test-Path $chrome) -and -not (Test-Path $edge)) { throw 'no system Chrome/Edge found' }
Write-Host ("OK  node=" + (& node --version) + " playwright-core present, browser=" + $(if (Test-Path $chrome) { 'chrome' } else { 'edge' }))

$build = Join-Path $env:TEMP 'fa-e2e-d-build'
Remove-Item -Recurse -Force $build -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $build,(Join-Path $build 'classes'),(Join-Path $build 'test-classes') | Out-Null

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
$base.Add((Join-Path $repo 'lib\sqlite-jdbc-3.51.1.0.jar'))
$cp = (@($junit) + @((Join-Path $build 'classes'), (Join-Path $build 'test-classes')) + $base) -join ';'

Write-Host '== compile util + application/cloud + identity =='
$mainSources = New-Object System.Collections.Generic.List[string]
$mainSources.Add((Join-Path $repo 'src\util\SimpleJson.java'))
$mainSources.Add((Join-Path $repo 'src\application\cloud\CloudTokens.java'))
$mainSources.Add((Join-Path $repo 'src\application\cloud\CloudTokenStore.java'))
foreach ($dir in @('oidc','api','session')) {
  Get-ChildItem (Join-Path $repo ("src\application\cloud\" + $dir)) -Filter *.java |
    ForEach-Object { $mainSources.Add($_.FullName) }
}
Get-ChildItem (Join-Path $repo 'src\application\identity') -Filter *.java |
  ForEach-Object { $mainSources.Add($_.FullName) }
Get-ChildItem (Join-Path $repo 'src\storage\identity') -Filter *.java |
  ForEach-Object { $mainSources.Add($_.FullName) }
& javac.exe -encoding UTF-8 -source 22 -target 22 -cp $cp -d (Join-Path $build 'classes') $mainSources
if ($LASTEXITCODE -ne 0) { throw 'main subset compilation failed' }

Write-Host '== compile E2E support + tests + runner =='
$testSources = New-Object System.Collections.Generic.List[string]
$testSources.Add((Join-Path $repo 'test\cloud\support\FreePorts.java'))
$testSources.Add((Join-Path $repo 'test\cloud\support\InMemoryTokenStore.java'))
$testSources.Add((Join-Path $repo 'test\cloud\support\ScriptedBrowser.java'))
Get-ChildItem (Join-Path $repo 'test\e2e') -Recurse -Filter *.java |
  ForEach-Object { $testSources.Add($_.FullName) }
$testSources.Add((Join-Path $repo 'scripts\e2e\E2ERunner.java'))
& javac.exe -encoding UTF-8 -source 22 -target 22 -cp $cp -d (Join-Path $build 'test-classes') $testSources
if ($LASTEXITCODE -ne 0) { throw 'E2E compilation failed' }

if ($CompileOnly) { Write-Host 'compile-only OK'; exit 0 }

$evidenceDir = Join-Path $repo 'test\e2e\evidence'
New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$evidence = Join-Path $evidenceDir ("run-D-" + $stamp + ".log")
$stdout = Join-Path $build 'e2e-stdout.log'
$stderr = Join-Path $build 'e2e-stderr.log'
$runnerArgs = ($Tests | ForEach-Object { '"' + $_ + '"' }) -join ' '
$cmdLine = 'java.exe -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -cp "' + $cp + '" E2ERunner ' + $runnerArgs + ' > "' + $stdout + '" 2> "' + $stderr + '"'
$started = Get-Date
& cmd.exe /d /c $cmdLine
$code = $LASTEXITCODE
if ($null -eq $code) { $code = 1 }
Copy-Item -LiteralPath $stdout -Destination $evidence -Force
Add-Content -LiteralPath $evidence -Value '--- STDERR TAIL ---'
if (Test-Path $stderr) {
    $errTail = Get-Content -LiteralPath $stderr -Tail 20 -Encoding UTF8
    if ($errTail) { Add-Content -LiteralPath $evidence -Value $errTail }
}
Write-Host '--- evidence ---'
Get-Content -LiteralPath $evidence -Encoding UTF8
$finished = Get-Date
Write-Host ("javaExit=" + $code + " evidence=" + $evidence)
Write-Host ("started: " + $started.ToString('yyyy-MM-dd HH:mm:ss zzz') + " finished: " + $finished.ToString('yyyy-MM-dd HH:mm:ss zzz'))
exit $code
