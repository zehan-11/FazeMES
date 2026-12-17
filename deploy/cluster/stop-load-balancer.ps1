#requires -Version 7.0
<#
.SYNOPSIS
Stop the Nginx load balancer, the secondary backend and the cluster frontend.
The primary FazeMES stack (MySQL, Redis, backend on 48080, frontend on 5173) is not touched.
#>
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$runtimeRoot = Join-Path $projectRoot '.runtime'
$clusterRoot = Join-Path $runtimeRoot 'cluster'
$nginxPrefix = Join-Path $clusterRoot 'nginx'
. (Join-Path (Split-Path -Parent $PSScriptRoot) 'local-tools.ps1')

function Stop-OwnedProcess([string]$PidFile, [string]$ExpectedName, [string]$ExpectedFragment, [string]$Label) {
    if (-not (Test-Path -LiteralPath $PidFile -PathType Leaf)) { return }
    $recordedPid = [int](Get-Content -LiteralPath $PidFile -Raw).Trim()
    $process = Get-CimInstance Win32_Process -Filter "ProcessId=$recordedPid" -ErrorAction SilentlyContinue
    if ($process) {
        if ($process.Name -ne $ExpectedName -or -not $process.CommandLine -or -not $process.CommandLine.Contains($ExpectedFragment)) {
            throw "$Label PID $recordedPid belongs to another process; it was not stopped."
        }
        Stop-Process -Id $recordedPid
        Wait-Process -Id $recordedPid -Timeout 20 -ErrorAction SilentlyContinue
        Write-Host "Stopped $Label ($recordedPid)."
    }
    Remove-Item -LiteralPath $PidFile -ErrorAction SilentlyContinue
}

Stop-OwnedProcess (Join-Path $clusterRoot 'frontend-2.pid') 'node.exe' (Join-Path $projectRoot 'frontend\node_modules\vite\bin\vite.js') 'cluster frontend'
Stop-OwnedProcess (Join-Path $clusterRoot 'backend-2.pid') 'java.exe' (Join-Path $projectRoot 'backend\yudao-server\target\yudao-server.jar') 'secondary backend'

$nginxPidFile = Join-Path $nginxPrefix 'logs\nginx.pid'
$nginxExeFile = Join-Path $clusterRoot 'nginx-exe.txt'
if (Test-Path -LiteralPath $nginxPidFile -PathType Leaf) {
    $recordedPid = [int](Get-Content -LiteralPath $nginxPidFile -Raw).Trim()
    $process = Get-CimInstance Win32_Process -Filter "ProcessId=$recordedPid" -ErrorAction SilentlyContinue
    if ($process) {
        if ($process.Name -ne 'nginx.exe' -or -not $process.CommandLine -or -not $process.CommandLine.Contains($nginxPrefix)) {
            throw "Nginx PID $recordedPid belongs to another process; it was not stopped."
        }
        $stopped = $false
        if (Test-Path -LiteralPath $nginxExeFile -PathType Leaf) {
            $nginxExe = (Get-Content -LiteralPath $nginxExeFile -Raw).Trim()
            if (Test-Path -LiteralPath $nginxExe -PathType Leaf) {
                & $nginxExe -p "$nginxPrefix\" -s quit 2>&1 | Out-Null
                Wait-Process -Id $recordedPid -Timeout 20 -ErrorAction SilentlyContinue
                $stopped = -not (Get-Process -Id $recordedPid -ErrorAction SilentlyContinue)
            }
        }
        if (-not $stopped) {
            Stop-Process -Id $recordedPid
            Wait-Process -Id $recordedPid -Timeout 20 -ErrorAction SilentlyContinue
        }
        Write-Host "Stopped Nginx ($recordedPid)."
    }
    Remove-Item -LiteralPath $nginxPidFile -ErrorAction SilentlyContinue
}
Write-Host 'Load balancer stopped. Primary FazeMES services were not changed.'
