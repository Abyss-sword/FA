#requires -Version 5.1
<#
  verify-install-rc1.ps1 - independent Windows install/upgrade/uninstall acceptance for a 3.4
  from-MSI -> to-MSI pair (used for RC1 -> RC2 in D4). -DevMsi is the "from" MSI and -Rc1Msi is
  the "to" MSI (historical parameter names); release jar names and expected versions are derived
  from each MSI file name and ProductVersion.

  Mode A (outer, admin): creates a temporary local Windows user, runs the MSI install/upgrade/
  uninstall as that user through worker-mode invocations of this same script, drives the app's
  first-run workspace dialog, and writes a JSON report under .runtime-tmp/rc1/accept-*/.
  Mode B (worker, temp user): -WorkerOp install|launch-first-run|snapshot|launch-existing|uninstall|probe
  executes one step and writes JSON to -Out.

  The temp user and profile are removed afterwards unless -KeepUser is passed.
  Real %APPDATA%\FitnessAnalyzer is never used: every app launch gets an isolated
  FITNESSANALYZER_DATA_DIR under .runtime-tmp/rc1/.
#>
[CmdletBinding()]
param(
  [string]$Root = '',
  [string]$DevMsi = '',
  [string]$Rc1Msi = '',
  [string]$UserName = '',
  [switch]$KeepUser,
  [switch]$SkipUserCreation,
  [switch]$SkipUi,
  [string]$SkipUiReason = '',
  [string]$WorkerOp = '',
  [string]$Msi = '',
  [string]$Log = '',
  [string]$DataDir = '',
  [string]$ProductCode = '',
  [string]$Out = ''
)
$ErrorActionPreference = 'Stop'
if (-not $Root) { $Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot) }
$Root = (Resolve-Path $Root).Path
if (-not $DataDir) { $DataDir = '' }

Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.Collections.Generic;
using System.Runtime.InteropServices;
public class Rc1Win32 {
  public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumWindowsProc cb, IntPtr lParam);
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int count);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
  [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);
  public static List<IntPtr> Handles(uint[] pids) {
    var r = new List<IntPtr>();
    EnumWindows((h, l) => { uint p; GetWindowThreadProcessId(h, out p); foreach (uint q in pids) { if (p == q && IsWindowVisible(h)) { r.Add(h); break; } } return true; }, IntPtr.Zero);
    return r;
  }
  public static string Title(IntPtr h) { var sb = new StringBuilder(512); GetWindowText(h, sb, 512); return sb.ToString(); }
  public static void SendEnter(IntPtr h) { PostMessage(h, 0x0100, (IntPtr)0x0D, (IntPtr)1); System.Threading.Thread.Sleep(100); PostMessage(h, 0x0101, (IntPtr)0x0D, (IntPtr)1); System.Threading.Thread.Sleep(100); PostMessage(h, 0x0102, (IntPtr)0x0D, (IntPtr)1); }
}
'@

function Get-AppPids { return @(Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Id) }
function Get-AppWindows {
  $pids = [uint32[]](Get-AppPids)
  if ($pids.Count -eq 0) { return @() }
  $items = @()
  foreach ($h in [Rc1Win32]::Handles($pids)) { $items += [pscustomobject]@{ Handle = $h; Title = [Rc1Win32]::Title($h) } }
  return $items
}
function Wait-AppWindow([int]$timeoutSec, [string]$titleLike = '*') {
  $deadline = (Get-Date).AddSeconds($timeoutSec)
  while ((Get-Date) -lt $deadline) {
    $wins = @(Get-AppWindows)
    $hit = $wins | Where-Object { $_.Title -and $_.Title -like $titleLike } | Select-Object -First 1
    if ($hit) { return $wins }
    Start-Sleep -Milliseconds 500
  }
  return @(Get-AppWindows)
}
function Get-I18nMap {
  $map = @{}
  foreach ($file in @((Join-Path $Root 'src\messages_zh_CN.properties'), (Join-Path $Root 'src\messages_en_US.properties'))) {
    if (-not (Test-Path $file)) { continue }
    foreach ($line in (Get-Content -LiteralPath $file -Encoding UTF8)) {
      if ($line -match '^([A-Za-z0-9_.-]+)=(.*)$') { $k = $matches[1]; $v = $matches[2]; if (-not $map.ContainsKey($k)) { $map[$k] = $v } }
    }
  }
  return $map
}
$script:I18n = Get-I18nMap
function T([string]$key, [string]$fallback) { if ($script:I18n.ContainsKey($key)) { return $script:I18n[$key] } return $fallback }

function Get-MsiProperties([string]$msiPath) {
  $result = @{}
  $installer = New-Object -ComObject WindowsInstaller.Installer
  $database = $installer.GetType().InvokeMember('OpenDatabase', 'InvokeMethod', $null, $installer, @($msiPath, 0))
  $view = $database.GetType().InvokeMember('OpenView', 'InvokeMethod', $null, $database, @('SELECT Property,Value FROM Property'))
  [void]$view.GetType().InvokeMember('Execute', 'InvokeMethod', $null, $view, $null)
  while ($true) {
    $record = $view.GetType().InvokeMember('Fetch', 'InvokeMethod', $null, $view, $null)
    if ($record -eq $null) { break }
    $name = $record.GetType().InvokeMember('StringData', 'GetProperty', $null, $record, @(1))
    $value = $record.GetType().InvokeMember('StringData', 'GetProperty', $null, $record, @(2))
    $result[$name] = $value
  }
  return $result
}

function Get-ReleaseArtifact([string]$msiPath) {
  $dir = Split-Path -Parent $msiPath
  $msiName = Split-Path -Leaf $msiPath
  $expectedJarName = $msiName -replace '-user\.msi$', '.jar'
  $candidates = @(Get-ChildItem -LiteralPath $dir -File -Filter 'FitnessAnalyzer-*.jar' -ErrorAction SilentlyContinue)
  $jar = $candidates | Where-Object { $_.Name -eq $expectedJarName } | Select-Object -First 1
  if (-not $jar -and $candidates.Count -eq 1) { $jar = $candidates[0] }
  if (-not $jar) { throw ('cannot derive the release jar for ' + $msiPath + ' (expected ' + $expectedJarName + ')') }
  $sums = @{}
  $sumsPath = Join-Path $dir 'SHA256SUMS.txt'
  if (Test-Path $sumsPath) {
    foreach ($line in (Get-Content -LiteralPath $sumsPath -Encoding UTF8)) {
      if ($line -match '^([0-9a-fA-F]{64})\s+\*?(.+)$') { $sums[$matches[2].Trim()] = $matches[1].ToLowerInvariant() }
    }
  }
  $msiSha = (Get-FileHash -LiteralPath $msiPath -Algorithm SHA256).Hash.ToLowerInvariant()
  $jarSha = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
  $msiHashMatchesSums = $null
  if ($sums.ContainsKey($msiName)) { $msiHashMatchesSums = ($sums[$msiName] -eq $msiSha) }
  $jarHashMatchesSums = $null
  if ($sums.ContainsKey($jar.Name)) { $jarHashMatchesSums = ($sums[$jar.Name] -eq $jarSha) }
  return [pscustomobject]@{ dir = $dir; msiName = $msiName; msiSha256 = $msiSha; jarName = $jar.Name; jarPath = $jar.FullName; jarSha256 = $jarSha; expectedJarName = $expectedJarName; jarNameMatchesMsi = ($jar.Name -eq $expectedJarName); sumsPath = $sumsPath; msiHashMatchesSums = $msiHashMatchesSums; jarHashMatchesSums = $jarHashMatchesSums }
}
function ConvertTo-NormalizedVersion([string]$value) {
  try {
    $v = [version]$value
    if ($v.Build -ge 0) { return ($v.Major.ToString() + '.' + $v.Minor.ToString() + '.' + $v.Build.ToString()) }
    return ($v.Major.ToString() + '.' + $v.Minor.ToString())
  } catch { return $null }
}
function Get-InstalledAppInfo([string]$profile) {
  $dir = Join-Path $profile 'AppData\Local\FitnessAnalyzer'
  $exe = Join-Path $dir 'FitnessAnalyzer.exe'
  $exePresent = Test-Path $exe
  $exeVersion = $null
  if ($exePresent) { $exeVersion = (Get-Item $exe).VersionInfo.FileVersion }
  $jar = $null
  $appDir = Join-Path $dir 'app'
  if (Test-Path $appDir) { $jar = Get-ChildItem -LiteralPath $appDir -File -Filter 'FitnessAnalyzer-*.jar' -ErrorAction SilentlyContinue | Select-Object -First 1 }
  $jarName = $null
  $jarSha256 = $null
  if ($jar) { $jarName = $jar.Name; $jarSha256 = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant() }
  return [pscustomobject]@{ dir = $dir; exePresent = $exePresent; exeVersion = $exeVersion; jarName = $jarName; jarSha256 = $jarSha256 }
}
function Get-DirectoryFingerprint([string]$path) {
  if (-not (Test-Path $path)) { return @() }
  $items = @()
  foreach ($f in (Get-ChildItem -LiteralPath $path -Recurse -File -ErrorAction SilentlyContinue | Sort-Object FullName)) {
    $rel = $f.FullName.Substring($path.Length).TrimStart('\')
    $items += ($rel + '|' + $f.Length + '|' + (Get-FileHash -LiteralPath $f.FullName -Algorithm SHA256).Hash.ToLowerInvariant())
  }
  return $items
}

function Get-UiaWindows {
  Add-Type -AssemblyName UIAutomationClient
  Add-Type -AssemblyName UIAutomationTypes
  $pids = [uint32[]](Get-AppPids)
  $root = [System.Windows.Automation.AutomationElement]::RootElement
  $all = $root.FindAll([System.Windows.Automation.TreeScope]::Children, [System.Windows.Automation.Condition]::TrueCondition)
  return @($all | Where-Object { $pids -contains $_.Current.ProcessId })
}
function Get-UiaWindow([string]$title) {
  $wins = @(Get-UiaWindows)
  return ($wins | Where-Object { $_.Current.Name -eq $title } | Select-Object -First 1)
}
function Invoke-UiaButton([System.Windows.Automation.AutomationElement]$window, [string]$name) {
  if ($window -eq $null) { return $false }
  $cond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::NameProperty, $name)
  $el = $window.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $cond)
  if ($el -eq $null) { return $false }
  try { $el.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke(); return $true } catch { return $false }
}
function Select-FirstWorkspace([System.Windows.Automation.AutomationElement]$window) {
  if ($window -eq $null) { return $false }
  $cond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::ControlTypeProperty, [System.Windows.Automation.ControlType]::ListItem)
  $items = $window.FindAll([System.Windows.Automation.TreeScope]::Descendants, $cond)
  if ($items.Count -eq 0) { return $false }
  try { $items[0].GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select(); return $true } catch { return $false }
}
function Get-WorkspaceListCount([System.Windows.Automation.AutomationElement]$window) {
  if ($window -eq $null) { return 0 }
  $cond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::ControlTypeProperty, [System.Windows.Automation.ControlType]::ListItem)
  return $window.FindAll([System.Windows.Automation.TreeScope]::Descendants, $cond).Count
}
function Get-TabNames([System.Windows.Automation.AutomationElement]$window) {
  if ($window -eq $null) { return @() }
  $cond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::ControlTypeProperty, [System.Windows.Automation.ControlType]::TabItem)
  $names = @()
  foreach ($t in $window.FindAll([System.Windows.Automation.TreeScope]::Descendants, $cond)) { if ($t.Current.Name) { $names += $t.Current.Name } }
  return $names
}

function Start-FitnessApp([string]$exe, [string]$dataDir) {
  if (Test-Path $dataDir) { } else { New-Item -ItemType Directory -Force $dataDir | Out-Null }
  $env:FITNESSANALYZER_DATA_DIR = $dataDir
  Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Stop-Process -Force
  Start-Sleep -Seconds 1
  $proc = Start-Process -FilePath $exe -PassThru
  $wins = Wait-AppWindow 90 '*'
  return [pscustomobject]@{ LauncherPid = $proc.Id; Windows = $wins }
}
function Complete-FirstRun([string]$dataDir, [bool]$createWorkspace) {
  $result = [ordered]@{ workspaceWindowSeen = $false; createdWorkspace = $false; enterClicked = $false; welcomeSeen = $false; welcomeDismissed = $false; mainWindowSeen = $false; windowTitles = @(); tabs = @(); logTail = @(); dataFiles = @(); dbPresent = $false; identityDbPresent = $false; markerPresent = $false }
  $launchTitle = T 'workspace.launch.title' '本地模式与工作区'
  $newLabel = T 'workspace.launch.new' '新建本地工作区'
  $newTitle = T 'workspace.new.title' '新建工作区'
  $enterLabel = T 'workspace.launch.enter' '进入所选工作区'
  $deadline = (Get-Date).AddSeconds(90)
  $launchWin = $null
  while ((Get-Date) -lt $deadline) {
    $launchWin = Get-UiaWindow $launchTitle
    if ($launchWin -ne $null) { break }
    Start-Sleep -Milliseconds 700
  }
  $result.windowTitles = @(Get-AppWindows | Select-Object -ExpandProperty Title)
  if ($launchWin -eq $null) { return $result }
  $result.workspaceWindowSeen = $true
  if ((Get-WorkspaceListCount $launchWin) -eq 0) {
    if ($createWorkspace) {
      [void](Invoke-UiaButton $launchWin $newLabel)
      Start-Sleep -Seconds 3
      $modal = Get-AppWindows | Where-Object { $_.Title -eq $newTitle } | Select-Object -First 1
      if ($modal) { [Rc1Win32]::SendEnter($modal.Handle); $result.createdWorkspace = $true; Start-Sleep -Seconds 4 }
      $launchWin = Get-UiaWindow $launchTitle
    }
  }
  if ($launchWin -ne $null) { [void](Select-FirstWorkspace $launchWin); Start-Sleep -Milliseconds 600 }
  if ($launchWin -ne $null) { $result.enterClicked = Invoke-UiaButton $launchWin $enterLabel }
  Start-Sleep -Seconds 10
  $wins = @(Get-AppWindows)
  $result.windowTitles = @($wins | Select-Object -ExpandProperty Title)
  $welcome = Get-UiaWindow (T 'welcome.title' '欢迎使用 FitnessAnalyzer')
  if ($welcome -eq $null) { $welcome = Get-UiaWindows | Where-Object { $_.Current.Name -like '*欢迎*' -or $_.Current.Name -like '*Welcome*' } | Select-Object -First 1 }
  if ($welcome -ne $null) {
    $result.welcomeSeen = $true
    foreach ($label in @((T 'welcome.start' '开始使用'), '开始使用', '开始', 'Continue', 'Get Started', '开始设置')) { if (Invoke-UiaButton $welcome $label) { $result.welcomeDismissed = $true; break } }
    Start-Sleep -Seconds 8
  }
  $wins = @(Get-UiaWindows)
  $main = $wins | Where-Object { $_.Current.Name -notlike '*欢迎*' -and $_.Current.Name -notlike '*Welcome*' -and $_.Current.Name -ne $launchTitle } | Select-Object -First 1
  if ($main -ne $null) { $result.mainWindowSeen = $true; $result.windowTitles = @($wins | Select-Object -ExpandProperty Current | Select-Object -ExpandProperty Name); $result.tabs = @(Get-TabNames $main) }
  $log = Join-Path $dataDir 'logs\app.log'
  if (Test-Path $log) { $result.logTail = @(Get-Content -LiteralPath $log -Encoding UTF8 -Tail 30) }
  $result.dbPresent = Test-Path (Join-Path $dataDir 'fitness_analyzer.db')
  $result.identityDbPresent = Test-Path (Join-Path $dataDir 'identity.db')
  $result.markerPresent = Test-Path (Join-Path $dataDir 'rc1-acceptance-marker.txt')
  $result.dataFiles = @(Get-ChildItem -LiteralPath $dataDir -File -ErrorAction SilentlyContinue | Select-Object Name, Length | ForEach-Object { $_.Name + '|' + $_.Length })
  Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Stop-Process -Force
  return $result
}

function Get-DataSnapshot([string]$dataDir) {
  $items = @()
  foreach ($pattern in @('identity.db', 'fitness_analyzer.db', 'app_prefs.properties', 'rc1-acceptance-marker.txt')) {
    $p = Join-Path $dataDir $pattern
    if (Test-Path $p) { $items += [ordered]@{ name = $pattern; bytes = (Get-Item $p).Length; sha256 = (Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant() } }
  }
  $wsRoot = Join-Path $dataDir 'workspaces'
  if (Test-Path $wsRoot) { foreach ($f in (Get-ChildItem $wsRoot -Recurse -File -Filter '*.db' -ErrorAction SilentlyContinue)) { $items += [ordered]@{ name = 'workspaces\' + $f.FullName.Substring($wsRoot.Length + 1); bytes = $f.Length; sha256 = (Get-FileHash -LiteralPath $f.FullName -Algorithm SHA256).Hash.ToLowerInvariant() } } }
  return $items
}

function Invoke-Worker([string]$op, [hashtable]$extra = @{}) {
  $out = Join-Path $script:WorkDir ('worker-' + $op + '-' + [Guid]::NewGuid().ToString('N').Substring(0,8) + '.json')
  $args = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $PSCommandPath, '-Root', $Root, '-WorkerOp', $op, '-Out', $out)
  foreach ($k in $extra.Keys) { $args += ('-' + $k); $args += [string]$extra[$k] }
  $p = Start-Process -FilePath 'C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe' -Credential $script:Credential -ArgumentList $args -Wait -PassThru
  $data = $null
  if (Test-Path $out) { try { $data = Get-Content -LiteralPath $out -Raw -Encoding UTF8 | ConvertFrom-Json } catch { } }
  return [pscustomobject]@{ exitCode = $p.ExitCode; data = $data; outFile = $out }
}

function Invoke-WorkerMain {
  $res = [ordered]@{ op = $WorkerOp; user = (whoami); profile = $env:USERPROFILE; timestamp = (Get-Date).ToString('o'); ok = $false }
  try {
    switch ($WorkerOp) {
      'probe' { $res.ok = $true }
      'install' {
        $logPath = Join-Path $env:USERPROFILE ('msi-install-' + [Guid]::NewGuid().ToString('N').Substring(0,8) + '.log')
        $argString = '/i "' + $Msi + '" /qn /norestart /l*v "' + $logPath + '"'
        $p = Start-Process -FilePath msiexec.exe -ArgumentList $argString -Wait -PassThru
        $res.msiExit = $p.ExitCode
        $res.logPath = $logPath
        $res.product = @(Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*' -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -eq 'FitnessAnalyzer' } | Select-Object DisplayName, DisplayVersion, PSChildName, InstallLocation)
        $dir = Join-Path $env:LOCALAPPDATA 'FitnessAnalyzer'
        $res.installDir = $dir
        $res.exePresent = Test-Path (Join-Path $dir 'FitnessAnalyzer.exe')
        $res.prismSwPresent = Test-Path (Join-Path $dir 'runtime\bin\prism_sw.dll')
        $res.glassPresent = Test-Path (Join-Path $dir 'runtime\bin\glass.dll')
        if ($res.exePresent) { $res.exeVersion = (Get-Item (Join-Path $dir 'FitnessAnalyzer.exe')).VersionInfo.FileVersion }
        $res.ok = ($res.msiExit -eq 0 -and $res.exePresent -and $res.prismSwPresent -and $res.glassPresent)
      }
      'launch-first-run' {
        $exe = Join-Path $env:LOCALAPPDATA 'FitnessAnalyzer\FitnessAnalyzer.exe'
        $start = Start-FitnessApp $exe $DataDir
        $ui = Complete-FirstRun $DataDir $true
        $marker = Join-Path $DataDir 'rc1-acceptance-marker.txt'
        Set-Content -LiteralPath $marker -Value ('rc1-acceptance ' + (Get-Date).ToString('o')) -Encoding UTF8
        $ui.markerPresent = Test-Path $marker
        $res.launch = $start; $res.ui = $ui; $res.snapshot = @(Get-DataSnapshot $DataDir)
        $res.ok = ($ui.workspaceWindowSeen -and $ui.mainWindowSeen -and $ui.dbPresent)
      }
      'snapshot' { $res.snapshot = @(Get-DataSnapshot $DataDir); $res.markerPresent = Test-Path (Join-Path $DataDir 'rc1-acceptance-marker.txt'); $res.ok = $true }
      'launch-existing' {
        $exe = Join-Path $env:LOCALAPPDATA 'FitnessAnalyzer\FitnessAnalyzer.exe'
        $start = Start-FitnessApp $exe $DataDir
        $ui = Complete-FirstRun $DataDir $false
        $res.launch = $start; $res.ui = $ui; $res.snapshot = @(Get-DataSnapshot $DataDir)
        $res.ok = ($ui.mainWindowSeen -and $ui.dbPresent)
      }
      'uninstall' {
        $entry = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*' -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -eq 'FitnessAnalyzer' } | Select-Object -First 1
        $res.hkcuProductCode = if ($entry) { $entry.PSChildName } else { $null }
        $code = $ProductCode
        if (-not $code -and $entry) { $code = $entry.PSChildName }
        $res.productCodeUsed = $code
        if ($code) { $u = Start-Process -FilePath msiexec.exe -ArgumentList ('/x ' + $code + ' /qn /norestart') -Wait -PassThru; $res.msiExit = $u.ExitCode } else { $res.msiExit = 'NO_PRODUCT' }
        Start-Sleep -Seconds 2
        $dir = Join-Path $env:LOCALAPPDATA 'FitnessAnalyzer'
        $res.installDirRemoved = -not (Test-Path $dir)
        $res.productEntriesAfter = @(Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*' -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -eq 'FitnessAnalyzer' }).Count
        $res.shortcutRemoved = -not (Test-Path (Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs\FitnessAnalyzer'))
        $res.dataDirStillPresent = Test-Path $DataDir
        $res.ok = ($res.msiExit -eq 0 -and $res.installDirRemoved -and $res.productEntriesAfter -eq 0 -and $res.shortcutRemoved)
      }
      default { throw ('unknown WorkerOp: ' + $WorkerOp) }
    }
  } catch { $res.error = $_.Exception.Message }
  $res | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $Out -Encoding UTF8
  if ($res.ok) { exit 0 } else { exit 1 }
}

if ($WorkerOp) { Invoke-WorkerMain; exit 0 }

# ================= outer (admin) mode ==================
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$workDir = Join-Path $Root ('.runtime-tmp\rc1\accept-' + $stamp)
New-Item -ItemType Directory -Force $workDir | Out-Null
$script:WorkDir = $workDir
if (-not $DevMsi) { $DevMsi = Join-Path $Root 'dist\release-3.4-rc1\FitnessAnalyzer-3.4.1-rc1-user.msi' }
if (-not $Rc1Msi) { $Rc1Msi = Join-Path $Root 'dist\release-3.4-rc2\FitnessAnalyzer-3.4.2-rc2-user.msi' }
$fromMsi = $DevMsi
$toMsi = $Rc1Msi
$skipReason = $SkipUiReason
if (-not $skipReason) { $skipReason = 'SkipUi: GUI automation disabled for this run.' }
$reportPath = Join-Path $workDir 'acceptance-report.json'
$report = [ordered]@{ schemaVersion = 2; kind = 'install-upgrade-uninstall-acceptance'; timestamp = (Get-Date).ToString('o'); host = $env:COMPUTERNAME; os = [System.Environment]::OSVersion.VersionString; fromMsi = $fromMsi; toMsi = $toMsi; fromMsiSha256 = $null; toMsiSha256 = $null; fromVersion = $null; toVersion = $null; uiMode = 'full'; user = $UserName; pass = $false; checks = [ordered]@{}; limitations = @(); cleanup = [ordered]@{} }
if ($SkipUi) { $report.uiMode = 'skip' }
try {
  foreach ($msiPath in @($fromMsi, $toMsi)) { if (-not (Test-Path $msiPath)) { throw ('MSI missing: ' + $msiPath) } }
  $fromArtifact = Get-ReleaseArtifact $fromMsi
  $toArtifact = Get-ReleaseArtifact $toMsi
  $report.fromMsiSha256 = $fromArtifact.msiSha256
  $report.toMsiSha256 = $toArtifact.msiSha256
  $report.checks.releaseArtifacts = [ordered]@{ from = $fromArtifact; to = $toArtifact }
  $report.checks.fromMsiHashMatchesSums = $fromArtifact.msiHashMatchesSums
  $report.checks.toMsiHashMatchesSums = $toArtifact.msiHashMatchesSums
  $report.checks.releaseJarHashMatchesSums = ($fromArtifact.jarHashMatchesSums -eq $true -and $toArtifact.jarHashMatchesSums -eq $true)
  $report.checks.releaseJarNameMatchesMsi = ($fromArtifact.jarNameMatchesMsi -eq $true -and $toArtifact.jarNameMatchesMsi -eq $true)
  $report.checks.releaseJarShaDiffers = ($fromArtifact.jarSha256 -ne $toArtifact.jarSha256)
  $report.realAppDataPath = Join-Path $env:APPDATA 'FitnessAnalyzer'
  $report.realAppDataExistedBefore = Test-Path $report.realAppDataPath
  $realAppDataBefore = @(Get-DirectoryFingerprint $report.realAppDataPath)
  $principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
  if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'this acceptance script must run elevated to create a temporary local user' }
  if ($SkipUserCreation) { throw 'SkipUserCreation is not supported for a real independent-user acceptance run' }
  if (-not $UserName) { $UserName = 'FA_RC1_' + (Get-Date -Format 'HHmmss') }
  $existing = Get-LocalUser -Name $UserName -ErrorAction SilentlyContinue
  if ($existing) { Remove-LocalUser -Name $UserName -ErrorAction SilentlyContinue; Start-Sleep -Seconds 2 }
  $passwordPlain = 'FaRc1!' + [Guid]::NewGuid().ToString('N').Substring(0,14)
  $password = ConvertTo-SecureString $passwordPlain -AsPlainText -Force
  New-LocalUser -Name $UserName -Password $password -PasswordNeverExpires -Description 'Temporary RC1 install/upgrade acceptance user' | Out-Null
  Add-LocalGroupMember -Group 'Users' -Member $UserName -ErrorAction SilentlyContinue
  $script:Credential = New-Object System.Management.Automation.PSCredential($UserName, $password)
  $report.user = $UserName
  Write-Output ('[verify] temporary user: ' + $UserName)

  $probe = Invoke-Worker 'probe'
  $report.checks.probe = $probe.data; if ($probe.exitCode -ne 0) { throw 'temp user probe failed' }
  $fromMsiProps = Get-MsiProperties $fromMsi
  $toMsiProps = Get-MsiProperties $toMsi
  $fromMsiVersion = $fromMsiProps['ProductVersion']
  $toMsiVersion = $toMsiProps['ProductVersion']
  $fromProductCode = $fromMsiProps['ProductCode']
  $toProductCode = $toMsiProps['ProductCode']
  $report.fromVersion = $fromMsiVersion
  $report.toVersion = $toMsiVersion
  $report.checks.msiMetadata = [ordered]@{
    from = [ordered]@{ productVersion = $fromMsiVersion; productCode = $fromProductCode; upgradeCode = $fromMsiProps['UpgradeCode']; jarName = $fromArtifact.jarName; jarSha256 = $fromArtifact.jarSha256 }
    to = [ordered]@{ productVersion = $toMsiVersion; productCode = $toProductCode; upgradeCode = $toMsiProps['UpgradeCode']; jarName = $toArtifact.jarName; jarSha256 = $toArtifact.jarSha256 }
    sameUpgradeCode = ($fromMsiProps['UpgradeCode'] -eq $toMsiProps['UpgradeCode'])
    productCodeChanged = ($fromProductCode -ne $toProductCode)
    toVersionIsGreater = ([version]$toMsiVersion -gt [version]$fromMsiVersion)
  }
  Write-Output ('[verify] worker profile: ' + $probe.data.profile)
  $dataDir = Join-Path $workDir 'data-rc1'
  New-Item -ItemType Directory -Force $dataDir | Out-Null
  $dataDirForUser = $dataDir

  Write-Output ('[verify] installing from MSI (' + $fromMsiVersion + ') as temp user')
  $fromInstall = Invoke-Worker 'install' @{ Msi = $fromMsi }
  $report.checks.fromInstall = $fromInstall.data
  if ($fromInstall.exitCode -ne 0) { throw ('from MSI install failed: exit ' + $fromInstall.exitCode) }
  $fromExeVersion = $fromInstall.data.exeVersion
  $fromInstalled = Get-InstalledAppInfo $probe.data.profile
  $report.checks.fromInstalledApp = [ordered]@{ dir = $fromInstalled.dir; exePresent = $fromInstalled.exePresent; exeVersion = $fromInstalled.exeVersion; jarName = $fromInstalled.jarName; jarSha256 = $fromInstalled.jarSha256; releaseJarName = $fromArtifact.jarName; releaseJarSha256 = $fromArtifact.jarSha256; jarMatchesRelease = ($fromInstalled.jarSha256 -and $fromInstalled.jarSha256 -eq $fromArtifact.jarSha256) }

  $snapshotBefore = @()
  if (-not $SkipUi) {
    Write-Output ('[verify] first launch of installed ' + $fromMsiVersion + ' (isolated data dir, UI automation)')
    $fromRun = Invoke-Worker 'launch-first-run' @{ DataDir = $dataDirForUser }
    $report.checks.fromFirstRun = $fromRun.data
    if ($fromRun.exitCode -ne 0) { $report.limitations += ('from-version first launch (' + $fromMsiVersion + ') did not reach the main UI; the upgrade path is still tested but the baseline first-run UI could not be fully exercised.') }
    $snapshotBefore = @($fromRun.data.snapshot)
  } else {
    Write-Output '[verify] SkipUi: creating isolated data marker and snapshot without launching the app'
    Set-Content -LiteralPath (Join-Path $dataDirForUser 'rc1-acceptance-marker.txt') -Value ('rc1-acceptance ' + (Get-Date).ToString('o')) -Encoding UTF8
    $snapshotBefore = @(Get-DataSnapshot $dataDirForUser)
    $report.checks.fromFirstRun = [ordered]@{ skipped = $true; reason = $skipReason; markerPresent = (Test-Path (Join-Path $dataDirForUser 'rc1-acceptance-marker.txt')); snapshot = $snapshotBefore }
  }

  Write-Output ('[verify] installing to MSI (' + $toMsiVersion + ', upgrade) as temp user')
  $toInstall = Invoke-Worker 'install' @{ Msi = $toMsi }
  $report.checks.toInstall = $toInstall.data
  if ($toInstall.exitCode -ne 0) { throw ('to MSI upgrade failed: exit ' + $toInstall.exitCode) }
  $toExeVersion = $toInstall.data.exeVersion
  $upgradeLogEvidence = [ordered]@{ logPath = $toInstall.data.logPath; fromProductCodeMentioned = $false; toProductCodeMentioned = $false; removeExistingProducts = $false; installCompleted = $false }
  if ($toInstall.data.logPath -and (Test-Path $toInstall.data.logPath)) {
    $upgradeLogEvidence.fromProductCodeMentioned = [bool](Select-String -LiteralPath $toInstall.data.logPath -SimpleMatch $fromProductCode -ErrorAction SilentlyContinue | Select-Object -First 1)
    $upgradeLogEvidence.toProductCodeMentioned = [bool](Select-String -LiteralPath $toInstall.data.logPath -SimpleMatch $toProductCode -ErrorAction SilentlyContinue | Select-Object -First 1)
    $upgradeLogEvidence.removeExistingProducts = [bool](Select-String -LiteralPath $toInstall.data.logPath -Pattern 'RemoveExistingProducts' -ErrorAction SilentlyContinue | Select-Object -First 1)
    $upgradeLogEvidence.installCompleted = [bool](Select-String -LiteralPath $toInstall.data.logPath -Pattern 'Installation completed successfully|installation completed successfully' -ErrorAction SilentlyContinue | Select-Object -First 1)
  }
  $report.checks.msiUpgradeLog = $upgradeLogEvidence
  $fromExeNormalized = ConvertTo-NormalizedVersion $fromExeVersion
  $toExeNormalized = ConvertTo-NormalizedVersion $toExeVersion
  $fromMsiNormalized = ConvertTo-NormalizedVersion $fromMsiVersion
  $toMsiNormalized = ConvertTo-NormalizedVersion $toMsiVersion
  $fromExeMatchesMsi = ($fromExeNormalized -ne $null -and $fromExeNormalized -eq $fromMsiNormalized)
  $toExeMatchesMsi = ($toExeNormalized -ne $null -and $toExeNormalized -eq $toMsiNormalized)
  $report.checks.versionTransition = [ordered]@{ fromMsiVersion = $fromMsiVersion; toMsiVersion = $toMsiVersion; fromExeVersion = $fromExeVersion; toExeVersion = $toExeVersion; fromExeMatchesMsi = $fromExeMatchesMsi; toExeMatchesMsi = $toExeMatchesMsi; exeVersionChanged = ($fromExeNormalized -ne $toExeNormalized -and $fromExeMatchesMsi -and $toExeMatchesMsi); fromProductCode = $fromProductCode; toProductCode = $toProductCode; productCodeChanged = ($fromProductCode -ne $toProductCode) }
  if ($fromProductCode -eq $toProductCode) { throw 'to-MSI ProductCode equals from-MSI ProductCode; MajorUpgrade would be invalid' }
  if ($fromExeNormalized -eq $toExeNormalized) { throw 'installed exe version did not change after the upgrade' }
  if (-not $fromExeMatchesMsi) { throw ('installed from-version exe ' + $fromExeVersion + ' does not match MSI ProductVersion ' + $fromMsiVersion) }
  if (-not $toExeMatchesMsi) { throw ('installed to-version exe ' + $toExeVersion + ' does not match MSI ProductVersion ' + $toMsiVersion) }

  Write-Output '[verify] data snapshot after upgrade, before to-version launch'
  $snapshotAfter = @(Get-DataSnapshot $dataDirForUser)
  $report.checks.dataAfterUpgrade = [ordered]@{ snapshot = $snapshotAfter; markerPresent = (Test-Path (Join-Path $dataDirForUser 'rc1-acceptance-marker.txt')) }
  $snapshotMatch = $false
  if ($snapshotBefore.Count -gt 0 -and $snapshotAfter.Count -gt 0) {
    $before = @($snapshotBefore | ForEach-Object { $_.name + '=' + $_.sha256 }) -join ';'
    $after = @($snapshotAfter | ForEach-Object { $_.name + '=' + $_.sha256 }) -join ';'
    $snapshotMatch = ($before -eq $after)
  }
  $report.checks.dataPreservedAcrossUpgrade = $snapshotMatch
  $toInstalled = Get-InstalledAppInfo $probe.data.profile
  $fromJarMatchesRelease = ($fromInstalled.jarSha256 -and $fromInstalled.jarSha256 -eq $fromArtifact.jarSha256)
  $toJarMatchesRelease = ($toInstalled.jarSha256 -and $toInstalled.jarSha256 -eq $toArtifact.jarSha256)
  $jarPayloadChanged = ($fromInstalled.jarSha256 -and $toInstalled.jarSha256 -and $fromInstalled.jarSha256 -ne $toInstalled.jarSha256)
  $report.checks.installedAppAfterUpgrade = [ordered]@{ dir = $toInstalled.dir; exeVersion = $toInstalled.exeVersion; jarName = $toInstalled.jarName; jarSha256 = $toInstalled.jarSha256; releaseJarName = $toArtifact.jarName; releaseJarSha256 = $toArtifact.jarSha256; jarMatchesRelease = $toJarMatchesRelease; fromInstalledJarSha256 = $fromInstalled.jarSha256; fromReleaseJarSha256 = $fromArtifact.jarSha256; fromJarMatchesRelease = $fromJarMatchesRelease; jarPayloadChanged = $jarPayloadChanged }

  $toRun = [pscustomobject]@{ exitCode = 0; data = [ordered]@{ skipped = $true } }
  if (-not $SkipUi) {
    Write-Output '[verify] launching upgraded to-version (existing workspace, same data dir)'
    $toRun = Invoke-Worker 'launch-existing' @{ DataDir = $dataDirForUser }
    $report.checks.toFirstRun = $toRun.data
    if ($toRun.exitCode -ne 0) { throw 'upgraded app launch did not reach the main UI' }
  } else {
    $report.checks.toFirstRun = [ordered]@{ skipped = $true; reason = $skipReason }
  }

  Write-Output '[verify] uninstalling to-version as temp user'
  $uninstall = Invoke-Worker 'uninstall' @{ DataDir = $dataDirForUser; ProductCode = $toProductCode }
  $report.checks.uninstall = $uninstall.data
  if ($uninstall.exitCode -ne 0) { throw ('uninstall failed: exit ' + $uninstall.exitCode) }

  $realAppDataAfter = @(Get-DirectoryFingerprint $report.realAppDataPath)
  $report.realAppDataFileCount = @($realAppDataBefore).Count
  $report.realAppDataUntouched = ((@($realAppDataBefore) -join ';') -eq (@($realAppDataAfter) -join ';'))
  $report.checks.realAppDataUntouched = $report.realAppDataUntouched
  $report.checks.tempUserRoamingAppDataCreated = Test-Path (Join-Path $probe.data.profile 'AppData\Roaming\FitnessAnalyzer')

  $report.pass = ($report.checks.fromMsiHashMatchesSums -eq $true -and $report.checks.toMsiHashMatchesSums -eq $true -and $report.checks.releaseJarHashMatchesSums -eq $true -and $report.checks.releaseJarNameMatchesMsi -eq $true -and $report.checks.releaseJarShaDiffers -eq $true -and $fromInstall.exitCode -eq 0 -and $toInstall.exitCode -eq 0 -and $report.checks.msiMetadata.productCodeChanged -eq $true -and $report.checks.msiMetadata.sameUpgradeCode -eq $true -and $report.checks.msiMetadata.toVersionIsGreater -eq $true -and $report.checks.versionTransition.exeVersionChanged -eq $true -and $report.checks.dataPreservedAcrossUpgrade -eq $true -and $fromJarMatchesRelease -eq $true -and $toJarMatchesRelease -eq $true -and $jarPayloadChanged -eq $true -and $report.checks.msiUpgradeLog.installCompleted -eq $true -and $report.checks.msiUpgradeLog.removeExistingProducts -eq $true -and $report.checks.msiUpgradeLog.fromProductCodeMentioned -eq $true -and $report.checks.msiUpgradeLog.toProductCodeMentioned -eq $true -and $report.realAppDataUntouched -eq $true -and $toRun.exitCode -eq 0 -and $uninstall.exitCode -eq 0)
  if ($SkipUi) { $report.limitations += ('UI launch path was skipped: ' + $skipReason) } else { $report.limitations += 'The temporary user is a separate local Windows account created for this run; JavaFX dialogs are driven by UI Automation plus PostMessage(Enter) for the new-workspace modal inside that account.' }
  $report.limitations += 'Each app launch uses an isolated FITNESSANALYZER_DATA_DIR; the real %APPDATA%\FitnessAnalyzer is never used.'
} catch {
  $report.error = $_.Exception.Message
} finally {
  try {
    Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Where-Object { $_.SessionId -eq (Get-Process -Id $PID).SessionId } | Stop-Process -Force -ErrorAction SilentlyContinue
  } catch { }
  if (-not $KeepUser -and $UserName) {
    try {
      $userObj = Get-LocalUser -Name $UserName -ErrorAction SilentlyContinue
      if ($userObj) {
        $sid = $userObj.SID.Value
        $profileDir = Join-Path 'C:\Users' $UserName
        foreach ($candidate in @($report.checks.fromInstall.logPath, $report.checks.toInstall.logPath)) {
          if ($candidate -and (Test-Path $candidate)) {
            $dest = Join-Path $workDir ('msi-' + [System.IO.Path]::GetFileName($candidate))
            Copy-Item -LiteralPath $candidate -Destination $dest -Force -ErrorAction SilentlyContinue
            $report.cleanup.msiLogsCopied = @($report.cleanup.msiLogsCopied) + $dest
          }
        }
        Remove-LocalUser -Name $UserName -ErrorAction SilentlyContinue
        Start-Sleep -Seconds 2
        $report.cleanup.userRemoved = ($null -eq (Get-LocalUser -Name $UserName -ErrorAction SilentlyContinue))
        $profileObj = Get-CimInstance Win32_UserProfile -ErrorAction SilentlyContinue | Where-Object { $_.SID -eq $sid }
        if ($profileObj) { Remove-CimInstance -InputObject $profileObj -ErrorAction SilentlyContinue; Start-Sleep -Seconds 1 }
        $profileStill = @(Get-CimInstance Win32_UserProfile -ErrorAction SilentlyContinue | Where-Object { $_.SID -eq $sid }).Count
        $report.cleanup.profileRemoved = ($profileStill -eq 0)
        $report.cleanup.profileDir = $profileDir
        $report.cleanup.profileDirRemoved = -not (Test-Path $profileDir)
      } else {
        $report.cleanup.userRemoved = $true
        $report.cleanup.profileRemoved = $true
        $report.cleanup.note = 'temporary user not present at cleanup time'
      }
    } catch { $report.cleanup.error = $_.Exception.Message }
  } else { $report.cleanup.userRetained = $UserName }
  if ($report.pass -eq $true -and ($report.cleanup.userRemoved -ne $true -or $report.cleanup.profileRemoved -ne $true)) {
    $report.pass = $false
    $report.error = 'temporary user/profile cleanup verification failed'
  }
  $report | ConvertTo-Json -Depth 14 | Set-Content -LiteralPath $reportPath -Encoding UTF8
  Write-Output ('REPORT=' + $reportPath)
  Write-Output ('PASS=' + $report.pass)
}
if (-not $report.pass) { exit 1 }