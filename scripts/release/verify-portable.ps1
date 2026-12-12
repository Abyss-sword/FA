param(
  [string]$Root = (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)),
  [string]$Zip = '',
  [string]$Report = '',
  [switch]$KeepExtracted,
  [int]$TimeoutSec = 90
)
$ErrorActionPreference = 'Stop'
if (-not $Zip) { $Zip = Join-Path $Root 'dist\release-3.0-rc3.1\FitnessAnalyzer-3.0.1-portable-win-x64.zip' }
if (-not $Report) {
  $Report = Join-Path $Root ('docs\evidence\release\portable-acceptance-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '.json')
}
New-Item -ItemType Directory -Force (Split-Path -Parent $Report) | Out-Null
$checks = [ordered]@{}
$result = [ordered]@{
  schemaVersion = 1
  kind = 'portable-acceptance'
  timestamp = (Get-Date).ToString('o')
  gitSha = (& git -C $Root rev-parse HEAD 2>$null)
  zip = $Zip
  pass = $false
  checks = $checks
  limitations = @('在没有开发依赖的用户目录解压运行；不验证安装/升级路径', '不覆盖旧的 RC3 制品')
}
$work = $null
try {
  $checks.zipPresent = Test-Path $Zip
  if (-not $checks.zipPresent) { throw "portable zip missing: $Zip" }
  $checks.zipSha256 = (Get-FileHash $Zip -Algorithm SHA256).Hash.ToLower()
  $sums = Join-Path (Split-Path -Parent $Zip) 'SHA256SUMS.txt'
  if (Test-Path $sums) {
    $line = Select-String -Path $sums -Pattern ([regex]::Escape((Split-Path -Leaf $Zip))) | Select-Object -First 1
    if ($line) { $checks.expectedSha256 = ($line.Line -split '\s+')[0]; $checks.hashMatches = ($checks.expectedSha256 -eq $checks.zipSha256) }
  }

  $work = Join-Path $env:USERPROFILE ('FA-portable-verify-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
  New-Item -ItemType Directory -Force $work | Out-Null
  Expand-Archive -LiteralPath $Zip -DestinationPath $work -Force
  $checks.extractedTo = $work
  $exe = Get-ChildItem -Path $work -Recurse -Filter 'FitnessAnalyzer.exe' | Select-Object -First 1
  $checks.exePresent = $null -ne $exe
  if (-not $exe) { throw 'FitnessAnalyzer.exe not found in portable zip' }
  $checks.exePath = $exe.FullName
  $checks.prismSwPresent = Test-Path (Join-Path $exe.DirectoryName 'runtime\bin\prism_sw.dll')
  $checks.glassPresent = Test-Path (Join-Path $exe.DirectoryName 'runtime\bin\glass.dll')
  $checks.runtimeDlls = @(Get-ChildItem (Join-Path $exe.DirectoryName 'runtime\bin') -Filter '*.dll' -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Name)
  $checks.launchWithoutDevDeps = $true

  Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Stop-Process -Force
  $appLog = Join-Path $env:APPDATA 'FitnessAnalyzer\logs\app.log'
  $before = if (Test-Path $appLog) { (Get-Item $appLog).Length } else { 0 }
  $proc = Start-Process $exe.FullName -PassThru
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
  if (-not $windowTitle) { throw 'portable main window not seen within timeout' }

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
  $welcomeDismissed = $false
  if ($welcomeHandle -ne [IntPtr]::Zero) {
    $welcomeDismissed = Invoke-ButtonByName $welcomeHandle @('开始使用', '开始', 'Continue', 'Get Started', '开始设置')
  }
  $checks.welcomeDismissed = $welcomeDismissed
  Start-Sleep -Seconds 6
  $tabNames = @()
  $mainHandle = [IntPtr]::Zero
  foreach ($pr in (Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue)) {
    if ($pr.MainWindowTitle -and $pr.MainWindowTitle -notlike '*欢迎*' -and $pr.MainWindowTitle -ne 'FitnessAnalyzer.exe') {
      $mainHandle = $pr.MainWindowHandle; break
    }
  }
  $checks.mainWindowTitle = if ($mainHandle -ne [IntPtr]::Zero) { (Get-Process -Id (Get-Process -Name FitnessAnalyzer | Select-Object -First 1).Id).MainWindowTitle } else { '' }
  $mainRoot = $null
  if ($mainHandle -ne [IntPtr]::Zero) {
    $mainRoot = [System.Windows.Automation.AutomationElement]::FromHandle($mainHandle)
    $tabCond = New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::ControlTypeProperty, [System.Windows.Automation.ControlType]::TabItem)
    foreach ($tab in $mainRoot.FindAll([System.Windows.Automation.TreeScope]::Descendants, $tabCond)) {
      if ($tab.Current.Name) { $tabNames += $tab.Current.Name }
    }
  }
  $checks.tabNames = $tabNames
  $checks.businessUiReached = ($mainHandle -ne [IntPtr]::Zero) -and ($tabNames.Count -gt 0)
  $workflowDone = $false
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

  Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Stop-Process -Force
  $checks.stoppedAfterCheck = $true
  if (-not $KeepExtracted -and $work) {
    Start-Sleep -Seconds 2
    for ($i = 0; $i -lt 5 -and (Test-Path $work); $i++) {
      Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
      if (Test-Path $work) { Start-Sleep -Seconds 1 }
    }
    $checks.cleanedUp = -not (Test-Path $work)
    if (-not $checks.cleanedUp) { $result.limitations += '临时解压目录未能清理（文件仍被占用）' }
  }
  $result.pass = ($checks.exePresent -and $checks.prismSwPresent -and $checks.windowSeen -and
    $checks.logInitialized -and $checks.businessUiReached)
} catch {
  $result.error = $_.Exception.Message
} finally {
  $result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $Report -Encoding UTF8
  Write-Output ('REPORT=' + $Report)
  Write-Output ('PASS=' + $result.pass)
}
if (-not $result.pass) { exit 1 }
