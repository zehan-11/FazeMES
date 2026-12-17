#requires -Version 7.0
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runtimeRoot = Join-Path $projectRoot '.runtime'
. (Join-Path $PSScriptRoot 'local-tools.ps1')
# Gracefully stop any in-flight dump before shutting down its MySQL connection.
Stop-LocalBackupScheduler -ProjectRoot $projectRoot
foreach ($name in @('frontend','backend','face-auth','redis','mysql-slave','mysql')) {
    $pidPath = Join-Path $runtimeRoot "$name.pid"
    if (-not (Test-Path -LiteralPath $pidPath)) { continue }
    $taskPid = [int](Get-Content -LiteralPath $pidPath -Raw).Trim()
    $taskProcess = Get-CimInstance Win32_Process -Filter "ProcessId=$taskPid" -ErrorAction SilentlyContinue
    if ($taskProcess -and $taskProcess.CommandLine.Contains($projectRoot)) {
        if ($name -in @('mysql','mysql-slave')) {
            $mysqlAdmin = Resolve-LocalMysqlTool mysqladmin.exe
            $adminOptions = if ($name -eq 'mysql-slave') { Join-Path $runtimeRoot 'cluster\mysql-slave-admin.local.ini' } else { Join-Path $runtimeRoot 'mysql-admin.local.ini' }
            if (-not (Test-Path -LiteralPath $adminOptions)) { throw "Local $name admin credentials are missing; it has not been stopped." }
            & $mysqlAdmin "--defaults-extra-file=$adminOptions" shutdown
            if ($LASTEXITCODE -ne 0) { throw "Local $name shutdown failed; check its log." }
        } else { Stop-Process -Id $taskPid }
        Write-Host "Stopped $name ($taskPid)"
    } elseif ($taskProcess) { throw "PID $taskPid no longer belongs to this project; it has not been stopped." }
    Remove-Item -LiteralPath $pidPath
}
Write-Host 'Project services stopped. The system MySQL service is unchanged.'
