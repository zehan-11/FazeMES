#requires -Version 7.0
<#
.SYNOPSIS
Collect acceptance evidence for the local FazeMES cluster.

.DESCRIPTION
Checks MySQL GTID replication and read-only mode, the least-privilege read account,
the Spring datasource overlay, Nginx load-balancing distribution, gateway security
headers and recent read/write routing log lines. It sends only read requests.
#>
[CmdletBinding()]
param([int]$Requests = 12)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$runtimeRoot = Join-Path $projectRoot '.runtime'
$clusterRoot = Join-Path $runtimeRoot 'cluster'
. (Join-Path (Split-Path -Parent $PSScriptRoot) 'local-tools.ps1')

$mysql = Resolve-LocalMysqlTool mysql.exe
$masterAdmin = Join-Path $runtimeRoot 'mysql-admin.local.ini'
$slaveAdmin = Join-Path $clusterRoot 'mysql-slave-admin.local.ini'
$slaveDescriptor = Join-Path $clusterRoot 'slave.local.json'
$overlay = Join-Path $clusterRoot 'application-cluster.local.yaml'
$failed = $false
function Pass([string]$Message) { Write-Host "[ OK ] $Message" -ForegroundColor Green }
function Warn([string]$Message) { Write-Host "[WARN] $Message" -ForegroundColor Yellow }
function Fail([string]$Message) { Write-Host "[FAIL] $Message" -ForegroundColor Red; $script:failed = $true }
function Invoke-MySql([string]$OptionsFile, [string]$Sql, [switch]$Vertical) {
    $mysqlArgs = @("--defaults-extra-file=$OptionsFile", '--batch', '--skip-column-names')
    if ($Vertical) { $mysqlArgs = @("--defaults-extra-file=$OptionsFile", '--vertical') }
    $output = & $mysql @mysqlArgs "--execute=$Sql" 2>&1
    return @{ ExitCode = $LASTEXITCODE; Output = $output }
}

foreach ($required in @($masterAdmin, $slaveAdmin, $slaveDescriptor, $overlay, (Join-Path $clusterRoot 'load-balancer.json'))) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        Fail "缺少运行文件：$required"
    }
}
if (-not (Test-Path -LiteralPath $slaveDescriptor -PathType Leaf) -or -not (Test-Path -LiteralPath $overlay -PathType Leaf)) {
    Write-Host '请先完成主从配置并启动本地集群。'
    exit 1
}

# 1. Replication health and read-only server flags.
$slavePort = (Get-Content -LiteralPath $slaveDescriptor -Raw | ConvertFrom-Json).Port
$replica = Invoke-MySql $slaveAdmin 'SHOW REPLICA STATUS' -Vertical
$statusText = ($replica.Output -join "`n")
$ioRunning = $statusText -match '(?m)^[ \t]*Replica_IO_Running:[ \t]*Yes[ \t]*\r?$'
$sqlRunning = $statusText -match '(?m)^[ \t]*Replica_SQL_Running:[ \t]*Yes[ \t]*\r?$'
$caughtUp = $statusText -match '(?m)^[ \t]*Seconds_Behind_Source:[ \t]*0[ \t]*\r?$'
if ($ioRunning -and $sqlRunning -and $caughtUp) {
    Pass "主从复制正常：Replica_IO_Running=Yes, Replica_SQL_Running=Yes, Seconds_Behind_Source=0"
} else {
    Fail '主从复制未处于预期状态（检查 SHOW REPLICA STATUS 的 IO/SQL 线程与延迟）。'
}
$slaveFlags = Invoke-MySql $slaveAdmin 'SELECT @@server_id, @@read_only, @@super_read_only;'
if ((($slaveFlags.Output -join ' ').Trim()) -eq '2 1 1') {
    Pass '从库 server_id=2，read_only=1，super_read_only=1。'
} else {
    Fail "从库只读参数不符合预期：$($slaveFlags.Output -join ' ')"
}
$masterFlags = Invoke-MySql $masterAdmin 'SELECT @@server_id, @@log_bin, @@gtid_mode;'
if ((($masterFlags.Output -join ' ').Trim()) -eq '1 1 ON') {
    Pass '主库 server_id=1，log_bin=ON，gtid_mode=ON。'
} else {
    Fail "主库复制参数不符合预期：$($masterFlags.Output -join ' ')"
}

# 2. Least-privilege replica account.
$secrets = Get-Content -LiteralPath (Join-Path $runtimeRoot 'secrets.local.json') -Raw | ConvertFrom-Json
$roOptions = Join-Path $clusterRoot 'verify-readonly.local.ini'
try {
    "[client]`nhost=127.0.0.1`nport=$slavePort`nprotocol=TCP`nuser=$($secrets.DbReadonlyUsername)`npassword=$($secrets.DbReadonlyPassword)`ndefault-character-set=utf8mb4" |
        Set-Content -LiteralPath $roOptions -Encoding utf8NoBOM
    $read = Invoke-MySql $roOptions 'SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = ''yudao_mes'';'
    $grants = Invoke-MySql $roOptions 'SHOW GRANTS FOR CURRENT_USER();'
    $grantText = ($grants.Output -join "`n")
    if ($read.ExitCode -eq 0 -and $grantText -match 'SELECT' -and $grantText -notmatch 'INSERT|UPDATE|DELETE|ALL PRIVILEGES') {
        Pass "只读账号 $($secrets.DbReadonlyUsername) 可连接从库且仅授予 SELECT。"
    } else {
        Fail '只读账号无法连接或权限过宽（检查 SHOW GRANTS）。'
    }
} finally {
    Remove-Item -LiteralPath $roOptions -Force -ErrorAction SilentlyContinue
}

# 3. Spring overlay and recent routing decisions.
$overlayText = Get-Content -LiteralPath $overlay -Raw
if ($overlayText -match "(?m)^\s*url:\s*'jdbc:mysql://127\.0\.0\.1:$slavePort/" -and
    $overlayText -match '(?m)^\s*username:\s*''yudao_mes_(ro|read)' -and
    $overlayText -match 'com\.baomidou\.dynamic\.datasource:\s*debug') {
    Pass "Spring 从库覆盖配置存在（端口 $slavePort，使用只读账号，已开启路由调试日志）。"
} else {
    Fail 'application-cluster.local.yaml 未指向预期的从库端口/只读账号，或未开启路由调试日志。'
}
$logPaths = @((Join-Path $runtimeRoot 'logs\yudao-mes.log'), (Join-Path $clusterRoot 'logs\yudao-mes-node2.log'))
$slaveHits = 0; $primaryHits = 0
foreach ($logPath in $logPaths) {
    if (-not (Test-Path -LiteralPath $logPath -PathType Leaf)) { continue }
    $slaveHits += @(Select-String -LiteralPath $logPath -SimpleMatch 'switch to the datasource named [slave]' -ErrorAction SilentlyContinue).Count
    $primaryHits += @(Select-String -LiteralPath $logPath -SimpleMatch 'switch to the primary datasource' -ErrorAction SilentlyContinue).Count
}
if ($slaveHits -gt 0) {
    Pass "应用日志中读取路由到 slave 的切换记录：$slaveHits 次；回退到 primary 的记录：$primaryHits 次。"
} else {
    Warn '尚未在日志中看到 slave 路由记录；请先在页面打开工单/任务/物料等列表接口，再重跑本脚本。'
}

# 4. Nginx gateway distribution.
$gateway = 'http://127.0.0.1:8088'
$algorithm = 'unknown'
$lbStatePath = Join-Path $clusterRoot 'load-balancer.json'
if (Test-Path -LiteralPath $lbStatePath) {
    try { $algorithm = (Get-Content -LiteralPath $lbStatePath -Raw | ConvertFrom-Json).Algorithm } catch { }
}
$marker = [Guid]::NewGuid().ToString('N')
$okRequests = 0
for ($i = 0; $i -lt $Requests; $i++) {
    try {
        $response = Invoke-RestMethod -Uri "$gateway/admin-api/system/tenant/get-by-website?website=127.0.0.1:5173&verify=$marker" -TimeoutSec 5
        if ($response.code -eq 0) { $okRequests++ }
    } catch { }
}
if ($okRequests -gt 0) {
    Pass "经 Nginx 网关成功发送 $okRequests/$Requests 个只读请求（算法：$algorithm）。"
} else {
    Fail '经 Nginx 网关发送请求失败；请确认 start-load-balancer.ps1 正在运行。'
}
Start-Sleep -Milliseconds 500
$accessLog = Join-Path $clusterRoot 'nginx\logs\fazemes-access.log'
if (Test-Path -LiteralPath $accessLog -PathType Leaf) {
    $lines = @(Select-String -LiteralPath $accessLog -SimpleMatch "verify=$marker" -ErrorAction SilentlyContinue)
    $upstreams = @()
    foreach ($line in $lines) {
        $match = [regex]::Match($line.Line, 'upstream=([^\s,]+)')
        if ($match.Success) { $upstreams += $match.Groups[1].Value }
    }
    if ($upstreams.Count -gt 0) {
        $summary = ($upstreams | Group-Object | Sort-Object Name | ForEach-Object { "$($_.Name)x$($_.Count)" }) -join ', '
        Pass "Nginx 上游分布：$summary"
        if ($algorithm -eq 'ip-hash') {
            Write-Host '       ip-hash：同一客户端 IP 的请求应落在固定后端（本次来自 127.0.0.1）。'
        } elseif ($algorithm -eq 'round-robin' -or $algorithm -eq 'least-conn') {
            Write-Host '       轮询/最少连接：连续请求通常会在两个后端之间分布；请结合上面的 upstream 字段核对。'
        }
    } else {
        Warn '访问日志中未找到本次验证请求的 upstream 记录（确认 Nginx 已启动并写入 fazemes-access.log）。'
    }
} else {
    Warn '未找到 Nginx 访问日志。'
}

# 5. Gateway security headers.
try {
    $page = Invoke-WebRequest -Uri "$gateway/" -TimeoutSec 5 -UseBasicParsing
    $headers = $page.Headers
    $checks = @('X-Content-Type-Options', 'X-Frame-Options', 'Referrer-Policy', 'Permissions-Policy')
    $missing = @($checks | Where-Object { -not $headers[$_] })
    if ($missing.Count -eq 0) {
        Pass 'Nginx 已返回基础安全响应头：X-Content-Type-Options / X-Frame-Options / Referrer-Policy / Permissions-Policy。'
    } else {
        Warn "Nginx 响应缺少安全头：$($missing -join ', ')"
    }
} catch {
    Warn '无法读取 Nginx 首页响应头。'
}

if ($failed) { Write-Host ''; Write-Host '验收存在失败项，请按上面的 [FAIL] 修复后重测。' -ForegroundColor Red; exit 1 }
Write-Host ''; Write-Host '验收通过：复制、只读账号、数据源覆盖和网关检查均正常。' -ForegroundColor Green
exit 0
