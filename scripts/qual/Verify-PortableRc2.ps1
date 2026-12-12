#requires -Version 5.1
<#
.SYNOPSIS
  Run the real RC2 portable package from an isolated directory and capture its real first window.
  Never reads or writes %APPDATA%\FitnessAnalyzer: the app gets an isolated FITNESSANALYZER_DATA_DIR.
#>
[CmdletBinding()]
param(
  [string]$Root = '',
  [string]$Zip = '',
  [string]$Out = '',
  [int]$TimeoutSec = 120
)
$ErrorActionPreference = 'Stop'
if (-not $Root) { $Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot) }
$Root = (Resolve-Path $Root).Path
if (-not $Zip) { $Zip = Join-Path $Root 'dist\release-3.4-rc2\FitnessAnalyzer-3.4.2-rc2-portable-win-x64.zip' }
if (-not $Out) { $Out = Join-Path $Root 'docs\evidence\3.4-qual\D3' }
New-Item -ItemType Directory -Force $Out | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$work = Join-Path $env:TEMP ('fa-qual-portable-' + $stamp)
$dataDir = Join-Path $work 'data'
New-Item -ItemType Directory -Force $work,$dataDir | Out-Null
$result = [ordered]@{ schemaVersion = 1; kind = 'rc2-portable-run'; workRoot = $env:TEMP; timestamp = (Get-Date).ToString('o'); zip = $Zip; work = $work; dataDir = $dataDir; checks = [ordered]@{}; windows = @(); pass = $false }
Add-Type -ReferencedAssemblies 'System.Drawing' -TypeDefinition @'
using System;
using System.Text;
using System.Collections.Generic;
using System.Runtime.InteropServices;
public class QualWin32 {
  public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumWindowsProc cb, IntPtr lParam);
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int count);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT rect);
  [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr hWnd, IntPtr hdc, uint flags);
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }
  public static List<IntPtr> Windows(uint[] pids) {
    var r = new List<IntPtr>();
    EnumWindows((h,l) => { uint p; GetWindowThreadProcessId(h, out p); foreach (uint q in pids) { if (p==q && IsWindowVisible(h)) { r.Add(h); break; } } return true; }, IntPtr.Zero);
    return r;
  }
  public static string Title(IntPtr h) { var sb=new StringBuilder(512); GetWindowText(h,sb,512); return sb.ToString(); }
  public static bool Save(IntPtr h, string path) {
    RECT rect; if (!GetWindowRect(h, out rect)) return false;
    int w = rect.Right - rect.Left, hgt = rect.Bottom - rect.Top;
    if (w <= 0 || hgt <= 0) return false;
    using (var bmp = new System.Drawing.Bitmap(w, hgt))
    using (var g = System.Drawing.Graphics.FromImage(bmp)) {
      IntPtr hdc = g.GetHdc();
      bool ok = PrintWindow(h, hdc, 2);
      g.ReleaseHdc(hdc);
      bmp.Save(path, System.Drawing.Imaging.ImageFormat.Png);
      return ok;
    }
  }
}
'@
Add-Type -AssemblyName System.Drawing -ErrorAction SilentlyContinue
try {
  $sha = (Get-FileHash -LiteralPath $Zip -Algorithm SHA256).Hash.ToLowerInvariant()
  $result.checks.zipSha256 = $sha
  $sums = Join-Path (Split-Path -Parent $Zip) 'SHA256SUMS.txt'
  $expected = (Select-String -LiteralPath $sums -Pattern (Split-Path -Leaf $Zip) | Select-Object -First 1).Line -split '\s+' | Select-Object -First 1
  $result.checks.expectedSha256 = $expected
  $result.checks.hashMatches = ($expected -eq $sha)
  Expand-Archive -LiteralPath $Zip -DestinationPath $work -Force
  $exe = Get-ChildItem $work -Recurse -Filter 'FitnessAnalyzer.exe' | Select-Object -First 1
  if (-not $exe) { throw 'FitnessAnalyzer.exe not found' }
  $result.checks.exe = $exe.FullName
  $result.checks.exeVersion = $exe.VersionInfo.FileVersion
  $result.checks.runtimePrismSw = Test-Path (Join-Path $exe.DirectoryName 'runtime\bin\prism_sw.dll')
  $result.checks.runtimeGlass = Test-Path (Join-Path $exe.DirectoryName 'runtime\bin\glass.dll')
  $appJar = Get-ChildItem (Join-Path $exe.DirectoryName 'app') -Filter '*.jar' | Select-Object -First 1
  $result.checks.appJar = if ($appJar) { $appJar.Name } else { $null }
  $result.checks.appJarSha256 = if ($appJar) { (Get-FileHash $appJar.FullName -Algorithm SHA256).Hash.ToLowerInvariant() } else { $null }
  $releaseJar = Join-Path (Split-Path -Parent $Zip) 'FitnessAnalyzer-3.4.2-rc2.jar'
  $result.checks.releaseJarSha256 = if (Test-Path $releaseJar) { (Get-FileHash $releaseJar -Algorithm SHA256).Hash.ToLowerInvariant() } else { $null }
  $result.checks.jarMatchesRelease = ($result.checks.appJarSha256 -and $result.checks.appJarSha256 -eq $result.checks.releaseJarSha256)
  $env:FITNESSANALYZER_DATA_DIR = $dataDir
  Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Where-Object { $_.SessionId -eq (Get-Process -Id $PID).SessionId } | Stop-Process -Force -ErrorAction SilentlyContinue
  Start-Sleep -Seconds 1
  $launcher = Start-Process -FilePath $exe.FullName -PassThru
  $result.checks.launcherPid = $launcher.Id
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  $hits = @()
  while ((Get-Date) -lt $deadline) {
    $pids = @(Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Where-Object { $_.StartTime -ge $launcher.StartTime.AddSeconds(-2) } | Select-Object -ExpandProperty Id)
    $pids += @(Get-Process java -ErrorAction SilentlyContinue | Where-Object { $_.StartTime -ge $launcher.StartTime.AddSeconds(-2) } | Select-Object -ExpandProperty Id)
    $hits = @([QualWin32]::Windows([uint32[]]$pids) | ForEach-Object { [pscustomobject]@{ Handle = $_; Title = [QualWin32]::Title($_) } })
    if ($hits.Where({ $_.Title -like 'FitnessAnalyzer*' -or $_.Title -like '*FitnessAnalyzer*' }).Count -gt 0) { break }
    Start-Sleep -Milliseconds 600
  }
  $result.windows = @($hits | ForEach-Object { $_.Title })
  $target = $hits | Where-Object { $_.Title -like '*FitnessAnalyzer*' } | Select-Object -First 1
  if (-not $target) { throw ('no FitnessAnalyzer window; windows=' + ($result.windows -join '|')) }
  $shot = Join-Path $Out ('rc2-portable-first-window-' + $stamp + '.png')
  $ok = [QualWin32]::Save($target.Handle, $shot)
  $result.checks.screenshot = $shot
  $result.checks.printWindowOk = $ok
  $result.checks.windowTitle = $target.Title
  Start-Sleep -Seconds 4
  $result.checks.dataFiles = @(Get-ChildItem $dataDir -Recurse -File -ErrorAction SilentlyContinue | Select-Object -First 20 | ForEach-Object { $_.FullName.Substring($dataDir.Length + 1) + '|' + $_.Length })
  $result.checks.appLock = Test-Path (Join-Path $dataDir 'app.lock')
  $result.checks.identityDb = Test-Path (Join-Path $dataDir 'identity.db')
  $result.checks.workspacesDir = Test-Path (Join-Path $dataDir 'workspaces')
  $result.checks.logTail = @(Get-Content (Join-Path $dataDir 'logs\app.log') -Tail 5 -ErrorAction SilentlyContinue)
  $result.pass = ($result.checks.hashMatches -and $result.checks.runtimePrismSw -and $result.checks.runtimeGlass -and $result.checks.jarMatchesRelease -and $result.checks.printWindowOk -and $result.checks.identityDb -and $result.checks.workspacesDir)
} catch { $result.error = $_.Exception.Message } finally {
  Get-Process -Name FitnessAnalyzer -ErrorAction SilentlyContinue | Where-Object { $_.StartTime -ge (Get-Date).AddMinutes(-5) } | Stop-Process -Force -ErrorAction SilentlyContinue
  $report = Join-Path $Out ('rc2-portable-run-' + $stamp + '.json')
  $result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $report -Encoding UTF8
  Write-Host ('PORTABLE_REPORT=' + $report)
  Write-Host ('PORTABLE_PASS=' + $result.pass)
}
if (-not $result.pass) { exit 1 }