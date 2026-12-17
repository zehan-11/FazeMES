#requires -Version 7.0
<#
.SYNOPSIS
Start the second Spring Boot (embedded Tomcat) node and the Nginx gateway for the
local FazeMES cluster.

.DESCRIPTION
The primary application stack (MySQL, Redis, backend on 48080, frontend on 5173) must
already be running via 普通启动.cmd. This script starts a second backend on 48180 with
Quartz disabled, a second Vite entry on 5188, and Nginx on 8088. Nginx distributes
/admin-api and /app-api traffic across both backend nodes. Re-run with a different
-Algorithm to reload Nginx with another strategy.
#>
[CmdletBinding()]
param(
    [ValidateSet('round-robin', 'least-conn', 'ip-hash')]
    [string]$Algorithm = 'least-conn',
    [string]$NginxExe,
    [switch]$SkipFrontend
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$runtimeRoot = Join-Path $projectRoot '.runtime'
$clusterRoot = Join-Path $runtimeRoot 'cluster'
$logRoot = Join-Path $clusterRoot 'logs'
$nginxPrefix = Join-Path $clusterRoot 'nginx'
. (Join-Path (Split-Path -Parent $PSScriptRoot) 'local-tools.ps1')

$primaryPort = 48080
$secondaryPort = 48180
$nginxPort = 8088
$uiPort = 5188
$jar = Join-Path $projectRoot 'backend\yudao-server\target\yudao-server.jar'
$backendConfig = Join-Path $runtimeRoot 'application-meslocal.yaml'
$javaExe = Resolve-LocalTool -Name java.exe -HomeVariable JAVA_HOME -HomeRelativePath 'bin\java.exe'
$vitePath = Join-Path $projectRoot 'frontend\node_modules\vite\bin\vite.js'
$clusterEnv = Join-Path $projectRoot 'frontend\.env.cluster'
$faceTokenFile = Join-Path $runtimeRoot 'face-auth\service.key'

function Test-LocalPort([int]$Port) {
    $socket = [Net.Sockets.TcpClient]::new()
    try { return $socket.ConnectAsync('127.0.0.1', $Port).Wait(500) -and $socket.Connected }
    catch { return $false } finally { $socket.Dispose() }
}
function Test-BackendReady([int]$Port) {
    try {
        $response = Invoke-RestMethod -Uri "http://127.0.0.1:$Port/admin-api/system/tenant/get-by-website?website=127.0.0.1:5173" -TimeoutSec 2
        return $response.code -eq 0
    } catch { return $false }
}
function Test-GatewayReady([int]$Port) {
    try {
        $response = Invoke-RestMethod -Uri "http://127.0.0.1:$Port/admin-api/system/tenant/get-by-website?website=127.0.0.1:5173" -TimeoutSec 2
        return $response.code -eq 0
    } catch { return $false }
}
function Test-UiReady([int]$Port) {
    try {
        $response = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/" -TimeoutSec 2 -UseBasicParsing
        return $response.StatusCode -eq 200
    } catch { return $false }
}
function Wait-Condition([scriptblock]$Condition, [string]$Description, [int]$Attempts = 240) {
    for ($attempt = 0; $attempt -lt $Attempts; $attempt++) {
        if (& $Condition) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "$Description did not become ready."
}
function Start-QuotedProcess([string]$FilePath, [string[]]$Arguments, [string]$WorkingDirectory,
                             [string]$StdOut = $null, [string]$StdErr = $null) {
    $quoted = @($Arguments | ForEach-Object { if ($_ -match '\s') { '"' + $_ + '"' } else { $_ } })
    if ($StdOut -and $StdErr) {
        return Start-Process -FilePath $FilePath -ArgumentList $quoted -WorkingDirectory $WorkingDirectory `
            -WindowStyle Hidden -PassThru -RedirectStandardOutput $StdOut -RedirectStandardError $StdErr
    }
    return Start-Process -FilePath $FilePath -ArgumentList $quoted -WorkingDirectory $WorkingDirectory -WindowStyle Hidden -PassThru
}
function Get-OwnedListenerProcess([int]$Port, [string]$ExpectedPath) {
    $listeners = @(Get-LocalPortOwner $Port)
    if ($listeners.Count -eq 0) { return $null }
    $found = $null
    foreach ($listener in $listeners) {
        $process = Get-CimInstance Win32_Process -Filter "ProcessId=$($listener.OwningProcess)" -ErrorAction SilentlyContinue
        if ($process -and $process.CommandLine -and $process.CommandLine.Contains($ExpectedPath)) { $found = $process }
    }
    return $found
}

if (-not (Test-LocalBackendJar -JarPath $jar)) { throw 'Runnable backend JAR is missing. Build with deploy\resume-local.ps1 -Build first.' }
if (-not (Test-Path -LiteralPath $backendConfig -PathType Leaf)) { throw 'Local application configuration is missing. Run 普通启动.cmd first.' }
if (-not (Test-Path -LiteralPath $faceTokenFile -PathType Leaf)) { throw 'Face-auth token file is missing. Run 普通启动.cmd first.' }
if (-not (Test-BackendReady $primaryPort)) { throw "Primary backend is not ready on $primaryPort. Start the normal stack with 普通启动.cmd first." }
if (-not (Test-Path -LiteralPath (Join-Path $clusterRoot 'application-cluster.local.yaml'))) {
    Write-Warning 'Read/write separation overlay is missing. Run deploy\cluster\setup-mysql-replication.ps1 to route annotated reads to the replica.'
}

# Locate Nginx. Prefer an explicit path, then a project-local tools copy, then PATH.
if (-not $NginxExe) {
    $command = Get-Command nginx.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($command) { $NginxExe = $command.Source }
    else {
        $toolsRoot = Join-Path $runtimeRoot 'tools'
        if (Test-Path -LiteralPath $toolsRoot -PathType Container) {
            $found = Get-ChildItem -LiteralPath $toolsRoot -Recurse -Depth 4 -Filter nginx.exe -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($found) { $NginxExe = $found.FullName }
        }
    }
}
if (-not $NginxExe -or -not (Test-Path -LiteralPath $NginxExe -PathType Leaf)) {
    throw 'nginx.exe was not found. Download Nginx for Windows and pass -NginxExe <path to nginx.exe>.'
}
$NginxExe = (Resolve-Path -LiteralPath $NginxExe).Path

New-Item -ItemType Directory -Force -Path $clusterRoot, $logRoot, (Join-Path $nginxPrefix 'conf'), `
    (Join-Path $nginxPrefix 'logs'), (Join-Path $nginxPrefix 'temp'), (Join-Path $nginxPrefix 'html') | Out-Null
foreach ($tempDir in @('client_body', 'proxy', 'fastcgi', 'uwsgi', 'scgi')) {
    New-Item -ItemType Directory -Force -Path (Join-Path $nginxPrefix "temp\$tempDir") | Out-Null
}

# ---------------------------------------------------------------------------
# Secondary backend (QRTZ scheduler is left to the primary node in this local demo).
# ---------------------------------------------------------------------------
$secondaryHealth = Test-BackendReady $secondaryPort
$secondaryRunning = $false
if (Test-LocalPort $secondaryPort) {
    $existing = Get-OwnedListenerProcess $secondaryPort $jar
    if (-not $existing) { throw "Port $secondaryPort is occupied by an unrelated process; it was not changed." }
    if ($secondaryHealth) {
        Set-Content -LiteralPath (Join-Path $clusterRoot 'backend-2.pid') -Value $existing.ProcessId
        $secondaryRunning = $true
        Write-Host "Secondary backend already running on $secondaryPort (PID $($existing.ProcessId))."
    } else {
        Stop-Process -Id $existing.ProcessId
        Wait-Process -Id $existing.ProcessId -Timeout 20 -ErrorAction SilentlyContinue
        for ($attempt = 0; $attempt -lt 40 -and (Test-LocalPort $secondaryPort); $attempt++) { Start-Sleep -Milliseconds 250 }
        if (Test-LocalPort $secondaryPort) { throw "Port $secondaryPort is still occupied; the secondary backend was not restarted." }
    }
}
if (-not $secondaryRunning) {
    $logFile = (Join-Path $logRoot 'yudao-mes-node2.log').Replace('\', '/')
    $secondaryArgs = @(
        '-Xms128m', '-Xmx1024m', '-Dfile.encoding=UTF-8', '-jar', $jar,
        '--spring.profiles.active=meslocal',
        ('--mes.face-auth.token-file=' + $faceTokenFile),
        (Get-LocalBackendConfigArgument -RuntimeRoot $runtimeRoot),
        '--server.port=48180',
        ('--logging.file.name=' + $logFile),
        '--spring.quartz.auto-startup=false'
    )
    $secondary = Start-QuotedProcess $javaExe $secondaryArgs $projectRoot `
        (Join-Path $logRoot 'backend-2.stdout.log') (Join-Path $logRoot 'backend-2.stderr.log')
    Set-Content -LiteralPath (Join-Path $clusterRoot 'backend-2.pid') -Value $secondary.Id
    for ($attempt = 0; $attempt -lt 240; $attempt++) {
        if ($secondary.HasExited) { throw 'Secondary backend exited during startup; check .runtime/cluster/logs/backend-2.stdout.log.' }
        if (Test-BackendReady $secondaryPort) { break }
        Start-Sleep -Milliseconds 500
    }
    if (-not (Test-BackendReady $secondaryPort)) { throw 'Secondary backend health check timed out.' }
    Write-Host "Started secondary backend on $secondaryPort (PID $($secondary.Id))."
}

# ---------------------------------------------------------------------------
# Optional second Vite entry whose API proxy points at Nginx, not directly at 48080.
# ---------------------------------------------------------------------------
if (-not $SkipFrontend) {
    if (-not (Test-Path -LiteralPath $clusterEnv -PathType Leaf)) { throw 'frontend\.env.cluster is missing.' }
    if (-not (Test-Path -LiteralPath $vitePath -PathType Leaf)) { throw 'frontend node_modules are missing; run pnpm install in frontend or pass -SkipFrontend.' }
    $nodeExe = Resolve-LocalTool -Name node.exe

    $uiRunning = $false
    if (Test-LocalPort $uiPort) {
        $existingUi = Get-OwnedListenerProcess $uiPort $vitePath
        if (-not $existingUi) { throw "Port $uiPort is occupied by an unrelated process; it was not changed." }
        if (Test-UiReady $uiPort) {
            Set-Content -LiteralPath (Join-Path $clusterRoot 'frontend-2.pid') -Value $existingUi.ProcessId
            $uiRunning = $true
            Write-Host "Cluster frontend already running on $uiPort (PID $($existingUi.ProcessId))."
        } else {
            Stop-Process -Id $existingUi.ProcessId
            Wait-Process -Id $existingUi.ProcessId -Timeout 20 -ErrorAction SilentlyContinue
            for ($attempt = 0; $attempt -lt 40 -and (Test-LocalPort $uiPort); $attempt++) { Start-Sleep -Milliseconds 250 }
            if (Test-LocalPort $uiPort) { throw "Port $uiPort is still occupied; the cluster frontend was not restarted." }
        }
    }
    if (-not $uiRunning) {
        $uiArgs = @('--max-old-space-size=4096', $vitePath, '--mode', 'cluster', '--host', '127.0.0.1', '--port', '5188', '--strictPort')
        $ui = Start-QuotedProcess $nodeExe $uiArgs (Join-Path $projectRoot 'frontend') `
            (Join-Path $logRoot 'frontend-2.stdout.log') (Join-Path $logRoot 'frontend-2.stderr.log')
        Set-Content -LiteralPath (Join-Path $clusterRoot 'frontend-2.pid') -Value $ui.Id
        for ($attempt = 0; $attempt -lt 240; $attempt++) {
            if ($ui.HasExited) { throw 'Cluster frontend exited during startup; check .runtime/cluster/logs/frontend-2.stdout.log.' }
            if (Test-UiReady $uiPort) { break }
            Start-Sleep -Milliseconds 500
        }
        if (-not (Test-UiReady $uiPort)) { throw 'Cluster frontend did not become ready.' }
        Write-Host "Started cluster frontend on $uiPort (PID $($ui.Id))."
    }
}

# ---------------------------------------------------------------------------
# Nginx configuration and process lifecycle.
# ---------------------------------------------------------------------------
$builtIndex = Join-Path $projectRoot 'frontend\dist-prod\index.html'
if (Test-Path -LiteralPath $builtIndex -PathType Leaf) {
    $frontendRoot = (Join-Path $projectRoot 'frontend\dist-prod').Replace('\', '/')
} else {
    $frontendRoot = (Join-Path $nginxPrefix 'html').Replace('\', '/')
    $fallback = @"
<!doctype html>
<html lang="zh-CN">
<head><meta charset="utf-8"><title>FazeMES 负载均衡网关</title></head>
<body>
<h1>FazeMES 负载均衡网关</h1>
<p>Nginx API 入口已启动：<code>http://127.0.0.1:8088/admin-api/</code></p>
<p>集群前端开发入口：<a href="http://127.0.0.1:5188/">http://127.0.0.1:5188/</a></p>
<p>未找到 frontend/dist-prod 构建产物，因此当前由 Vite 提供前端页面。</p>
</body>
</html>
"@
    $fallback | Set-Content -LiteralPath (Join-Path $frontendRoot 'index.html') -Encoding utf8NoBOM
}
$lbDirective = switch ($Algorithm) {
    'least-conn' { 'least_conn;' }
    'ip-hash' { 'ip_hash;' }
    default { '' }
}
$template = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'nginx\nginx.conf.template') -Raw -Encoding utf8
$config = $template.Replace('__LB_DIRECTIVE__', $lbDirective)
$config = $config.Replace('__PRIMARY_PORT__', [string]$primaryPort)
$config = $config.Replace('__SECONDARY_PORT__', [string]$secondaryPort)
$config = $config.Replace('__NGINX_PORT__', [string]$nginxPort)
$config = $config.Replace('__LISTEN_ADDRESS__', '127.0.0.1')
$config = $config.Replace('__FRONTEND_ROOT__', $frontendRoot)
$configPath = Join-Path $nginxPrefix 'conf\nginx.conf'
$config | Set-Content -LiteralPath $configPath -Encoding utf8NoBOM

$nginxPidPath = Join-Path $nginxPrefix 'logs\nginx.pid'
$nginxRunning = $false
if (Test-Path -LiteralPath $nginxPidPath) {
    try {
        $existingPid = [int](Get-Content -LiteralPath $nginxPidPath -Raw).Trim()
        $existingNginx = Get-CimInstance Win32_Process -Filter "ProcessId=$existingPid" -ErrorAction SilentlyContinue
        if ($existingNginx -and $existingNginx.Name -eq 'nginx.exe' -and $existingNginx.CommandLine -and
            $existingNginx.CommandLine.Contains($nginxPrefix)) {
            $nginxRunning = $true
        } else {
            Remove-Item -LiteralPath $nginxPidPath -Force
        }
    } catch { Remove-Item -LiteralPath $nginxPidPath -Force -ErrorAction SilentlyContinue }
}
$testOutput = & $NginxExe -p "$nginxPrefix\" -c conf/nginx.conf -t 2>&1
if ($LASTEXITCODE -ne 0) { throw "Nginx configuration test failed: $($testOutput -join [Environment]::NewLine)" }
if ($nginxRunning) {
    $reloadOutput = & $NginxExe -p "$nginxPrefix\" -c conf/nginx.conf -s reload 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Nginx reload failed: $($reloadOutput -join [Environment]::NewLine)" }
    Write-Host "Reloaded Nginx on $nginxPort with algorithm '$Algorithm'."
} else {
    if (Test-LocalPort $nginxPort) { throw "Port $nginxPort is occupied by an unrelated process; Nginx was not started." }
    $nginx = Start-QuotedProcess $NginxExe @('-p', "$nginxPrefix\", '-c', 'conf/nginx.conf') $nginxPrefix
    Wait-Condition { Test-LocalPort $nginxPort } "Nginx port $nginxPort" 60
    Write-Host "Started Nginx on $nginxPort with algorithm '$Algorithm' (PID $($nginx.Id))."
}
$NginxExe | Set-Content -LiteralPath (Join-Path $clusterRoot 'nginx-exe.txt') -Encoding utf8NoBOM
@{
    Algorithm = $Algorithm; PrimaryPort = $primaryPort; SecondaryPort = $secondaryPort
    NginxPort = $nginxPort; UiPort = $uiPort; NginxExe = $NginxExe
} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $clusterRoot 'load-balancer.json') -Encoding utf8NoBOM

Wait-Condition { Test-GatewayReady $nginxPort } "Nginx gateway on $nginxPort" 60
Write-Host ''
Write-Host "Load-balanced API : http://127.0.0.1:$nginxPort/admin-api/ (algorithm: $Algorithm)"
if (-not $SkipFrontend) { Write-Host "Cluster UI        : http://127.0.0.1:$uiPort/" }
if (Test-Path -LiteralPath $builtIndex -PathType Leaf) { Write-Host "Built UI via Nginx: http://127.0.0.1:$nginxPort/" }
Write-Host "Nginx access log  : $(Join-Path $nginxPrefix 'logs\fazemes-access.log')"
Write-Host 'Use stop-load-balancer.ps1 to stop Nginx, the secondary backend and the cluster frontend.'
