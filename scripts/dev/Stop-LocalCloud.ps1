#requires -Version 5.1
<#
.SYNOPSIS
停止 FitnessAnalyzer 3.4-B 本地认证环境（Keycloak / MailHog / PostgreSQL）。

.DESCRIPTION
- 幂等：未运行的服务会直接跳过；不会因为“已经停了”而报错。
- 只停止本环境监听的固定端口进程；停止失败会给出明确错误与日志路径。
- 保留 .local-cloud/ 下的数据（realm、pgdata、邮件）；需要清空请用 Reset-LocalCloud.ps1。

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Stop-LocalCloud.ps1
#>
param(
    [switch]$Quiet
)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\LocalCloud.Common.ps1"

$Config = Get-LocalCloudConfig
Initialize-LocalCloudDirectories -Config $Config

$transcriptPath = Join-Path $Config.LogDir ('stop-{0}.transcript.log' -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
$transcriptStarted = $false
try {
    if (-not $Quiet) {
        Start-Transcript -Path $transcriptPath -Force | Out-Null
        $transcriptStarted = $true
    }
} catch {
    Write-LcWarn ('无法写 transcript 日志（{0}），继续执行' -f $_.Exception.Message)
}

$failed = $false
try {
    Write-LcStep '停止本地认证环境（3.4-B）'
    Stop-AllLocalCloudServices -Config $Config

    $note = ('> 最近一次停止：{0}（数据保留；需要清空请执行 Reset-LocalCloud.ps1）' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'))
    Write-LocalCloudState -Config $Config -Note $note
    Write-LcOk ('状态文件已更新：{0}' -f $Config.StateFile)
    Write-LcOk '本地认证环境已停止'
} catch {
    Write-LcError $_.Exception.Message
    $failed = $true
} finally {
    if ($transcriptStarted) { try { Stop-Transcript | Out-Null } catch { } }
}

if ($failed) { exit 1 } else { exit 0 }
