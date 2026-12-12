#requires -Version 5.1
<#
.SYNOPSIS
  3.5-A local-development operator tool: grant the CLOUD_BACKUP entitlement to a workspace.
.DESCRIPTION
  This is the only supported way to enable cloud backup in the local 3.5-A environment:
  workspaces default to cloud_backup = NOT_CONNECTED. The script never deploys anything,
  never touches %APPDATA%, and never stores secrets.
  Requires the local PostgreSQL from .local-cloud to be running.
.PARAMETER ClientWorkspaceId
  Local workspace id (e.g. ws-<uuid>); resolved to the cloud workspace UUID by client_workspace_id.
.PARAMETER CloudWorkspaceId
  Cloud workspace UUID; use instead of ClientWorkspaceId when already known.
.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Grant-CloudBackupEntitlement.ps1 -ClientWorkspaceId ws-xxxx
#>
[CmdletBinding(DefaultParameterSetName = 'client')]
param(
    [Parameter(Mandatory = $true, ParameterSetName = 'client')]
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._:-]{2,199}$')]
    [string]$ClientWorkspaceId,
    [Parameter(Mandatory = $true, ParameterSetName = 'cloud')]
    [ValidatePattern('^[0-9a-fA-F-]{36}$')]
    [string]$CloudWorkspaceId
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java.exe' }
$jdbc = Join-Path $repo '.local-cloud\bin\pgjdbc\postgresql-42.7.4.jar'
$helper = Join-Path $repo 'scripts\dev\LocalCloudSql.java'
if (-not (Test-Path $jdbc)) { throw ('PostgreSQL JDBC 驱动缺失：' + $jdbc) }
if (-not (Test-Path $helper)) { throw ('LocalCloudSql helper 缺失：' + $helper) }
$url = if ($env:FA_CLOUD_DB_URL) { $env:FA_CLOUD_DB_URL } else { 'jdbc:postgresql://127.0.0.1:55432/fitnessanalyzer' }
$user = if ($env:FA_CLOUD_DB_USER) { $env:FA_CLOUD_DB_USER } else { 'fa' }
$password = if ($env:FA_CLOUD_DB_PASSWORD) { $env:FA_CLOUD_DB_PASSWORD } else { 'fa_dev_password' }

function Invoke-CloudSql([string]$sql) {
    $out = & $java -cp $jdbc $helper $url $user $password $sql 2>&1
    if ($LASTEXITCODE -ne 0) { throw ('SQL 执行失败：' + (($out | Out-String).Trim())) }
    return (($out | Out-String).Trim())
}

if ($PSCmdlet.ParameterSetName -eq 'client') {
    $escaped = $ClientWorkspaceId -replace "'", "''"
    $resolved = Invoke-CloudSql ("SELECT id FROM fa_workspace WHERE client_workspace_id='" + $escaped + "' AND deleted_at IS NULL")
    if ([string]::IsNullOrWhiteSpace($resolved)) { throw ('找不到云端工作区：' + $ClientWorkspaceId + '（先登录并绑定工作区）') }
    $CloudWorkspaceId = ($resolved -split ([string][char]9))[0].Trim()
}
$id = $CloudWorkspaceId -replace "'", "''"
$updated = Invoke-CloudSql ("UPDATE fa_entitlement SET status='ACTIVE', source='ADMIN', updated_at=now() WHERE workspace_id='" + $id + "' AND feature='cloud_backup' AND deleted_at IS NULL")
if ($updated -ne 'OK:1') {
    $uuid = [guid]::NewGuid().ToString()
    $null = Invoke-CloudSql ("INSERT INTO fa_entitlement(id,workspace_id,feature,status,source) VALUES('" + $uuid + "','" + $id + "','cloud_backup','ACTIVE','ADMIN') ON CONFLICT DO NOTHING")
}
$status = Invoke-CloudSql ("SELECT feature,status,source FROM fa_entitlement WHERE workspace_id='" + $id + "' AND feature='cloud_backup'")
Write-Host ('workspace=' + $CloudWorkspaceId)
Write-Host ('entitlement=' + $status)
Write-Host 'CLOUD_BACKUP 已开通（仅本地开发环境；生产由运营/订阅系统授予）。'
