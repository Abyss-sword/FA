#requires -Version 5.1
<#
.SYNOPSIS
  Stops the local website BFF started by website-server/run.ps1.
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$serverDir = $PSScriptRoot
$pidFile = Join-Path $serverDir 'logs\website-server.pid'
if (-not (Test-Path $pidFile)) {
    Write-Host 'website-server PID 文件不存在，可能未运行。'
    exit 0
}
$existingPid = (Get-Content -LiteralPath $pidFile -Raw).Trim()
if ($existingPid -notmatch '^[0-9]+$') {
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
    Write-Host 'PID 文件无效，已清理。'
    exit 0
}
$process = Get-CimInstance Win32_Process -Filter ("ProcessId = " + [int]$existingPid) -ErrorAction SilentlyContinue
if ($null -eq $process) {
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
    Write-Host ('进程 {0} 不存在，已清理 PID 文件。' -f $existingPid)
    exit 0
}
if ($process.CommandLine -notmatch 'website-server[\\/]server\.mjs') {
    throw ('PID {0} 的进程不是 website-server，拒绝停止。' -f $existingPid)
}
Stop-Process -Id ([int]$existingPid) -Force
Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
Write-Host ('已停止 website-server（PID {0}）。' -f $existingPid)
