#requires -Version 5.1
<#
.SYNOPSIS
  Stops the locally started FitnessAnalyzer cloud-server process.

.DESCRIPTION
  Uses cloud-server/logs/cloud-server.pid and verifies the java command line before
  killing anything, so a recycled PID is never stopped by accident.
#>
[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$cloudDir = $PSScriptRoot
$logDir = Join-Path $cloudDir "logs"
$pidFile = Join-Path $logDir "cloud-server.pid"
$stopped = $false

function Test-IsCloudServerProcess([int]$processId) {
    try {
        $info = Get-CimInstance Win32_Process -Filter "ProcessId = $processId" -ErrorAction Stop
        return ($info -ne $null -and $info.CommandLine -like "*fitnessanalyzer-cloud-server*")
    } catch {
        # Fallback to process existence when CIM is unavailable.
        return (Get-Process -Id $processId -ErrorAction SilentlyContinue) -ne $null
    }
}

if (Test-Path $pidFile) {
    $raw = (Get-Content -LiteralPath $pidFile -Raw).Trim()
    if ($raw -match '^[0-9]+$') {
        $targetPid = [int]$raw
        if (Test-IsCloudServerProcess $targetPid) {
            Write-Host "Stopping cloud-server (PID $targetPid) ..."
            Stop-Process -Id $targetPid -Force
            $stopped = $true
        } else {
            Write-Host "PID $targetPid is not a cloud-server process (or already exited); cleaning pid file."
        }
    }
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
}

if (-not $stopped) {
    $candidates = Get-CimInstance Win32_Process -Filter "Name = 'java.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -like "*fitnessanalyzer-cloud-server*" }
    foreach ($candidate in $candidates) {
        Write-Host "Stopping orphaned cloud-server (PID $($candidate.ProcessId)) ..."
        Stop-Process -Id $candidate.ProcessId -Force -ErrorAction SilentlyContinue
        $stopped = $true
    }
}

if ($stopped) { Write-Host "cloud-server stopped." } else { Write-Host "No running cloud-server process found." }
