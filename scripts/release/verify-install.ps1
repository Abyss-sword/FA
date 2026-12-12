param(
  [string]$Root = (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)),
  [string]$Msi = '',
  [string]$Report = '',
  [switch]$SkipInstall,
  [switch]$UninstallAfter,
  [switch]$KeepRunning,
  [int]$TimeoutSec = 90
)
$ErrorActionPreference = 'Stop'
if (-not $Msi) { $Msi = Join-Path $Root 'dist\release-3.0-rc3.1\FitnessAnalyzer-3.0.1.msi' }
if (-not $Report) {
  $Report = Join-Path $Root ('docs\evidence\release\install-acceptance-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '.json')
}
New-Item -ItemType Directory -Force (Split-Path -Parent $Report) | Out-Null
$checks = [ordered]@{}
$result = [ordered]@{
  schemaVersion = 1
  kind = 'msi-install-acceptance'
  timestamp = (Get-Date).ToString('o')
  gitSha = (& git -C $Root rev-parse HEAD 2>$null)
  msi = $Msi
  pass = $false
  checks = $checks
  limitations = @()
}
try {
  $checks.msiPresent = Test-Path $Msi
  if (-not $checks.msiPresent) { throw "MSI missing: $Msi" }
  $checks.msiSha256 = (Get-FileHash $Msi -Algorithm SHA256).Hash.ToLower()
  $sums = Join-Path (Split-Path -Parent $Msi) 'SHA256SUMS.txt'
  if (Test-Path $sums) {
    $line = Select-String -Path $sums -Pattern ([regex]::Escape((Split-Path -Leaf $Msi))) | Select-Object -First 1
    if ($line) { $checks.expectedSha256 = ($line.Line -split '\s+')[0]; $checks.hashMatches = ($checks.expectedSha256 -eq $checks.msiSha256) }
  } else { $result.limitations += 'SHA256SUMS.txt missing; hash not compared' }

  if (-not $SkipInstall) {
    $installLog = Join-Path $Root ('.runtime-tmp\install-acceptance-' + (Get-Date -Format 'HHmmss') + '.log')
    $p = Start-Process msiexec.exe -ArgumentList @('/i', ('"' + $Msi + '"'), '/qn', '/norestart', '/l*v', ('"' + $installLog + '"')) -Wait -PassThru
    $checks.installExit = $p.ExitCode
    if ($p.ExitCode -ne 0) { throw "msiexec install exit $($p.ExitCode)" }
  } else { $checks.installExit = 'SKIPPED' }

  $reg = Get-ItemProperty HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*, HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\* -ErrorAction SilentlyContinue |
    Where-Object { $_.DisplayName -eq 'FitnessAnalyzer' } | Select-Object -First 1
  $checks.installedVersion = if ($reg) { $reg.DisplayVersion } else { $null }
  $checks.productCode = if ($reg) { $reg.PSChildName } else { $null }

  $exe = Join-Path $env:ProgramFiles 'FitnessAnalyzer\FitnessAnalyzer.exe'
  $checks.exePresent = Test-Path $exe
  $checks.prismSwPresent = Test-Path (Join-Path (Split-Path $exe) 'runtime\bin\prism_sw.dll')
  $checks.glassPresent = Test-Path (Join-Path (Split-Path $exe) 'runtime\bin\glass.dll')
  if (-not $checks.exePresent) { throw "installed exe missing: $exe" }

  Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Stop-Process -Force
  $appLog = Join-Path $env:APPDATA 'FitnessAnalyzer\logs\app.log'
  $before = if (Test-Path $appLog) { (Get-Item $appLog).Length } else { 0 }
  $proc = Start-Process $exe -PassThru
  $windowTitle = ''
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  while ((Get-Date) -lt $deadline) {
    foreach ($pr in (Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue)) {
      if ($pr.MainWindowTitle) { $windowTitle = $pr.MainWindowTitle; break }
    }
    if ($windowTitle) { break }
    Start-Sleep -Milliseconds 500
  }
  $checks.firstWindowTitle = $windowTitle
  $checks.windowSeen = [bool]$windowTitle
  if (-not $windowTitle) { throw 'main window not seen within timeout' }

  Add-Type -AssemblyName UIAutomationClient
  Add-Type -AssemblyName UIAutomationTypes
  function Find-Handle([string]$titlePart) {
    $candidate = Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue |
      Where-Object { $_.MainWindowTitle -like ('*' + $titlePart + '*') } | Select-Object -First 1
    if ($candidate) { return $candidate.MainWindowHandle }
    return [IntPtr]::Zero
  }
  function Invoke-ButtonByName([IntPtr]$handle, [string[]]$names) {
    if ($handle -eq [IntPtr]::Zero) { return $false }
    $root = [System.Windows.Automation.AutomationElement]::FromHandle($handle)
    foreach ($name in $names) {
      $cond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::NameProperty, $name)
      $el = $root.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $cond)
      if ($el -ne $null) {
        try {
          $pattern = $el.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern)
          $pattern.Invoke()
          return $true
        } catch { }
      }
    }
    return $false
  }
  $welcomeHandle = Find-Handle '欢迎'
  $checks.welcomeWindowSeen = $welcomeHandle -ne [IntPtr]::Zero
  $welcomeDismissed = $false
  if ($welcomeHandle -ne [IntPtr]::Zero) {
    $welcomeDismissed = Invoke-ButtonByName $welcomeHandle @('开始使用', '开始', 'Continue', 'Get Started', '开始设置')
  }
  $checks.welcomeDismissed = $welcomeDismissed
  Start-Sleep -Seconds 6

  $mainHandle = [IntPtr]::Zero
  $mainTitle = ''
  foreach ($pr in (Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue)) {
    if ($pr.MainWindowTitle -and $pr.MainWindowTitle -notlike '*欢迎*' -and $pr.MainWindowTitle -ne 'FitnessAnalyzer.exe') {
      $mainHandle = $pr.MainWindowHandle; $mainTitle = $pr.MainWindowTitle; break
    }
  }
  $checks.mainWindowTitle = $mainTitle
  $tabNames = @()
  if ($mainHandle -ne [IntPtr]::Zero) {
    $mainRoot = [System.Windows.Automation.AutomationElement]::FromHandle($mainHandle)
    $tabCond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::ControlTypeProperty, [System.Windows.Automation.ControlType]::TabItem)
    $tabs = $mainRoot.FindAll([System.Windows.Automation.TreeScope]::Descendants, $tabCond)
    foreach ($tab in $tabs) { if ($tab.Current.Name) { $tabNames += $tab.Current.Name } }
  }
  $checks.tabNames = $tabNames
  $checks.businessUiReached = ($mainHandle -ne [IntPtr]::Zero) -and ($tabNames.Count -gt 0)
  $workflowDone = $false
  $target = $null
  if ($checks.businessUiReached) {
    $target = $tabNames | Where-Object { $_ -match '训练|Training|计划|Plan' } | Select-Object -First 1
    if ($target) {
      try {
        $cond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::NameProperty, $target)
        $el = $mainRoot.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $cond)
        if ($el -ne $null) {
          $sel = $el.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern)
          $sel.Select()
          $workflowDone = $true
        }
      } catch { }
    }
  }
  $checks.minimalWorkflowCompleted = $workflowDone
  $checks.selectedTab = if ($workflowDone) { $target } else { $null }

  $newLog = ''
  if (Test-Path $appLog) {
    $fs = [IO.File]::Open($appLog, 'Open', 'Read', 'ReadWrite')
    $fs.Seek([Math]::Max(0, $before - 200), 'Begin') | Out-Null
    $sr = New-Object IO.StreamReader($fs, [Text.Encoding]::UTF8)
    $newLog = $sr.ReadToEnd()
    $sr.Close()
    $fs.Close()
  }
  $checks.logInitialized = $newLog -match '数据库初始化完成'
  $checks.logTail = (($newLog -split "\r?\n") | Select-Object -Last 8) -join "\r\n"
  $checks.appLog = $appLog

  if (-not $KeepRunning) {
    Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Stop-Process -Force
    $checks.stoppedAfterCheck = $true
  }
  if ($UninstallAfter -and $checks.productCode) {
    $u = Start-Process msiexec.exe -ArgumentList @('/x', $checks.productCode, '/qn', '/norestart') -Wait -PassThru
    $checks.uninstallExit = $u.ExitCode
  }
  $result.pass = ($checks.exePresent -and $checks.prismSwPresent -and $checks.windowSeen -and
    $checks.logInitialized -and $checks.businessUiReached -and $checks.minimalWorkflowCompleted -and
    ($checks.installExit -eq 0 -or $checks.installExit -eq 'SKIPPED'))
} catch {
  $result.error = $_.Exception.Message
} finally {
  $result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $Report -Encoding UTF8
  Write-Output ('REPORT=' + $Report)
  Write-Output ('PASS=' + $result.pass)
}
if (-not $result.pass) { exit 1 }
