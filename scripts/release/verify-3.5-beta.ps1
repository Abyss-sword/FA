param(
  [Parameter(Mandatory=$true)][ValidateSet("appimage","portable","msi")][string]$Mode,
  [string]$Root = "",
  [string]$Artifact = "",
  [string]$ExpectedJarSha = "",
  [string]$Tag = "",
  [int]$TimeoutSec = 150,
  [switch]$SkipWorkflow,
  [switch]$KeepInstalled,
  [switch]$NoRestart
)
$ErrorActionPreference = "Stop"
if (-not $Root) { if ($PSScriptRoot) { $Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot) } else { $Root = (Get-Location).Path } }
$Root = (Resolve-Path -LiteralPath $Root).Path
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
if (-not $Tag) { $Tag = $Mode + "-" + $stamp }
$evRoot = Join-Path $Root (".runtime-tmp/verify/" + $Tag)
New-Item -ItemType Directory -Force $evRoot | Out-Null
$logPath = Join-Path $evRoot "verify.log"
$checks = [ordered]@{}
$limitations = @()
$result = [ordered]@{ schemaVersion = 3; kind = "release-acceptance"; mode = $Mode; timestamp = (Get-Date).ToString("o"); host = $env:COMPUTERNAME; user = $env:USERNAME; root = $Root; evidenceDir = $evRoot; pass = $false; checks = $checks; limitations = $limitations }
function Write-Ev([string]$text) { $line = "[" + (Get-Date -Format "HH:mm:ss") + "] " + $text; Write-Host $line; Add-Content -LiteralPath $logPath -Value $line -Encoding UTF8 }
function Fail([string]$msg) { Write-Ev ("FAIL: " + $msg); throw $msg }
function Get-Sha([string]$path) { if (-not $path -or -not (Test-Path -LiteralPath $path -PathType Leaf)) { return "" }; return (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLower() }
function Get-TreePids([int]$rootPid) {
  $procs = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Select-Object ProcessId,ParentProcessId)
  $set = New-Object "System.Collections.Generic.List[uint32]"
  $set.Add([uint32]$rootPid)
  $changed = $true
  while ($changed) { $changed = $false; foreach ($p in $procs) { if ($set.Contains([uint32]$p.ParentProcessId) -and -not $set.Contains([uint32]$p.ProcessId)) { $set.Add([uint32]$p.ProcessId); $changed = $true } } }
  return $set.ToArray()
}
function Stop-Tree([int]$rootPid) {
  $pids = @(Get-TreePids $rootPid)
  foreach ($procId in $pids) { Stop-Process -Id $procId -Force -ErrorAction SilentlyContinue }
  Start-Sleep -Milliseconds 800
  return @($pids | Where-Object { @(Get-Process -Id $_ -ErrorAction SilentlyContinue).Count -gt 0 })
}
function Get-AppLogs([string]$dir) { return @(Get-ChildItem -LiteralPath $dir -Recurse -Filter "app.log" -File -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending) }
function Find-InitLog([string]$dir) {
  foreach ($f in @(Get-AppLogs $dir)) {
    $text = Get-Content -LiteralPath $f.FullName -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
    if ($text -and $text.Contains([string][char]0x6570 + [char]0x636E + [char]0x5E93 + [char]0x521D + [char]0x59CB + [char]0x5316 + [char]0x5B8C + [char]0x6210)) { return $f.FullName }
  }
  return ""
}
function Wait-AppReady([int]$rootPid, [string]$dataDir, [int]$timeoutSec) {
  $deadline = (Get-Date).AddSeconds($timeoutSec); $seenWindow = ""; $alive = $false
  while ((Get-Date) -lt $deadline) {
    Start-Sleep -Milliseconds 1200
    $pids = @(Get-TreePids $rootPid)
    $alive = $false
    foreach ($procId in $pids) { $p = Get-Process -Id $procId -ErrorAction SilentlyContinue; if ($p) { $alive = $true; if (-not $seenWindow -and $p.MainWindowTitle) { $seenWindow = $p.MainWindowTitle } } }
    $identity = Join-Path $dataDir "identity.db"
    $init = Find-InitLog $dataDir
    if ((Test-Path -LiteralPath $identity) -and $init) { return [ordered]@{ ready = $true; alive = $alive; window = $seenWindow; initLog = $init } }
    if (-not $alive) { break }
  }
  return [ordered]@{ ready = $false; alive = $alive; window = $seenWindow; initLog = (Find-InitLog $dataDir) }
}
function Get-StartupFacts([string]$dataDir) {
  $wsRoot = Join-Path $dataDir "workspaces"
  $ws = @()
  if (Test-Path -LiteralPath $wsRoot) { $ws = @(Get-ChildItem -LiteralPath $wsRoot -Directory -ErrorAction SilentlyContinue) }
  $dbs = @(Get-ChildItem -LiteralPath $dataDir -Recurse -Filter "fitness_analyzer.db" -File -ErrorAction SilentlyContinue)
  $log = Find-InitLog $dataDir
  return [ordered]@{ identityDb = (Test-Path -LiteralPath (Join-Path $dataDir "identity.db")); workspaceCount = $ws.Count; businessDbCount = $dbs.Count; initializedLog = $log; appLock = (Test-Path -LiteralPath (Join-Path $dataDir "app.lock")) }
}
function Get-AppFacts([string]$appDir) {
  $exe = Join-Path $appDir "FitnessAnalyzer.exe"
  $runtimeBin = Join-Path $appDir "runtime/bin"
  $dlls = @("prism_sw.dll","glass.dll","javafx_font.dll","msvcp140.dll","vcruntime140.dll")
  $dllMap = [ordered]@{}
  foreach ($d in $dlls) { $dllMap[$d] = (Test-Path -LiteralPath (Join-Path $runtimeBin $d)) }
  $jar = @(Get-ChildItem -LiteralPath (Join-Path $appDir "app") -Filter "FitnessAnalyzer-*.jar" -ErrorAction SilentlyContinue | Where-Object { $_.Name -notmatch "sources|javadoc" } | Select-Object -First 1)
  return [ordered]@{ appDir = $appDir; exe = $exe; exePresent = (Test-Path -LiteralPath $exe); exeVersion = $(if (Test-Path -LiteralPath $exe) { (Get-Item -LiteralPath $exe).VersionInfo.FileVersion } else { "" }); runtimeBin = $runtimeBin; bundledJava = (Test-Path -LiteralPath (Join-Path $runtimeBin "java.exe")); dlls = $dllMap; jar = $(if ($jar.Count -eq 1) { $jar[0].FullName } else { "" }); jarSha = $(if ($jar.Count -eq 1) { Get-Sha $jar[0].FullName } else { "" }) }
}
function Resolve-HostJava {
  if ($env:JAVA_HOME) { $c = Join-Path $env:JAVA_HOME "bin/java.exe"; if (Test-Path -LiteralPath $c) { return $c } }
  foreach ($c in @("D:\Java\jdk-22\bin\java.exe")) { if (Test-Path -LiteralPath $c) { return $c } }
  return ""
}
function Resolve-JfxModulePath { $p = Join-Path $Root "lib/javafx-sdk-21/lib"; if (Test-Path -LiteralPath (Join-Path $p "javafx.controls.jar")) { return $p }; return "" }
function Invoke-Rc4Smoke([string]$jar, [string]$dataDir, [string]$phase) {
  $java = Resolve-HostJava
  if (-not $java) { Fail "host java not found for Rc4Smoke" }
  $outFile = Join-Path $evRoot ("rc4smoke-" + $phase + ".log")
  New-Item -ItemType Directory -Force (Join-Path $dataDir "tmp") | Out-Null
  $jfx = Resolve-JfxModulePath
  $javaArgs = @("-Dfile.encoding=UTF-8")
  if ($jfx) { $javaArgs += @("--module-path", $jfx, "--add-modules", "javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base") }
  $javaArgs += @("-cp", $jar, "app.Rc4Smoke", "--data-dir", $dataDir)
  if ($phase -eq "verify") { $javaArgs += "--verify" }
  Write-Ev ("rc4smoke " + $phase + " java=" + $java)
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  try { $out = & $java @javaArgs 2>&1 } finally { $ErrorActionPreference = $prevEap }
  $code = $LASTEXITCODE
  ($out | Out-String) | Set-Content -LiteralPath $outFile -Encoding UTF8
  return [ordered]@{ phase = $phase; exit = $code; output = ($out | Out-String); createOk = (($out | Out-String) -match "RC4_SMOKE create OK"); verifyOk = (($out | Out-String) -match "RC4_SMOKE verify OK"); reportBytes = $(if (Test-Path -LiteralPath (Join-Path $dataDir "rc4-smoke-report.txt")) { (Get-Item -LiteralPath (Join-Path $dataDir "rc4-smoke-report.txt")).Length } else { 0 }) }
}
function Start-App([string]$appDir, [bool]$allowJarFallback) {
  $exe = Join-Path $appDir "FitnessAnalyzer.exe"
  $out = Join-Path $evRoot "app-stdout.log"; $err = Join-Path $evRoot "app-stderr.log"
  try {
    $p = Start-Process -FilePath $exe -WorkingDirectory $appDir -PassThru -RedirectStandardOutput $out -RedirectStandardError $err -ErrorAction Stop
    Write-Ev ("started exe pid=" + $p.Id)
    return [ordered]@{ method = "exe"; pid = [int]$p.Id; proc = $p; error = "" }
  } catch {
    if (-not $allowJarFallback) { Fail ("exe launch failed: " + $_.Exception.Message) }
    $limitations += ("app-image exe launch blocked: " + $_.Exception.Message + "; fell back to jar+host JDK")
    Write-Ev ("exe launch failed: " + $_.Exception.Message + " -> jar fallback")
  }
  $jar = @(Get-ChildItem -LiteralPath (Join-Path $appDir "app") -Filter "FitnessAnalyzer-*.jar" | Where-Object { $_.Name -notmatch "sources|javadoc" } | Select-Object -First 1)[0].FullName
  $java = Resolve-HostJava; if (-not $java) { Fail "jar fallback needs host java" }
  $jfx = Resolve-JfxModulePath
  $a = @("-Dfile.encoding=UTF-8", "-Dfitnessanalyzer.dataDir=" + $guiData)
  if ($jfx) { $a += @("--module-path", $jfx, "--add-modules", "javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base") }
  $a += @("-cp", $jar, "app.MainApp")
  $p = Start-Process -FilePath $java -ArgumentList $a -WorkingDirectory $appDir -PassThru -RedirectStandardOutput $out -RedirectStandardError $err
  Write-Ev ("started jar fallback pid=" + $p.Id)
  return [ordered]@{ method = "jar"; pid = [int]$p.Id; proc = $p; error = "" }
}
function Invoke-Msi([string]$msi, [string]$argsText, [string]$logFile) {
  $full = $argsText + " /l*v `"" + $logFile + "`""
  Write-Ev ("msiexec " + $full)
  $p = Start-Process -FilePath "msiexec.exe" -ArgumentList $full -Wait -PassThru
  return $p.ExitCode
}
function Invoke-WelcomeAction([uint32[]]$pids) {
  $result = [ordered]@{ attempted = $false; invoked = $false; names = @(); error = "" }
  try {
    Add-Type -AssemblyName UIAutomationClient | Out-Null
    Add-Type -AssemblyName UIAutomationTypes | Out-Null
    $root = [System.Windows.Automation.AutomationElement]::RootElement
    $cond = [System.Windows.Automation.Condition]::TrueCondition
    $windows = $root.FindAll([System.Windows.Automation.TreeScope]::Children, $cond)
    foreach ($w in $windows) {
      if ($pids -notcontains [uint32]$w.Current.ProcessId) { continue }
      $result.names += $w.Current.Name
      if (-not $result.hwnd -and $w.Current.NativeWindowHandle) { $result.hwnd = [int64]$w.Current.NativeWindowHandle }
      $result.attempted = $true
      foreach ($name in @(([char]0x5F00 + [char]0x59CB + [char]0x4F7F + [char]0x7528), ([char]0x5F00 + [char]0x59CB), "Continue", "Get Started")) {
        $nc = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::NameProperty, $name)
        $el = $w.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $nc)
        if ($el) {
          try { $pat = $el.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern); $pat.Invoke(); $result.invoked = $true; return $result } catch { $result.error = $_.Exception.Message }
        }
      }
    }
    if (-not $result.invoked -and $result.hwnd -gt 0) {
      if (-not ("FAWin32" -as [type])) {
        Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public class FAWin32 {
  [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr hWnd, uint Msg, IntPtr wParam, IntPtr lParam);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
  public static bool PostEnter(long hwnd) {
    IntPtr h = new IntPtr(hwnd);
    SetForegroundWindow(h);
    bool down = PostMessage(h, 0x0100, new IntPtr(0x0D), new IntPtr(0x001C0001));
    bool up = PostMessage(h, 0x0101, new IntPtr(0x0D), new IntPtr(0xC01C0001));
    return down && up;
  }
}
'@
      }
      try { $result.posted = [FAWin32]::PostEnter([int64]$result.hwnd); if ($result.posted) { $result.invoked = $true } } catch { $result.error = $_.Exception.Message }
    }
  } catch { $result.error = $_.Exception.Message }
  return $result
}
function Get-RealAppDataSnapshot([string]$dir) { if (-not (Test-Path -LiteralPath $dir)) { return @() }; return @(Get-ChildItem -LiteralPath $dir -Recurse -File -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName + "|" + $_.Length + "|" + $_.LastWriteTimeUtc.ToString("o") }) }

$appDir = ""; $msiPath = ""; $installDir = Join-Path $env:LOCALAPPDATA "FitnessAnalyzer"; $uninstallCode = ""; $s1 = $null; $s2 = $null
$realAppData = Join-Path $env:APPDATA "FitnessAnalyzer"
$before = Get-RealAppDataSnapshot $realAppData
$oldData = $env:FITNESSANALYZER_DATA_DIR; $oldTemp = $env:TEMP; $oldTmp = $env:TMP
try {
  if (-not $Artifact) {
    if ($Mode -eq "appimage") { $Artifact = Join-Path $Root "dist/FitnessAnalyzer" }
    elseif ($Mode -eq "portable") { $Artifact = Join-Path $Root "dist/release-3.5-beta/FitnessAnalyzer-3.5.0-portable-win-x64.zip" }
    else { $Artifact = Join-Path $Root "dist/release-3.5-beta/FitnessAnalyzer-3.5.0-user.msi" }
  }
  if (-not (Test-Path -LiteralPath $Artifact)) { Fail ("artifact missing: " + $Artifact) }
  $Artifact = (Resolve-Path -LiteralPath $Artifact).Path
  $releaseDir = Join-Path $Root "dist/release-3.5-beta"
  if (-not $ExpectedJarSha) { $bi = Join-Path $releaseDir "BUILD_INFO.txt"; if (Test-Path -LiteralPath $bi) { $line = @(Get-Content -LiteralPath $bi | Where-Object { $_ -like "jarSha256=*" })[0]; if ($line) { $ExpectedJarSha = ($line -replace "^jarSha256=","").Trim() } } }
  $guiData = Join-Path $evRoot "data-gui"; $workData = Join-Path $evRoot "data-workflow"; $tmpDir = Join-Path $evRoot "temp"
  New-Item -ItemType Directory -Force $guiData,$workData,$tmpDir | Out-Null
  $env:FITNESSANALYZER_DATA_DIR = $guiData; $env:TEMP = $tmpDir; $env:TMP = $tmpDir
  $checks.artifact = $Artifact; $checks.artifactSha = Get-Sha $Artifact; $checks.expectedJarSha = $ExpectedJarSha; $checks.guiDataDir = $guiData; $checks.workflowDataDir = $workData; $checks.realAppDataDir = $realAppData
  if ($Mode -eq "portable") {
    $dest = Join-Path $evRoot "portable-extract"; New-Item -ItemType Directory -Force $dest | Out-Null
    Expand-Archive -LiteralPath $Artifact -DestinationPath $dest -Force
    $exe = Get-ChildItem -LiteralPath $dest -Recurse -Filter "FitnessAnalyzer.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $exe) { Fail "portable zip has no FitnessAnalyzer.exe" }
    $appDir = $exe.DirectoryName
  } elseif ($Mode -eq "msi") {
    if (Test-Path -LiteralPath $installDir) { Fail ("per-user install already exists; uninstall first: " + $installDir) }
    $msiPath = $Artifact
    $installLog = Join-Path $evRoot "msi-install.log"
    $exit = Invoke-Msi $msiPath ("/i `"" + $msiPath + "`" /qn /norestart") $installLog
    $checks.msiInstallExit = $exit; $checks.msiInstallLog = $installLog
    if ($exit -ne 0 -and $exit -ne 3010) { Fail ("msiexec install exit=" + $exit) }
    if (-not (Test-Path -LiteralPath $installDir)) { Fail ("install dir not created: " + $installDir) }
    $appDir = $installDir
    $checks.installDir = $installDir; $checks.installDirPresent = $true; $checks.startMenuShortcut = Test-Path -LiteralPath (Join-Path $env:APPDATA "Microsoft/Windows/Start Menu/Programs/FitnessAnalyzer/FitnessAnalyzer.lnk")
    $entry = @(Get-ChildItem "HKCU:/Software/Microsoft/Windows/CurrentVersion/Uninstall" -ErrorAction SilentlyContinue | ForEach-Object { $p = Get-ItemProperty $_.PSPath -ErrorAction SilentlyContinue; if ($p -and $p.DisplayName -like "*FitnessAnalyzer*") { [pscustomobject]@{ Code = $_.PSChildName; Name = $p.DisplayName; Version = $p.DisplayVersion } } })
    if ($entry.Count -ge 1) { $uninstallCode = $entry[0].Code; $checks.msiProductCode = $uninstallCode; $checks.msiDisplayVersion = $entry[0].Version }
    $extractDir = Join-Path $evRoot "msi-admin-extract"; New-Item -ItemType Directory -Force $extractDir | Out-Null
    $adminExit = Invoke-Msi $msiPath ("/a `"" + $msiPath + "`" /qn TARGETDIR=`"" + $extractDir + "`"") (Join-Path $evRoot "msi-admin.log")
    $xjar = @(Get-ChildItem -LiteralPath $extractDir -Recurse -Filter "FitnessAnalyzer-*.jar" -ErrorAction SilentlyContinue | Select-Object -First 1)
    $checks.msiAdminExtractExit = $adminExit; $checks.msiInnerJarSha = $(if ($xjar.Count -eq 1) { Get-Sha $xjar[0].FullName } else { "" })
  } else { $appDir = $Artifact }
  Write-Ev ("mode=" + $Mode + " appDir=" + $appDir)
  $facts = Get-AppFacts $appDir; $checks.appFacts = $facts
  if (-not $facts.exePresent) { Fail "FitnessAnalyzer.exe missing" }
  foreach ($k in $facts.dlls.Keys) { if (-not $facts.dlls[$k]) { Fail ("runtime/bin missing DLL: " + $k) } }
  if ($ExpectedJarSha -and $facts.jarSha -ne $ExpectedJarSha) { Fail ("app jar sha mismatch: " + $facts.jarSha + " != " + $ExpectedJarSha) }
  $checks.jarMatchesBuildInfo = ((-not $ExpectedJarSha) -or ($facts.jarSha -eq $ExpectedJarSha))
  $s1 = Start-App $appDir $true
  $r1 = Wait-AppReady $s1.pid $guiData 30
  if (-not $r1.ready -and $r1.alive) {
    $welcome = Invoke-WelcomeAction @(Get-TreePids $s1.pid)
    $checks.welcomeAutomation = $welcome
    Write-Ev ("welcome automation attempted=" + $welcome.attempted + " invoked=" + $welcome.invoked + " windows=" + (@($welcome.names) -join "|"))
    $r1 = Wait-AppReady $s1.pid $guiData $TimeoutSec
  }
  $checks.launch1 = [ordered]@{ method = $s1.method; pid = $s1.pid; ready = $r1.ready; alive = $r1.alive; window = $r1.window; initLog = $r1.initLog }
  if (-not $r1.ready) { Fail ("app not ready within timeout (alive=" + $r1.alive + ", initLog=" + $r1.initLog + ")") }
  $checks.startup1 = Get-StartupFacts $guiData
  if (-not $checks.startup1.identityDb) { Fail "identity.db not created" }
  if ($checks.startup1.workspaceCount -lt 1) { $limitations += "no workspaces/<id> directory observed at startup (welcome flow may require user interaction)" }
  $logBefore = $(if ($r1.initLog) { (Get-Item -LiteralPath $r1.initLog).Length } else { 0 })
  $stop1 = Stop-Tree $s1.pid; $checks.stop1 = @{ remaining = @($stop1) }
  if (-not $SkipWorkflow) {
    $w1 = Invoke-Rc4Smoke $facts.jar $workData "create"; $checks.workflowCreate = $w1
    if ($w1.exit -ne 0 -or -not $w1.createOk) { Fail ("Rc4Smoke create failed exit=" + $w1.exit) }
    $w2 = Invoke-Rc4Smoke $facts.jar $workData "verify"; $checks.workflowVerify = $w2
    if ($w2.exit -ne 0 -or -not $w2.verifyOk) { Fail ("Rc4Smoke verify failed exit=" + $w2.exit) }
    if ($w2.reportBytes -le 100) { Fail "report file missing/too small after restart" }
  }
  if (-not $NoRestart) {
    $s2 = Start-App $appDir $false
    $r2 = Wait-AppReady $s2.pid $guiData $TimeoutSec
    $checks.launch2 = [ordered]@{ method = $s2.method; pid = $s2.pid; ready = $r2.ready; alive = $r2.alive; window = $r2.window; initLog = $r2.initLog }
    if (-not $r2.ready) { Fail "app restart not ready within timeout" }
    $logAfter = $(if ($r2.initLog) { (Get-Item -LiteralPath $r2.initLog).Length } else { 0 })
    $checks.logGrewAfterRestart = ($logAfter -gt $logBefore); $checks.startup2 = Get-StartupFacts $guiData
    if (-not $checks.logGrewAfterRestart) { Fail "app.log did not grow after restart" }
    $stop2 = Stop-Tree $s2.pid; $checks.stop2 = @{ remaining = @($stop2) }
  }
  if ($Mode -eq "msi" -and -not $KeepInstalled) {
    $uninstallLog = Join-Path $evRoot "msi-uninstall.log"
    if ($uninstallCode) { $exit = Invoke-Msi $msiPath ("/x `"" + $uninstallCode + "`" /qn /norestart") $uninstallLog } else { $exit = Invoke-Msi $msiPath ("/x `"" + $msiPath + "`" /qn /norestart") $uninstallLog }
    $checks.msiUninstallExit = $exit; $checks.msiUninstallLog = $uninstallLog
    if ($exit -ne 0 -and $exit -ne 3010) { Fail ("msiexec uninstall exit=" + $exit) }
    Start-Sleep -Seconds 2
    $checks.installDirAfterUninstall = Test-Path -LiteralPath $installDir
    $checks.shortcutAfterUninstall = Test-Path -LiteralPath (Join-Path $env:APPDATA "Microsoft/Windows/Start Menu/Programs/FitnessAnalyzer/FitnessAnalyzer.lnk")
    if ($checks.installDirAfterUninstall -and $checks.shortcutAfterUninstall) { Fail "uninstall left install dir and shortcut" }
  }
  $result.pass = $true
  Write-Ev ("ACCEPTANCE PASS mode=" + $Mode)
} catch {
  $result.pass = $false; $result.error = $_.Exception.Message; Write-Ev ("ACCEPTANCE FAIL: " + $_.Exception.Message)
} finally {
  try { if ($s1) { Stop-Tree $s1.pid | Out-Null } } catch { }
  try { if ($s2) { Stop-Tree $s2.pid | Out-Null } } catch { }
  $env:FITNESSANALYZER_DATA_DIR = $oldData; $env:TEMP = $oldTemp; $env:TMP = $oldTmp
  $after = Get-RealAppDataSnapshot $realAppData
  $diff = @(Compare-Object -ReferenceObject $before -DifferenceObject $after)
  $checks.realAppDataUntouched = ($diff.Count -eq 0); $checks.realAppDataDiff = @($diff | Select-Object -First 20)
  if (-not $checks.realAppDataUntouched) { $limitations += "real APPDATA changed during acceptance; inspect realAppDataDiff" }
  $result.checks = $checks; $result.limitations = $limitations; $result.finishedAt = (Get-Date).ToString("o")
  $jsonPath = Join-Path $evRoot "acceptance.json"
  $result | ConvertTo-Json -Depth 14 | Set-Content -LiteralPath $jsonPath -Encoding UTF8
  Write-Host ("EVIDENCE=" + $evRoot); Write-Host ("PASS=" + $result.pass)
}
if (-not $result.pass) { exit 1 }
exit 0
