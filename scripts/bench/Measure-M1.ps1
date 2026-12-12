#requires -Version 5.1
<#
.SYNOPSIS
  FitnessAnalyzer 3.0 M1 性能基准（NFR-06）一键测量。
.DESCRIPTION
  用隔离数据目录与固定合成数据测量：
    1) 冷启动 / 热启动到主窗口可见（各 N 次，默认 5 次）；
    2) TrainingSessionStorage.saveSession（1 动作 30 组，默认 30 次）；
    3) 核心统计（500 session / 4500 组：TrendAnalyzer + SmartCoachService，默认 30 次）。
  输出 JSON 与 Markdown 到 target/bench/（target/ 不入库）。绝不读写 %APPDATA% 真实数据目录。
  不构建应用（不运行 mvn）：使用已存在的 target/FitnessAnalyzer-3.0.jar 或 target/classes。
.PARAMETER StartupRuns
  冷启动、热启动各测量次数，默认 5（任务最低要求 >=5）。
.PARAMETER WriteSamples
  saveSession 样本数，默认 30（最低 >=20）。
.PARAMETER StatSamples
  核心统计样本数，默认 30（最低 >=20）。
.PARAMETER AppArtifact
  auto | jar | classes：被测应用产物，auto 优先 target/FitnessAnalyzer-3.0.jar。
.PARAMETER FailOnThreshold
  任一已测量指标未达标时以退出码 1 结束（默认 0，只报告不失败）。
.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-M1.ps1
.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-M1.ps1 -StartupRuns 20
#>
[CmdletBinding()]
param(
    [int]$StartupRuns = 5,
    [int]$WarmupRuns = 1,
    [int]$WriteSamples = 30,
    [int]$WriteWarmup = 3,
    [int]$WriteSetsPerSession = 30,
    [int]$StatSamples = 30,
    [int]$StatWarmup = 3,
    [int]$StatSessions = 500,
    [int]$StatSetsPerSession = 9,
    [int]$SeedSessions = 500,
    [int]$SeedSetsPerSession = 9,
    [ValidateSet('auto', 'jar', 'classes')]
    [string]$AppArtifact = 'auto',
    [int]$StartupTimeoutSec = 60,
    [string]$OutDir = '',
    [switch]$SkipStartup,
    [switch]$SkipWrite,
    [switch]$SkipStats,
    [switch]$SkipSeed,
    [switch]$FailOnThreshold
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

# ---------------------------------------------------------------------------
# 0. 路径与常量
# ---------------------------------------------------------------------------
$script:RepoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..')).Path
if (-not (Test-Path -LiteralPath (Join-Path $script:RepoRoot 'pom.xml'))) {
    throw "无法定位仓库根目录（pom.xml 不存在）：$script:RepoRoot"
}
$script:BenchDir = if ([string]::IsNullOrWhiteSpace($OutDir)) { Join-Path $script:RepoRoot 'target\bench' } else { [System.IO.Path]::GetFullPath($OutDir) }
$script:RepoNorm = $script:RepoRoot.Replace('\', '/')
$script:BenchNorm = $script:BenchDir.Replace('\', '/')
if (-not $script:BenchNorm.StartsWith($script:RepoNorm, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "输出目录必须位于仓库内（避免写入仓库外）：$script:BenchDir"
}
$script:TmpDir = Join-Path $script:BenchDir 'tmp'
$script:ClassesDir = Join-Path $script:BenchDir 'classes'
$script:CwdDir = Join-Path $script:BenchDir 'cwd'
$script:DataRoot = Join-Path $script:BenchDir 'data'
$script:LogDir = Join-Path $script:BenchDir 'logs'
$script:ProbeSource = Join-Path $PSScriptRoot 'BenchProbe.java'
$script:PollIntervalMs = 20

$script:Thresholds = [ordered]@{
    coldStartP95Ms    = 3000
    navigationP95Ms   = 300
    saveSessionP95Ms  = 150
    statisticsP95Ms   = 500
}

function Write-Step {
    param([string]$Message)
    Write-Host ''
    Write-Host ('==> ' + $Message)
}

function ConvertTo-ArgToken {
    param([string]$Token)
    if ([string]::IsNullOrEmpty($Token)) { return '""' }
    if ($Token -match '[\s"]') {
        return '"' + ($Token -replace '"', '\"') + '"'
    }
    return $Token
}

function Invoke-ProcessCapture {
    param(
        [string]$FilePath,
        [string[]]$ArgumentList,
        [string]$WorkingDirectory,
        [int]$TimeoutMs = 600000
    )
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $FilePath
    $psi.Arguments = (($ArgumentList | ForEach-Object { ConvertTo-ArgToken $_ }) -join ' ')
    $psi.WorkingDirectory = $WorkingDirectory
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
    $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
    $p = New-Object System.Diagnostics.Process
    $p.StartInfo = $psi
    $null = $p.Start()
    $outTask = $p.StandardOutput.ReadToEndAsync()
    $errTask = $p.StandardError.ReadToEndAsync()
    $finished = $p.WaitForExit($TimeoutMs)
    if (-not $finished) {
        try { $p.Kill() } catch { }
        throw ("进程超时（{0}s）：{1} {2}" -f [int]($TimeoutMs / 1000), $FilePath, ($ArgumentList -join ' '))
    }
    return [pscustomobject]@{
        ExitCode = $p.ExitCode
        StdOut   = $outTask.Result
        StdErr   = $errTask.Result
    }
}

function Write-Utf8File {
    param([string]$Path, [string]$Text)
    $dir = [System.IO.Path]::GetDirectoryName($Path)
    if (-not (Test-Path -LiteralPath $dir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    [System.IO.File]::WriteAllText($Path, $Text, [System.Text.UTF8Encoding]::new($false))
}

function Get-Percentile {
    param([double[]]$Sorted, [double]$P)
    $count = $Sorted.Count
    if ($count -eq 0) { return $null }
    if ($count -eq 1) { return $Sorted[0] }
    $rank = ($count - 1) * $P
    $lo = [int][math]::Floor($rank)
    $hi = [int][math]::Ceiling($rank)
    if ($lo -eq $hi) { return $Sorted[$lo] }
    $frac = $rank - $lo
    return $Sorted[$lo] + ($Sorted[$hi] - $Sorted[$lo]) * $frac
}

function Measure-Samples {
    param([double[]]$Samples)
    if ($null -eq $Samples -or $Samples.Count -eq 0) { throw '样本为空，无法统计' }
    $list = New-Object System.Collections.Generic.List[double]
    foreach ($v in $Samples) { $list.Add([double]$v) }
    $sorted = $list.ToArray()
    [System.Array]::Sort($sorted)
    $p50 = Get-Percentile -Sorted $sorted -P 0.50
    $p95 = Get-Percentile -Sorted $sorted -P 0.95
    $sum = 0.0
    foreach ($v in $sorted) { $sum += $v }
    return [pscustomobject]@{
        n         = $sorted.Count
        samplesMs = @($Samples | ForEach-Object { [math]::Round([double]$_, 3) })
        p50Ms     = [math]::Round($p50, 3)
        p95Ms     = [math]::Round($p95, 3)
        minMs     = [math]::Round($sorted[0], 3)
        maxMs     = [math]::Round($sorted[$sorted.Count - 1], 3)
        meanMs    = [math]::Round($sum / $sorted.Count, 3)
    }
}

function Format-Ms {
    param($Value)
    if ($null -eq $Value) { return '-' }
    return ([double]$Value).ToString('0.0', [System.Globalization.CultureInfo]::InvariantCulture)
}

function Format-Num {
    param($Value)
    if ($null -eq $Value) { return '-' }
    return ([double]$Value).ToString('0.00', [System.Globalization.CultureInfo]::InvariantCulture)
}

function Format-MetricN {
    param($Measurement)
    if ($null -eq $Measurement -or $Measurement.status -eq 'skipped') { return '-' }
    return [string]$Measurement.n
}

function Get-PassLabel {
    param($Measurement)
    if ($null -eq $Measurement -or $Measurement.status -eq 'skipped') { return '跳过' }
    if ($Measurement.pass -eq $true) { return '通过' }
    if ($null -ne $Measurement.sampleSizeOk -and $Measurement.sampleSizeOk -eq $false) { return '样本不足' }
    return '未达标'
}

# ---------------------------------------------------------------------------
# 1. Windows 窗口探测（user32 EnumWindows）
# ---------------------------------------------------------------------------
function Initialize-WindowProbe {
    if ('FitnessAnalyzerBenchWindow' -as [type]) { return }
    $source = @'
using System;
using System.Text;
using System.Runtime.InteropServices;
using System.Collections.Generic;
public static class FitnessAnalyzerBenchWindow {
    private delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);
    [DllImport("user32.dll")] private static extern bool EnumWindows(EnumWindowsProc cb, IntPtr lParam);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowTextLength(IntPtr hWnd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int max);
    public static string[] VisibleTitles(uint targetPid) {
        List<string> titles = new List<string>();
        EnumWindows(delegate(IntPtr hWnd, IntPtr lParam) {
            uint pid;
            GetWindowThreadProcessId(hWnd, out pid);
            if (pid == targetPid && IsWindowVisible(hWnd)) {
                int len = GetWindowTextLength(hWnd);
                if (len > 0) {
                    StringBuilder sb = new StringBuilder(len + 1);
                    GetWindowText(hWnd, sb, sb.Capacity);
                    titles.Add(sb.ToString());
                }
            }
            return true;
        }, IntPtr.Zero);
        return titles.ToArray();
    }
}
'@
    Add-Type -TypeDefinition $source -ErrorAction Stop
}

function Get-VisibleWindowTitles {
    param([int]$ProcessId)
    return @([FitnessAnalyzerBenchWindow]::VisibleTitles([uint32]$ProcessId))
}

# ---------------------------------------------------------------------------
# 2. 环境与产物信息
# ---------------------------------------------------------------------------
function Get-MachineInfo {
    $info = [ordered]@{}
    $osCaption = ''
    $osVersion = ''
    $osBuild = ''
    $osArch = ''
    try {
        $os = Get-CimInstance -ClassName Win32_OperatingSystem -ErrorAction Stop
        $osCaption = [string]$os.Caption
        $osVersion = [string]$os.Version
        $osBuild = [string]$os.BuildNumber
        $osArch = [string]$os.OSArchitecture
    } catch {
        $osCaption = [System.Environment]::OSVersion.VersionString
        $osVersion = [System.Environment]::OSVersion.Version.ToString()
    }
    $cpuName = ''
    $cores = $null
    $logical = $null
    $cpuClock = $null
    $cpuLoad = $null
    try {
        $cpu = Get-CimInstance -ClassName Win32_Processor -ErrorAction Stop | Select-Object -First 1
        $cpuName = ([string]$cpu.Name).Trim()
        $cores = [int]$cpu.NumberOfCores
        $logical = [int]$cpu.NumberOfLogicalProcessors
        $cpuClock = [int]$cpu.MaxClockSpeed
        $cpuLoad = [int]$cpu.LoadPercentage
    } catch { }
    $manufacturer = ''
    $model = ''
    $ramBytes = $null
    try {
        $cs = Get-CimInstance -ClassName Win32_ComputerSystem -ErrorAction Stop
        $manufacturer = [string]$cs.Manufacturer
        $model = [string]$cs.Model
        $ramBytes = [int64]$cs.TotalPhysicalMemory
    } catch { }
    $disk = [ordered]@{}
    try {
        $driveLetter = $script:RepoRoot.Substring(0, 1)
        $logicalDisk = Get-CimInstance -ClassName Win32_LogicalDisk -Filter ("DeviceID='" + $driveLetter + ":'") -ErrorAction Stop
        if ($null -ne $logicalDisk) {
            $disk['volume'] = [string]$logicalDisk.DeviceID
            $disk['sizeBytes'] = [int64]$logicalDisk.Size
            $disk['freeBytes'] = [int64]$logicalDisk.FreeSpace
            $disk['mediaType'] = [int]$logicalDisk.MediaType
        }
    } catch { }
    try {
        $physical = Get-PhysicalDisk -ErrorAction Stop | Select-Object -First 1
        if ($null -ne $physical) {
            $disk['model'] = [string]$physical.FriendlyName
            $disk['media'] = [string]$physical.MediaType
        }
    } catch { }
    $info['osCaption'] = $osCaption
    $info['osVersion'] = $osVersion
    $info['osBuild'] = $osBuild
    $info['osArchitecture'] = $osArch
    $info['machineManufacturer'] = $manufacturer
    $info['machineModel'] = $model
    $info['cpu'] = $cpuName
    $info['cpuCores'] = $cores
    $info['cpuLogicalProcessors'] = $logical
    $info['cpuClockMHz'] = $cpuClock
    $info['cpuLoadPercent'] = $cpuLoad
    $info['ramBytes'] = $ramBytes
    if ($null -ne $ramBytes) {
        $info['ramGB'] = [math]::Round($ramBytes / 1GB, 2)
    }
    $info['disk'] = $disk
    $info['powershellVersion'] = $PSVersionTable.PSVersion.ToString()
    $info['timeZone'] = [System.TimeZoneInfo]::Local.Id
    return $info
}

function Get-ToolInfo {
    $javaExe = ''
    if ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
        $javaExe = Join-Path $env:JAVA_HOME 'bin\java.exe'
    } else {
        $cmd = Get-Command java.exe -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($null -ne $cmd) { $javaExe = $cmd.Source }
    }
    if ([string]::IsNullOrWhiteSpace($javaExe) -or -not (Test-Path -LiteralPath $javaExe)) {
        throw '未找到 java.exe：请设置 JAVA_HOME 或把 JDK 22 的 bin 加入 PATH'
    }
    $binDir = [System.IO.Path]::GetDirectoryName($javaExe)
    $javacExe = Join-Path $binDir 'javac.exe'
    if (-not (Test-Path -LiteralPath $javacExe)) { throw "未找到 javac.exe：$javacExe" }
    $javawExe = Join-Path $binDir 'javaw.exe'
    if (-not (Test-Path -LiteralPath $javawExe)) { $javawExe = $javaExe }
    $javaVersion = ''
    if ($env:JAVA_HOME) {
        $releaseFile = Join-Path $env:JAVA_HOME 'release'
        if (Test-Path -LiteralPath $releaseFile) {
            foreach ($line in (Get-Content -LiteralPath $releaseFile -Encoding UTF8)) {
                if ($line -match '^JAVA_VERSION="?([^"]+)"?') { $javaVersion = $Matches[1] }
            }
        }
    }
    if ([string]::IsNullOrWhiteSpace($javaVersion)) {
        $cap = Invoke-ProcessCapture -FilePath $javaExe -ArgumentList @('-version') -WorkingDirectory $script:RepoRoot -TimeoutMs 60000
        $text = $cap.StdOut + $cap.StdErr
        if ($text -match 'version "([^"]+)"') { $javaVersion = $Matches[1] }
    }
    $capJavac = Invoke-ProcessCapture -FilePath $javacExe -ArgumentList @('-version') -WorkingDirectory $script:RepoRoot -TimeoutMs 60000
    $javacVersion = ($capJavac.StdOut + $capJavac.StdErr).Trim()
    $major = 0
    if ($javaVersion -match '^([0-9]+)') { $major = [int]$Matches[1] }
    if ($major -gt 0 -and $major -lt 22) {
        throw ("需要 JDK 22+（被测 Fat JAR 以 Java 22 编译），当前 java 版本：{0}" -f $javaVersion)
    }
    $maven = [ordered]@{ found = $false; invoked = $false }
    $mvnCmd = Get-Command mvn.cmd -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -eq $mvnCmd) { $mvnCmd = Get-Command mvn -ErrorAction SilentlyContinue | Select-Object -First 1 }
    if ($null -ne $mvnCmd) {
        $maven['found'] = $true
        $maven['path'] = $mvnCmd.Source
        try {
            $mvnHome = [System.IO.Path]::GetDirectoryName([System.IO.Path]::GetDirectoryName($mvnCmd.Source))
            $coreJar = Get-ChildItem -LiteralPath (Join-Path $mvnHome 'lib') -Filter 'maven-core-*.jar' -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($null -ne $coreJar) {
                $maven['version'] = ($coreJar.BaseName -replace '^maven-core-', '')
            }
        } catch { }
        $maven['note'] = '未运行 mvn（基准脚本只用 javac 编译探针，不构建应用）'
    }
    return [pscustomobject]@{
        javaExe      = $javaExe
        javacExe     = $javacExe
        javawExe     = $javawExe
        javaVersion  = $javaVersion
        javacVersion = $javacVersion
        maven        = $maven
    }
}

function Get-ArtifactInfo {
    param([string]$Kind)
    $jarPath = Join-Path $script:RepoRoot 'target\FitnessAnalyzer-3.0.jar'
    $classesPath = Join-Path $script:RepoRoot 'target\classes'
    $sqliteJars = @(Get-ChildItem -LiteralPath (Join-Path $script:RepoRoot 'lib') -Filter 'sqlite-jdbc-*.jar' -ErrorAction SilentlyContinue)
    $sqliteJar = $null
    if ($sqliteJars.Count -gt 0) { $sqliteJar = $sqliteJars[0].FullName }
    if ($Kind -eq 'auto') {
        if (Test-Path -LiteralPath $jarPath) { $Kind = 'jar' }
        elseif (Test-Path -LiteralPath (Join-Path $classesPath 'app\MainApp.class')) { $Kind = 'classes' }
        else { throw '找不到可执行应用产物：请先手动运行 mvn clean package（本脚本不运行 mvn），或改用 -AppArtifact classes' }
    }
    if ($Kind -eq 'jar') {
        if (-not (Test-Path -LiteralPath $jarPath)) { throw "找不到 Fat JAR：$jarPath" }
        $hash = (Get-FileHash -LiteralPath $jarPath -Algorithm SHA256).Hash.ToLowerInvariant()
        $item = Get-Item -LiteralPath $jarPath
        return [pscustomobject]@{
            kind         = 'jar'
            primaryPath  = $jarPath
            sizeBytes    = $item.Length
            lastWrite    = $item.LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss')
            sha256       = $hash
            classpath    = $jarPath
        }
    }
    if (-not (Test-Path -LiteralPath (Join-Path $classesPath 'app\MainApp.class'))) {
        throw "找不到编译产物：$classesPath\app\MainApp.class"
    }
    if ($null -eq $sqliteJar) { throw '找不到 lib\sqlite-jdbc-*.jar（classes 模式需要它）' }
    $newest = Get-ChildItem -LiteralPath $classesPath -Recurse -Filter '*.class' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    return [pscustomobject]@{
        kind         = 'classes'
        primaryPath  = $classesPath
        sizeBytes    = $null
        lastWrite    = if ($null -ne $newest) { $newest.LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss') } else { '' }
        sha256       = $null
        classpath    = $classesPath + ';' + $sqliteJar
    }
}

function Get-ExpectedWindowTitle {
    param([string]$Kind, [string]$ArtifactPath)
    $propertiesText = ''
    try {
        if ($Kind -eq 'jar') {
            Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction Stop
            $zip = [System.IO.Compression.ZipFile]::OpenRead($ArtifactPath)
            try {
                $entry = $zip.GetEntry('messages_zh_CN.properties')
                if ($null -ne $entry) {
                    $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
                    try { $propertiesText = $reader.ReadToEnd() } finally { $reader.Dispose() }
                }
            } finally {
                $zip.Dispose()
            }
        } else {
            $file = Join-Path $ArtifactPath 'messages_zh_CN.properties'
            if (Test-Path -LiteralPath $file) {
                $propertiesText = Get-Content -LiteralPath $file -Raw -Encoding UTF8
            }
        }
    } catch {
        $propertiesText = ''
    }
    if ([string]::IsNullOrWhiteSpace($propertiesText)) {
        $fallback = Join-Path $script:RepoRoot 'src\messages_zh_CN.properties'
        if (Test-Path -LiteralPath $fallback) {
            $propertiesText = Get-Content -LiteralPath $fallback -Raw -Encoding UTF8
        }
    }
    foreach ($line in ($propertiesText -split '\r?\n')) {
        if ($line -match '^app\.title\.full=(.*)$') {
            return $Matches[1].Trim()
        }
    }
    throw '无法从 messages_zh_CN.properties 读取 app.title.full，无法校验窗口标题'
}

function Get-GitInfo {
    $git = Get-Command git -ErrorAction SilentlyContinue | Select-Object -First 1
    $info = [ordered]@{ available = $false }
    if ($null -eq $git) { return $info }
    $info['available'] = $true
    $cap = Invoke-ProcessCapture -FilePath $git.Source -ArgumentList @('-C', $script:RepoRoot, 'rev-parse', '--short', 'HEAD') -WorkingDirectory $script:RepoRoot -TimeoutMs 60000
    if ($cap.ExitCode -eq 0) { $info['commit'] = $cap.StdOut.Trim() }
    $cap = Invoke-ProcessCapture -FilePath $git.Source -ArgumentList @('-C', $script:RepoRoot, 'rev-parse', '--abbrev-ref', 'HEAD') -WorkingDirectory $script:RepoRoot -TimeoutMs 60000
    if ($cap.ExitCode -eq 0) { $info['branch'] = $cap.StdOut.Trim() }
    $cap = Invoke-ProcessCapture -FilePath $git.Source -ArgumentList @('-C', $script:RepoRoot, 'status', '--porcelain') -WorkingDirectory $script:RepoRoot -TimeoutMs 60000
    if ($cap.ExitCode -eq 0) {
        $lines = @($cap.StdOut -split '\r?\n' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
        $info['dirtyFileCount'] = $lines.Count
        $info['dirty'] = ($lines.Count -gt 0)
    }
    return $info
}

# ---------------------------------------------------------------------------
# 3. 隔离数据目录
# ---------------------------------------------------------------------------
function Set-BenchPrefs {
    param([string]$DataDir)
    if (-not (Test-Path -LiteralPath $DataDir)) {
        New-Item -ItemType Directory -Force -Path $DataDir | Out-Null
    }
    $prefs = 'welcome.show=false' + [System.Environment]::NewLine + 'setup.completed=true' + [System.Environment]::NewLine
    [System.IO.File]::WriteAllText((Join-Path $DataDir 'app_prefs.properties'), $prefs, [System.Text.UTF8Encoding]::new($false))
}

function Assert-IsolatedDataDir {
    param([string]$DataDir, [string]$LogPath)
    $dbPath = Join-Path $DataDir 'fitness_analyzer.db'
    if (-not (Test-Path -LiteralPath $dbPath)) {
        throw ("隔离校验失败：未在指定目录生成数据库（可能回退到其他目录）：{0}" -f $dbPath)
    }
    if (-not (Test-Path -LiteralPath $LogPath)) {
        throw ("隔离校验失败：缺少 app.log：{0}" -f $LogPath)
    }
    $logText = Get-Content -LiteralPath $LogPath -Raw -Encoding UTF8
    $normalizedLog = $logText.Replace('\', '/')
    $normalizedData = $DataDir.Replace('\', '/')
    if ($normalizedLog.IndexOf($normalizedData, [System.StringComparison]::OrdinalIgnoreCase) -lt 0) {
        throw ("隔离校验失败：app.log 未记录隔离数据目录 {0}" -f $DataDir)
    }
    if ($normalizedLog -match 'AppData/Roaming') {
        throw '隔离校验失败：日志出现真实 %APPDATA% 路径，停止测量'
    }
}

function Remove-BenchDirSafe {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) { return }
    for ($i = 0; $i -lt 5; $i++) {
        try {
            Remove-Item -LiteralPath $Path -Recurse -Force -ErrorAction Stop
            return
        } catch {
            Start-Sleep -Milliseconds 200
        }
    }
    Write-Warning ("无法删除目录（忽略）：{0}" -f $Path)
}

# ---------------------------------------------------------------------------
# 4. 探针调用
# ---------------------------------------------------------------------------
function Get-ProbeJson {
    param([string]$StdOut, [string]$Context)
    foreach ($line in ($StdOut -split '\r?\n')) {
        if ($line.StartsWith('PROBE_JSON ')) {
            return ($line.Substring(11) | ConvertFrom-Json)
        }
    }
    throw ("探针未输出 PROBE_JSON（{0}）" -f $Context)
}

function Invoke-Probe {
    param([string]$DataDir, [string[]]$ProbeArgs)
    $argList = @(
        '--module-path', $script:JfxLib,
        '--add-modules', 'javafx.base',
        '-Dfile.encoding=UTF-8',
        '-Dstdout.encoding=UTF-8',
        '-Dstderr.encoding=UTF-8',
        ('-Dfitnessanalyzer.dataDir=' + $DataDir),
        ('-Djava.io.tmpdir=' + $script:TmpDir),
        '-cp', $script:ProbeClasspath,
        'BenchProbe'
    ) + $ProbeArgs
    $cap = Invoke-ProcessCapture -FilePath $script:JavaExe -ArgumentList $argList -WorkingDirectory $script:CwdDir -TimeoutMs 900000
    if ($cap.ExitCode -ne 0) {
        throw ("探针执行失败（exit {0}，模式 {1}）：{2}" -f $cap.ExitCode, ($ProbeArgs -join ' '), $cap.StdErr)
    }
    return Get-ProbeJson -StdOut $cap.StdOut -Context ($ProbeArgs -join ' ')
}

# ---------------------------------------------------------------------------
# 5. 启动测量
# ---------------------------------------------------------------------------
function Invoke-AppStartupSample {
    param([string]$DataDir, [string]$Label)
    if (-not (Test-Path -LiteralPath $DataDir)) {
        New-Item -ItemType Directory -Force -Path $DataDir | Out-Null
    }
    Set-BenchPrefs -DataDir $DataDir

    $argList = @(
        '--module-path', $script:JfxLib,
        '--add-modules', $script:JfxModules,
        '-Dfile.encoding=UTF-8',
        '-Dstdout.encoding=UTF-8',
        '-Dstderr.encoding=UTF-8',
        ('-Dfitnessanalyzer.dataDir=' + $DataDir),
        ('-Djava.io.tmpdir=' + $script:TmpDir),
        '-cp', $script:LaunchClasspath,
        'app.MainApp'
    )
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $script:JavawExe
    $psi.Arguments = (($argList | ForEach-Object { ConvertTo-ArgToken $_ }) -join ' ')
    $psi.WorkingDirectory = $script:CwdDir
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.EnvironmentVariables['TEMP'] = $script:TmpDir
    $psi.EnvironmentVariables['TMP'] = $script:TmpDir
    $psi.EnvironmentVariables['FITNESSANALYZER_DATA_DIR'] = $DataDir

    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $psi
    $logPath = Join-Path $DataDir 'logs\app.log'
    $titles = @()
    $started = $false
    try {
        $started = $process.Start()
        if (-not $started) { throw '无法启动 FitnessAnalyzer 进程' }
        $deadline = [DateTime]::UtcNow.AddSeconds($StartupTimeoutSec)
        while ([DateTime]::UtcNow -lt $deadline) {
            if ($process.HasExited) { break }
            $titles = Get-VisibleWindowTitles -ProcessId $process.Id
            if ($titles -contains $script:ExpectedWindowTitle) { break }
            Start-Sleep -Milliseconds $script:PollIntervalMs
        }
        $sw.Stop()
        $elapsedMs = $sw.Elapsed.TotalMilliseconds
        $exitedEarly = $process.HasExited
        $windowFound = ($titles -contains $script:ExpectedWindowTitle)
        if (-not $exitedEarly) {
            try { Stop-Process -Id $process.Id -Force -ErrorAction Stop } catch { }
            try { $null = $process.WaitForExit(5000) } catch { }
        }
        Assert-IsolatedDataDir -DataDir $DataDir -LogPath $logPath
        if (-not $windowFound) {
            $tail = ''
            if (Test-Path -LiteralPath $logPath) {
                $tail = (Get-Content -LiteralPath $logPath -Tail 20 -Encoding UTF8) -join [System.Environment]::NewLine
            }
            throw ("未在 {0}s 内检测到主窗口（进程提前退出={1}，已见窗口=[{2}]）。app.log 尾部：{3}{4}" -f $StartupTimeoutSec, $exitedEarly, ($titles -join ' | '), [System.Environment]::NewLine, $tail)
        }
        return [pscustomobject]@{
            label        = $Label
            dataDir      = $DataDir
            elapsedMs    = [math]::Round($elapsedMs, 3)
            windowTitles = @($titles)
            logPath      = $logPath
        }
    } finally {
        if ($started -and $null -ne $process -and -not $process.HasExited) {
            try { Stop-Process -Id $process.Id -Force -ErrorAction Stop } catch { }
            try { $null = $process.WaitForExit(5000) } catch { }
        }
        $sw.Stop()
    }
}

# ---------------------------------------------------------------------------
# 6. Markdown 渲染
# ---------------------------------------------------------------------------
function New-MarkdownReport {
    param($Result)
    $lines = New-Object System.Collections.Generic.List[string]
    $fence = [string][char]96 + [string][char]96 + [string][char]96
    $lines.Add('# FitnessAnalyzer 3.0 · M1 性能基准（NFR-06）')
    $lines.Add('')
    $lines.Add('> 生成时间：' + $Result.generatedAt + ' · 构建 commit：' + $Result.repo.commit + ' · 被测产物：' + $Result.artifact.kind + ' ' + $Result.artifact.primaryPath)
    $lines.Add('')
    $lines.Add('## 1. 结论摘要')
    $lines.Add('')
    $lines.Add('| 指标 | n | P50 | P95 | min / max | 目标（P95） | 判定 |')
    $lines.Add('|---|---|---|---|---|---|---|')
    $cold = $Result.measurements.coldStart
    if ($null -ne $cold -and $cold.status -ne 'skipped') {
        $lines.Add('| 冷启动（全新数据目录到主窗口可见） | ' + $cold.n + ' | ' + (Format-Ms $cold.p50Ms) + ' ms | ' + (Format-Ms $cold.p95Ms) + ' ms | ' + (Format-Ms $cold.minMs) + ' / ' + (Format-Ms $cold.maxMs) + ' ms | <= 3000 ms | ' + (Get-PassLabel $cold) + ' |')
    } else {
        $lines.Add('| 冷启动（全新数据目录到主窗口可见） | - | - | - | - | <= 3000 ms | 跳过 |')
    }
    $hot = $Result.measurements.hotStart
    if ($null -ne $hot -and $hot.status -ne 'skipped') {
        $lines.Add('| 热启动（已有合成库到主窗口可见） | ' + $hot.n + ' | ' + (Format-Ms $hot.p50Ms) + ' ms | ' + (Format-Ms $hot.p95Ms) + ' ms | ' + (Format-Ms $hot.minMs) + ' / ' + (Format-Ms $hot.maxMs) + ' ms | 无单独目标（记录） | 记录 |')
    } else {
        $lines.Add('| 热启动（已有合成库到主窗口可见） | - | - | - | - | 记录 | 跳过 |')
    }
    $save = $Result.measurements.saveSession
    if ($null -ne $save -and $save.status -ne 'skipped') {
        $lines.Add('| saveSession（1 动作 30 组，单事务） | ' + $save.n + ' | ' + (Format-Ms $save.p50Ms) + ' ms | ' + (Format-Ms $save.p95Ms) + ' ms | ' + (Format-Ms $save.minMs) + ' / ' + (Format-Ms $save.maxMs) + ' ms | <= 150 ms | ' + (Get-PassLabel $save) + ' |')
    } else {
        $lines.Add('| saveSession（1 动作 30 组，单事务） | - | - | - | - | <= 150 ms | 跳过 |')
    }
    $stat = $Result.measurements.statistics
    if ($null -ne $stat -and $stat.status -ne 'skipped') {
        $lines.Add('| 核心统计（500 session / 4500 组） | ' + $stat.n + ' | ' + (Format-Ms $stat.p50Ms) + ' ms | ' + (Format-Ms $stat.p95Ms) + ' ms | ' + (Format-Ms $stat.minMs) + ' / ' + (Format-Ms $stat.maxMs) + ' ms | <= 500 ms | ' + (Get-PassLabel $stat) + ' |')
    } else {
        $lines.Add('| 核心统计（500 session / 4500 组） | - | - | - | - | <= 500 ms | 跳过 |')
    }
    $lines.Add('| 导航切换（缓存页切换） | - | - | - | - | <= 300 ms | 未测量（需 UI 自动化） |')
    $lines.Add('')
    $measuredBad = @()
    foreach ($name in @('coldStart', 'saveSession', 'statistics')) {
        $m = $Result.measurements[$name]
        if ($null -ne $m -and $m.status -ne 'skipped' -and $m.pass -eq $false) { $measuredBad += $name }
    }
    if ($measuredBad.Count -eq 0) {
        $lines.Add('**已测量指标结论：全部达标或仅记录。**（导航未测量，见第 4 节）')
    } else {
        $lines.Add(('**已测量指标结论：未达标项 = ' + ($measuredBad -join ', ') + '。**'))
    }
    $lines.Add('')
    $lines.Add('## 2. 环境与产物')
    $lines.Add('')
    $lines.Add('| 项 | 值 |')
    $lines.Add('|---|---|')
    $lines.Add('| OS | ' + $Result.machine.osCaption + ' ' + $Result.machine.osVersion + ' (build ' + $Result.machine.osBuild + ') |')
    $lines.Add('| 机型 | ' + $Result.machine.machineManufacturer + ' ' + $Result.machine.machineModel + ' |')
    $lines.Add('| CPU | ' + $Result.machine.cpu + '（' + $Result.machine.cpuCores + ' 核 / ' + $Result.machine.cpuLogicalProcessors + ' 线程） |')
    $lines.Add('| 内存 | ' + (Format-Num $Result.machine.ramGB) + ' GB |')
    $lines.Add('| CPU 负载（测量开始时单次采样） | ' + $Result.machine.cpuLoadPercent + ' %（受其他进程影响，仅供解读参考） |')
    if ($null -ne $Result.machine.disk -and $Result.machine.disk.Contains('model')) {
        $lines.Add('| 磁盘 | ' + $Result.machine.disk['model'] + '（' + $Result.machine.disk['media'] + '） |')
    }
    $lines.Add('| JDK | ' + $Result.machine.jdk.javaVersion + '（' + $Result.machine.jdk.javaExe + '） |')
    $lines.Add('| javac | ' + $Result.machine.jdk.javacVersion + ' |')
    if ($Result.machine.maven.found) {
        $lines.Add('| Maven | ' + $Result.machine.maven.version + '（仅检测，未运行 mvn） |')
    } else {
        $lines.Add('| Maven | 未找到 |')
    }
    $lines.Add('| JavaFX SDK | ' + $Result.artifact.javafxPath + ' |')
    $lines.Add('| 被测应用产物 | ' + $Result.artifact.kind + '：' + $Result.artifact.primaryPath + '（修改时间 ' + $Result.artifact.lastWrite + '） |')
    if ($null -ne $Result.artifact.sha256) {
        $lines.Add('| 产物 SHA-256 | ' + $Result.artifact.sha256 + ' |')
    }
    $lines.Add('| 探针源码 | ' + $Result.probe.sourcePath + ' |')
    $lines.Add('')
    $lines.Add('## 3. 测量口径')
    $lines.Add('')
    $lines.Add('- 百分位：线性插值（R-7 / Excel PERCENTILE.INC）；n 较小时 P95 接近最大值。')
    $lines.Add('- 冷启动：每次使用全新隔离数据目录（无 SQLite 数据库，预置 welcome.show=false / setup.completed=true 跳过欢迎页），从进程启动到轮询检测到主窗口可见（轮询 ' + $script:PollIntervalMs + ' ms），检测到后立即强制结束进程；共 ' + $Result.config.startupRuns + ' 次，另有 ' + $Result.config.warmupRuns + ' 次预热不计入。')
    $lines.Add('- 热启动：使用 seed 生成的固定合成库（' + $Result.config.seedSessions + ' session / ' + ($Result.config.seedSessions * $Result.config.seedSetsPerSession) + ' 组），同一数据目录重复启动；窗口检测方式同冷启动。')
    $lines.Add('- saveSession：独立 JVM 探针直接调用 TrainingSessionStorage.saveSession，每个样本写入 1 个动作 x ' + $Result.config.writeSetsPerSession + ' 组（单事务），样本之间日期不同、不覆盖旧数据；写入后校验库内行数与回读字段；' + $Result.config.writeSamples + ' 个样本，' + $Result.config.writeWarmup + ' 次预热不计入。')
    $lines.Add('- 核心统计：探针在内存构造 500 session x 9 组 = 4500 组的固定数据集，每样本执行 TrendAnalyzer.e1rmTrends + TrendAnalyzer.toMarkdown + SmartCoachService.generateWeeklySummary（与 test/service/PerformanceSmokeTest 同口径）；' + $Result.config.statSamples + ' 个样本，' + $Result.config.statWarmup + ' 次预热不计入。')
    $lines.Add('- 隔离保证：所有进程显式传入 -Dfitnessanalyzer.dataDir=<target/bench/data/...>、-Djava.io.tmpdir=<target/bench/tmp>，并以环境变量 FITNESSANALYZER_DATA_DIR 双保险；工作目录为空的 target/bench/cwd，避免仓库根目录旧数据文件被迁移；每次启动后校验 app.log 记录的数据目录在 target/bench 内。')
    $lines.Add('- 被测产物为脚本运行前已存在的构建产物；脚本不运行 mvn、不重新构建，产物与 src 的对应关系以 commit/文件时间/SHA-256 记录为准。')
    $lines.Add('')
    $lines.Add('## 4. 未测量 / 限制（诚实项）')
    $lines.Add('')
    $lines.Add('- **导航切换 P50/P95（目标 <=300ms）未测量**：需要 UI 自动化（TestFX 等）或人工计时，本脚本不做界面点击；JSON 中 navigation.status = unmeasured。')
    $lines.Add('- 30 组现场训练「不阻塞」、连续点击不重复组：需要 UI 自动化/人工流程记录，未测量。')
    $lines.Add('- 长历史（1000+ session / 10000+ 组）分页与后台聚合：未压测。')
    $lines.Add('- AI 首 token/取消：需要真实模型 Key，未测量。')
    $lines.Add('- 启动测量包含 PowerShell 拉起进程与 20ms 轮询检测开销，数值略高于纯 JVM 内部计时。')
    $lines.Add('- 冷启动为「冷数据目录 + 已预热系统文件缓存」，不是断电级冷启动；每轮新建数据目录保证无数据库/无偏好残留。')
    $lines.Add('- P95 在 n=' + $Result.config.startupRuns + ' 的启动样本上为插值近似，正式 NFR 验收建议 -StartupRuns 20。')
    $lines.Add('- 测量时若机器上仍有其他开发/代理/浏览器进程在跑（见 repo.dirtyFileCount、machine.cpuLoadPercent），启动 P95 会偏高；正式验收请在空闲机器上复跑。')
    $lines.Add('')
    $lines.Add('## 5. 复跑')
    $lines.Add('')
    $lines.Add($fence + 'powershell')
    $lines.Add('powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-M1.ps1')
    $lines.Add('# 正式 NFR-06 验收（>=20 次启动样本）')
    $lines.Add('powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-M1.ps1 -StartupRuns 20')
    $lines.Add($fence)
    $lines.Add('')
    $lines.Add('产物：' + $Result.outputs.jsonPath + '、' + $Result.outputs.markdownPath + '；原始样本见 JSON 的 samplesMs 字段。')
    $lines.Add('')
    return ($lines -join [System.Environment]::NewLine)
}

# ---------------------------------------------------------------------------
# 7. 主流程
# ---------------------------------------------------------------------------
$startedAt = Get-Date
Write-Step ('FitnessAnalyzer M1 基准开始：' + $startedAt.ToString('yyyy-MM-dd HH:mm:ss'))

Write-Step '准备目录与工具'
foreach ($dir in @($script:BenchDir, $script:TmpDir, $script:ClassesDir, $script:CwdDir, $script:DataRoot, $script:LogDir)) {
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
}
Remove-BenchDirSafe -Path (Join-Path $script:DataRoot 'hot')
Remove-BenchDirSafe -Path (Join-Path $script:DataRoot 'write')
Remove-BenchDirSafe -Path (Join-Path $script:DataRoot 'stats')
Remove-BenchDirSafe -Path (Join-Path $script:DataRoot 'warmup-cold')
Get-ChildItem -LiteralPath $script:DataRoot -Directory -Filter 'cold-*' -ErrorAction SilentlyContinue | ForEach-Object { Remove-BenchDirSafe -Path $_.FullName }

$toolInfo = Get-ToolInfo
$script:JavaExe = $toolInfo.javaExe
$script:JavacExe = $toolInfo.javacExe
$script:JavawExe = $toolInfo.javawExe
$script:JfxLib = Join-Path $script:RepoRoot 'lib\javafx-sdk-21\lib'
$script:JfxModules = 'javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base'
if (-not (Test-Path -LiteralPath (Join-Path $script:JfxLib 'javafx.controls.jar'))) {
    throw ("找不到 JavaFX SDK：{0}\javafx.controls.jar" -f $script:JfxLib)
}
if (-not (Test-Path -LiteralPath $script:ProbeSource)) {
    throw ("找不到探针源码：{0}" -f $script:ProbeSource)
}
$artifact = Get-ArtifactInfo -Kind $AppArtifact
$script:LaunchClasspath = $artifact.classpath
$script:ProbeClasspath = $script:ClassesDir + ';' + $artifact.classpath
$script:ExpectedWindowTitle = Get-ExpectedWindowTitle -Kind $artifact.kind -ArtifactPath $artifact.primaryPath
Initialize-WindowProbe

$machineInfo = Get-MachineInfo
$gitInfo = Get-GitInfo
Write-Host ('JDK: ' + $toolInfo.javaVersion + ' | 被测产物: ' + $artifact.kind + ' | 期望窗口标题: ' + $script:ExpectedWindowTitle)

Write-Step '编译基准探针（javac，不运行 mvn）'
$probeCompileSw = [System.Diagnostics.Stopwatch]::StartNew()
$compileCap = Invoke-ProcessCapture -FilePath $script:JavacExe -ArgumentList @('-encoding', 'UTF-8', '-cp', $artifact.classpath, '-d', $script:ClassesDir, $script:ProbeSource) -WorkingDirectory $script:RepoRoot -TimeoutMs 300000
$probeCompileSw.Stop()
if ($compileCap.ExitCode -ne 0) {
    throw ("探针编译失败（exit {0}）：{1}{2}" -f $compileCap.ExitCode, [System.Environment]::NewLine, $compileCap.StdErr)
}
Write-Host ('探针编译完成：' + $probeCompileSw.ElapsedMilliseconds + ' ms')

$seedInfo = $null
$writeMeasurement = [ordered]@{ status = 'skipped' }
$statMeasurement = [ordered]@{ status = 'skipped' }
$coldMeasurement = [ordered]@{ status = 'skipped' }
$hotMeasurement = [ordered]@{ status = 'skipped' }

if (-not $SkipSeed) {
    Write-Step ('生成合成库（' + $SeedSessions + ' session / ' + ($SeedSessions * $SeedSetsPerSession) + ' 组）')
    $hotDir = Join-Path $script:DataRoot 'hot'
    $seedSw = [System.Diagnostics.Stopwatch]::StartNew()
    $seedInfo = Invoke-Probe -DataDir $hotDir -ProbeArgs @('seed', [string]$SeedSessions, [string]$SeedSetsPerSession)
    $seedSw.Stop()
    Set-BenchPrefs -DataDir $hotDir
    $seedInfo | Add-Member -NotePropertyName seedWallMs -NotePropertyValue ([math]::Round($seedSw.Elapsed.TotalMilliseconds, 3)) -Force
    if ($seedInfo.verified -ne $true) {
        throw ('合成库校验失败：' + ($seedInfo | ConvertTo-Json -Compress))
    }
    Write-Host ('合成库生成完成：' + $seedInfo.actualSessions + ' session / ' + $seedInfo.actualSets + ' 组，耗时 ' + (Format-Ms $seedInfo.seedWallMs) + ' ms')
} else {
    Write-Host '跳过合成库生成（-SkipSeed）'
}

if (-not $SkipWrite) {
    Write-Step ('测量 saveSession（' + $WriteSamples + ' 样本，1 动作 ' + $WriteSetsPerSession + ' 组）')
    $writeDir = Join-Path $script:DataRoot 'write'
    $writeInfo = Invoke-Probe -DataDir $writeDir -ProbeArgs @('write', [string]$WriteSamples, [string]$WriteWarmup, [string]$WriteSetsPerSession)
    $writeStats = Measure-Samples -Samples @($writeInfo.samplesMs | ForEach-Object { [double]$_ })
    $writeSampleSizeOk = ($writeStats.n -ge 20)
    $writeMeasurement = [ordered]@{
        status         = 'measured'
        n              = $writeStats.n
        samplesMs      = $writeStats.samplesMs
        p50Ms          = $writeStats.p50Ms
        p95Ms          = $writeStats.p95Ms
        minMs          = $writeStats.minMs
        maxMs          = $writeStats.maxMs
        meanMs         = $writeStats.meanMs
        thresholdP95Ms = $script:Thresholds.saveSessionP95Ms
        sampleSizeOk   = $writeSampleSizeOk
        pass           = [bool]($writeSampleSizeOk -and ($writeStats.p95Ms -le $script:Thresholds.saveSessionP95Ms))
        setsPerSession = $WriteSetsPerSession
        expectedSessions = $writeInfo.expectedSessions
        actualSessions = $writeInfo.actualSessions
        expectedSets   = $writeInfo.expectedSets
        actualSets     = $writeInfo.actualSets
        countsOk       = [bool]$writeInfo.countsOk
        readbackOk     = [bool]$writeInfo.readbackOk
        dbBytes        = $writeInfo.dbBytes
    }
    Write-Host ('saveSession: P50=' + (Format-Ms $writeStats.p50Ms) + ' ms, P95=' + (Format-Ms $writeStats.p95Ms) + ' ms, n=' + $writeStats.n)
} else {
    Write-Host '跳过 saveSession 测量（-SkipWrite）'
}

if (-not $SkipStats) {
    Write-Step ('测量核心统计（' + $StatSamples + ' 样本，' + $StatSessions + ' session / ' + ($StatSessions * $StatSetsPerSession) + ' 组）')
    $statsDir = Join-Path $script:DataRoot 'stats'
    $statInfo = Invoke-Probe -DataDir $statsDir -ProbeArgs @('stats', [string]$StatSamples, [string]$StatWarmup, [string]$StatSessions, [string]$StatSetsPerSession)
    $statStats = Measure-Samples -Samples @($statInfo.samplesMs | ForEach-Object { [double]$_ })
    $e1rmStats = Measure-Samples -Samples @($statInfo.e1rmMs | ForEach-Object { [double]$_ })
    $markdownStats = Measure-Samples -Samples @($statInfo.markdownMs | ForEach-Object { [double]$_ })
    $weeklyStats = Measure-Samples -Samples @($statInfo.weeklySummaryMs | ForEach-Object { [double]$_ })
    $statSampleSizeOk = ($statStats.n -ge 20)
    $statMeasurement = [ordered]@{
        status         = 'measured'
        n              = $statStats.n
        samplesMs      = $statStats.samplesMs
        p50Ms          = $statStats.p50Ms
        p95Ms          = $statStats.p95Ms
        minMs          = $statStats.minMs
        maxMs          = $statStats.maxMs
        meanMs         = $statStats.meanMs
        thresholdP95Ms = $script:Thresholds.statisticsP95Ms
        sampleSizeOk   = $statSampleSizeOk
        pass           = [bool]($statSampleSizeOk -and ($statStats.p95Ms -le $script:Thresholds.statisticsP95Ms))
        sessionCount   = $statInfo.sessionCount
        totalSets      = $statInfo.totalSets
        exerciseTrendCount = $statInfo.exerciseTrendCount
        breakdown      = [ordered]@{
            e1rmTrends    = [ordered]@{ p50Ms = $e1rmStats.p50Ms; p95Ms = $e1rmStats.p95Ms }
            markdown      = [ordered]@{ p50Ms = $markdownStats.p50Ms; p95Ms = $markdownStats.p95Ms }
            weeklySummary = [ordered]@{ p50Ms = $weeklyStats.p50Ms; p95Ms = $weeklyStats.p95Ms }
        }
    }
    Write-Host ('核心统计: P50=' + (Format-Ms $statStats.p50Ms) + ' ms, P95=' + (Format-Ms $statStats.p95Ms) + ' ms, n=' + $statStats.n)
} else {
    Write-Host '跳过核心统计测量（-SkipStats）'
}

if (-not $SkipStartup) {
    if ($null -eq $seedInfo) {
        throw '启动测量需要合成库：请勿同时使用 -SkipSeed 和 -SkipStartup'
    }
    $hotDir = Join-Path $script:DataRoot 'hot'
    if (-not (Test-Path -LiteralPath (Join-Path $hotDir 'fitness_analyzer.db'))) {
        throw ('启动测量需要合成库，但未找到：' + (Join-Path $hotDir 'fitness_analyzer.db'))
    }
    Write-Step ('启动预热（冷/热各 ' + $WarmupRuns + ' 次，不计入样本）')
    for ($i = 1; $i -le $WarmupRuns; $i++) {
        $warmColdDir = Join-Path $script:DataRoot 'warmup-cold'
        Remove-BenchDirSafe -Path $warmColdDir
        $null = Invoke-AppStartupSample -DataDir $warmColdDir -Label ('warmup-cold-' + $i)
        $null = Invoke-AppStartupSample -DataDir $hotDir -Label ('warmup-hot-' + $i)
        Start-Sleep -Milliseconds 300
    }

    Write-Step ('测量冷启动（' + $StartupRuns + ' 次）')
    $coldSamples = New-Object System.Collections.Generic.List[object]
    for ($i = 1; $i -le $StartupRuns; $i++) {
        $coldDir = Join-Path $script:DataRoot ('cold-' + $i.ToString('00'))
        Remove-BenchDirSafe -Path $coldDir
        $sample = Invoke-AppStartupSample -DataDir $coldDir -Label ('cold-' + $i.ToString('00'))
        $coldSamples.Add($sample)
        Write-Host ('  冷启动 #' + $i + ': ' + (Format-Ms $sample.elapsedMs) + ' ms')
        Start-Sleep -Milliseconds 300
    }
    $coldStats = Measure-Samples -Samples @($coldSamples | ForEach-Object { [double]$_.elapsedMs })
    $coldSampleSizeOk = ($coldStats.n -ge 5)
    $coldMeasurement = [ordered]@{
        status         = 'measured'
        n              = $coldStats.n
        samplesMs      = $coldStats.samplesMs
        p50Ms          = $coldStats.p50Ms
        p95Ms          = $coldStats.p95Ms
        minMs          = $coldStats.minMs
        maxMs          = $coldStats.maxMs
        meanMs         = $coldStats.meanMs
        thresholdP95Ms = $script:Thresholds.coldStartP95Ms
        sampleSizeOk   = $coldSampleSizeOk
        pass           = [bool]($coldSampleSizeOk -and ($coldStats.p95Ms -le $script:Thresholds.coldStartP95Ms))
        expectedWindowTitle = $script:ExpectedWindowTitle
        dataDirs       = @($coldSamples | ForEach-Object { $_.dataDir })
        windowTitles   = @($coldSamples | ForEach-Object { ($_.windowTitles -join ' | ') })
    }

    Write-Step ('测量热启动（' + $StartupRuns + ' 次）')
    $hotSamples = New-Object System.Collections.Generic.List[object]
    for ($i = 1; $i -le $StartupRuns; $i++) {
        $sample = Invoke-AppStartupSample -DataDir $hotDir -Label ('hot-' + $i.ToString('00'))
        $hotSamples.Add($sample)
        Write-Host ('  热启动 #' + $i + ': ' + (Format-Ms $sample.elapsedMs) + ' ms')
        Start-Sleep -Milliseconds 300
    }
    $hotStats = Measure-Samples -Samples @($hotSamples | ForEach-Object { [double]$_.elapsedMs })
    $hotMeasurement = [ordered]@{
        status         = 'measured'
        n              = $hotStats.n
        samplesMs      = $hotStats.samplesMs
        p50Ms          = $hotStats.p50Ms
        p95Ms          = $hotStats.p95Ms
        minMs          = $hotStats.minMs
        maxMs          = $hotStats.maxMs
        meanMs         = $hotStats.meanMs
        thresholdP95Ms = $null
        sampleSizeOk   = ($hotStats.n -ge 5)
        pass           = $null
        expectedWindowTitle = $script:ExpectedWindowTitle
        dataDir        = $hotDir
        windowTitles   = @($hotSamples | ForEach-Object { ($_.windowTitles -join ' | ') })
    }
} else {
    Write-Host '跳过启动测量（-SkipStartup）'
}

Write-Step '汇总并写出结果'
$timestamp = (Get-Date).ToString('yyyyMMdd-HHmmss')
$jsonPath = Join-Path $script:BenchDir ('benchmark-' + $timestamp + '.json')
$mdPath = Join-Path $script:BenchDir ('benchmark-' + $timestamp + '.md')
$latestJsonPath = Join-Path $script:BenchDir 'benchmark-latest.json'
$latestMdPath = Join-Path $script:BenchDir 'benchmark-latest.md'

$result = [ordered]@{
    schema      = 'fitnessanalyzer.bench.m1/v1'
    generatedAt = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss zzz')
    repo        = [ordered]@{
        root           = $script:RepoRoot
        commit         = $gitInfo.commit
        branch         = $gitInfo.branch
        dirty          = $gitInfo.dirty
        dirtyFileCount = $gitInfo.dirtyFileCount
    }
    machine     = [ordered]@{
        osCaption    = $machineInfo.osCaption
        osVersion    = $machineInfo.osVersion
        osBuild      = $machineInfo.osBuild
        osArchitecture = $machineInfo.osArchitecture
        machineManufacturer = $machineInfo.machineManufacturer
        machineModel = $machineInfo.machineModel
        cpu          = $machineInfo.cpu
        cpuCores     = $machineInfo.cpuCores
        cpuLogicalProcessors = $machineInfo.cpuLogicalProcessors
        cpuClockMHz  = $machineInfo.cpuClockMHz
        cpuLoadPercent = $machineInfo.cpuLoadPercent
        ramBytes     = $machineInfo.ramBytes
        ramGB        = $machineInfo.ramGB
        disk         = $machineInfo.disk
        powershellVersion = $machineInfo.powershellVersion
        timeZone     = $machineInfo.timeZone
        jdk          = [ordered]@{
            javaVersion  = $toolInfo.javaVersion
            javacVersion = $toolInfo.javacVersion
            javaExe      = $toolInfo.javaExe
            javacExe     = $toolInfo.javacExe
        }
        maven        = $toolInfo.maven
    }
    artifact    = [ordered]@{
        kind        = $artifact.kind
        primaryPath = $artifact.primaryPath
        sizeBytes   = $artifact.sizeBytes
        lastWrite   = $artifact.lastWrite
        sha256      = $artifact.sha256
        classpath   = $artifact.classpath
        javafxPath  = $script:JfxLib
        expectedWindowTitle = $script:ExpectedWindowTitle
    }
    probe       = [ordered]@{
        sourcePath  = $script:ProbeSource
        classesDir  = $script:ClassesDir
        compileMs   = [math]::Round($probeCompileSw.Elapsed.TotalMilliseconds, 3)
        javaVersion = $toolInfo.javaVersion
    }
    config      = [ordered]@{
        startupRuns         = $StartupRuns
        warmupRuns          = $WarmupRuns
        writeSamples        = $WriteSamples
        writeWarmup         = $WriteWarmup
        writeSetsPerSession = $WriteSetsPerSession
        statSamples         = $StatSamples
        statWarmup          = $StatWarmup
        statSessions        = $StatSessions
        statSetsPerSession  = $StatSetsPerSession
        seedSessions        = $SeedSessions
        seedSetsPerSession  = $SeedSetsPerSession
        pollIntervalMs      = $script:PollIntervalMs
    }
    thresholds  = [ordered]@{
        coldStartP95Ms   = $script:Thresholds.coldStartP95Ms
        hotStartP95Ms    = $null
        saveSessionP95Ms = $script:Thresholds.saveSessionP95Ms
        statisticsP95Ms  = $script:Thresholds.statisticsP95Ms
        navigationP95Ms  = $script:Thresholds.navigationP95Ms
    }
    seed        = $seedInfo
    measurements = [ordered]@{
        coldStart   = $coldMeasurement
        hotStart    = $hotMeasurement
        saveSession = $writeMeasurement
        statistics  = $statMeasurement
        navigation  = [ordered]@{
            status      = 'unmeasured'
            reason      = '需要 UI 自动化（TestFX 等）或人工计时；本脚本不做界面点击，不编造数据'
            targetP95Ms = $script:Thresholds.navigationP95Ms
        }
    }
    summary     = [ordered]@{
        measuredPass  = $null
        failedMetrics = @()
        unmeasured    = @('navigation')
    }
    outputs     = [ordered]@{
        jsonPath           = $jsonPath
        markdownPath       = $mdPath
        latestJsonPath     = $latestJsonPath
        latestMarkdownPath = $latestMdPath
        benchDir           = $script:BenchDir
        dataRoot           = $script:DataRoot
        tmpDir             = $script:TmpDir
        logDir             = $script:LogDir
    }
    notes       = @(
        '隔离保证：-Dfitnessanalyzer.dataDir / -Djava.io.tmpdir 指向 target/bench 下，环境变量 FITNESSANALYZER_DATA_DIR 双保险；工作目录为空目录，避免仓库根旧数据迁移；每次启动后校验 app.log 的数据目录。',
        '本脚本不运行 mvn；被测产物是运行前已存在的 target/FitnessAnalyzer-3.0.jar（或 target/classes），产物相对 src 的新旧以 commit/SHA-256/修改时间记录。',
        '冷启动预置 welcome.show=false / setup.completed=true，使冷/热都测到主窗口；这与 M0 基线报告「冷启动含欢迎页」的口径不同，见 README。',
        '导航切换未测量，见 measurements.navigation。',
        '启动类指标对机器负载敏感；JSON 中 repo.dirtyFileCount / machine.cpuLoadPercent 可作为解读参考，正式验收应在空闲机器复跑。'
    )
}

$failedMetrics = @()
foreach ($name in @('coldStart', 'saveSession', 'statistics')) {
    $m = $result.measurements[$name]
    if ($null -ne $m -and $m.status -ne 'skipped') {
        if ($m.pass -eq $false) { $failedMetrics += $name }
    }
}
$measuredAny = (@($result.measurements.Keys | Where-Object {
    $m = $result.measurements[$_]
    $null -ne $m -and $m.status -eq 'measured'
}).Count -gt 0)
$result.summary.failedMetrics = @($failedMetrics)
if (-not $measuredAny) { $result.summary.measuredPass = $null }
elseif ($failedMetrics.Count -eq 0) { $result.summary.measuredPass = $true }
else { $result.summary.measuredPass = $false }

$jsonText = ConvertTo-Json -InputObject $result -Depth 12
Write-Utf8File -Path $jsonPath -Text $jsonText
Write-Utf8File -Path $latestJsonPath -Text $jsonText
$mdText = New-MarkdownReport -Result $result
Write-Utf8File -Path $mdPath -Text $mdText
Write-Utf8File -Path $latestMdPath -Text $mdText

Write-Step '完成'
Write-Host ('冷启动:     n=' + (Format-MetricN $result.measurements.coldStart) + ', P50=' + (Format-Ms $result.measurements.coldStart.p50Ms) + ' ms, P95=' + (Format-Ms $result.measurements.coldStart.p95Ms) + ' ms, 目标<=3000ms, 判定=' + (Get-PassLabel $result.measurements.coldStart))
Write-Host ('热启动:     n=' + (Format-MetricN $result.measurements.hotStart) + ', P50=' + (Format-Ms $result.measurements.hotStart.p50Ms) + ' ms, P95=' + (Format-Ms $result.measurements.hotStart.p95Ms) + ' ms（记录项）')
Write-Host ('saveSession: n=' + (Format-MetricN $result.measurements.saveSession) + ', P50=' + (Format-Ms $result.measurements.saveSession.p50Ms) + ' ms, P95=' + (Format-Ms $result.measurements.saveSession.p95Ms) + ' ms, 目标<=150ms, 判定=' + (Get-PassLabel $result.measurements.saveSession))
Write-Host ('核心统计:    n=' + (Format-MetricN $result.measurements.statistics) + ', P50=' + (Format-Ms $result.measurements.statistics.p50Ms) + ' ms, P95=' + (Format-Ms $result.measurements.statistics.p95Ms) + ' ms, 目标<=500ms, 判定=' + (Get-PassLabel $result.measurements.statistics))
Write-Host '导航切换:    未测量（需 UI 自动化）'
Write-Host ('JSON: ' + $jsonPath)
Write-Host ('MD:   ' + $mdPath)
Write-Host ('最新: ' + $latestJsonPath + ' / ' + $latestMdPath)

$elapsedTotal = ((Get-Date) - $startedAt).TotalSeconds
Write-Host ('总耗时: ' + [math]::Round($elapsedTotal, 1) + ' s')

if ($FailOnThreshold -and $result.summary.measuredPass -eq $false) {
    Write-Host '存在未达标指标，按 -FailOnThreshold 以退出码 1 结束。'
    exit 1
}
exit 0
