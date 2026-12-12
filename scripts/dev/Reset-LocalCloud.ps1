#requires -Version 5.1
<#
.SYNOPSIS
重置 FitnessAnalyzer 3.4-B 本地认证环境：停止服务 → 清空 realm/数据库/邮件 → 重新初始化。

.DESCRIPTION
- 删除 .local-cloud/keycloak-data（realm/用户/客户端）与 .local-cloud/pgdata（业务库）；
- 保留 bin/（便携二进制）与 downloads/（安装包），避免重复下载；
- 默认重置后立即调用 Start-LocalCloud.ps1 重建环境；可用 -NoStart 只清空不启动；
- 清空属于破坏性操作，仅作用于本机 .local-cloud（已被 .gitignore 忽略），不影响真实用户数据/ %APPDATA%。

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Reset-LocalCloud.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Reset-LocalCloud.ps1 -NoStart
#>
param(
    [switch]$NoStart
)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\LocalCloud.Common.ps1"

$Config = Get-LocalCloudConfig
Initialize-LocalCloudDirectories -Config $Config

$transcriptPath = Join-Path $Config.LogDir ('reset-{0}.transcript.log' -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
$transcriptStarted = $false
try {
    Start-Transcript -Path $transcriptPath -Force | Out-Null
    $transcriptStarted = $true
} catch {
    Write-LcWarn ('无法写 transcript 日志（{0}），继续执行' -f $_.Exception.Message)
}

$failed = $false
try {
    Write-LcStep '重置本地认证环境（3.4-B）'
    Write-LcWarn '将删除：Keycloak 数据（realm/用户/客户端）、PostgreSQL 数据（业务库）、PID 文件'
    Write-LcWarn '保留：.local-cloud/bin（便携二进制）、.local-cloud/downloads（安装包）、.local-cloud/logs（历史日志）'

    # 1) 停止服务
    Write-LcStep '停止服务'
    Stop-AllLocalCloudServices -Config $Config

    # 2) 移除 Keycloak data junction（只删链接，避免误删目标）
    Remove-KeycloakDataJunction -Config $Config

    # 3) 删除数据目录（带重试，防文件句柄未释放）
    Write-LcStep '清空数据目录'
    foreach ($dir in @($Config.KeycloakData, $Config.PgData)) {
        if (-not (Test-Path -LiteralPath $dir)) { continue }
        $deleted = $false
        for ($attempt = 1; $attempt -le 5 -and -not $deleted; $attempt++) {
            try {
                Remove-Item -LiteralPath $dir -Recurse -Force -ErrorAction Stop
                $deleted = $true
            } catch {
                if ($attempt -eq 5) {
                    throw ('删除失败（可能仍有进程占用文件）：{0}：{1}' -f $dir, $_.Exception.Message)
                }
                Write-LcWarn ('删除失败，第 {0} 次重试：{1}' -f $attempt, $_.Exception.Message)
                Start-Sleep -Seconds 2
            }
        }
        if (Test-Path -LiteralPath $dir) { throw ('目录仍然存在：{0}' -f $dir) }
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        Write-LcOk ('已清空：{0}' -f $dir)
    }

    # 4) 清理 PID 与状态文件
    if (Test-Path -LiteralPath $Config.PidDir) {
        Get-ChildItem -LiteralPath $Config.PidDir -Force -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
    }
    Remove-Item -LiteralPath $Config.StateFile -Force -ErrorAction SilentlyContinue
    Write-LcOk '已清理 PID 文件与 STATE.md'

    # 5) 重新启动（独立子进程，避免 exit 影响本脚本）
    if ($NoStart) {
        Write-LcOk '重置完成（-NoStart：未自动启动）'
        $note = ('> 最近一次重置：{0}（-NoStart，未启动服务）' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'))
        Write-LocalCloudState -Config $Config -Note $note
    } else {
        Write-LcStep '重新初始化并启动'
        $startScript = Join-Path $PSScriptRoot 'Start-LocalCloud.ps1'
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $startScript
        $startCode = $LASTEXITCODE
        if ($startCode -ne 0) {
            throw ('重置后启动失败（Start-LocalCloud.ps1 exit={0}），请查看 .local-cloud/logs/' -f $startCode)
        }
    }
    Write-LcOk '本地认证环境重置完成'
} catch {
    Write-LcError $_.Exception.Message
    $failed = $true
} finally {
    if ($transcriptStarted) { try { Stop-Transcript | Out-Null } catch { } }
}

if ($failed) { exit 1 } else { exit 0 }
