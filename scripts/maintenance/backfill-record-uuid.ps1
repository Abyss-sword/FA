# 3.3 硬化 A：旧 training_record.uuid 回填（默认隔离/演练，显式开关才执行真实数据）
#
# 用法：
#   .\backfill-record-uuid.ps1 -DataDir <隔离数据目录>        # 在隔离副本上演练
#   .\backfill-record-uuid.ps1 -AllowRealData                # 在真实数据目录上演练（不写真实库）
#   .\backfill-record-uuid.ps1 -AllowRealData -Execute       # 演练通过后回填真实库
#
# 安全边界：真实库产生一致性备份（<data>/backup/backfill/）并由新服务复核后才回填；
# 脚本默认拒绝真实数据目录，避免误触。
param(
    [string]$DataDir = "",
    [switch]$AllowRealData,
    [switch]$Execute
)
if ($DataDir -ne "") {
    $env:FITNESSANALYZER_DATA_DIR = $DataDir
} elseif (-not $AllowRealData) {
    Write-Host "拒绝在真实数据目录上运行：请用 -DataDir 指向隔离数据目录，或显式加 -AllowRealData（会先生成备份，默认仍只演练）。"
    exit 2
}
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..\..')
$jdk = $env:JAVA_HOME
if (-not $jdk) { $jdk = 'D:\Java\jdk-22' }
$cp = "target\classes;lib\*"
$toolArgs = @()
if ($Execute) { $toolArgs += '--execute' }
& "$jdk\bin\java.exe" "-Dfile.encoding=UTF-8" -cp $cp tools.RecordUuidBackfill @toolArgs
exit $LASTEXITCODE
