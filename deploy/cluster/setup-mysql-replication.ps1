#requires -Version 7.0
<#
.SYNOPSIS
Create a local MySQL GTID replica for the managed FazeMES development database.

.DESCRIPTION
The script stops the managed local services, restarts the existing master with binary
logging and GTID enabled, initialises or reuses a managed replica at
.runtime/cluster/mysql-slave, and configures GTID auto-position replication.
It writes the read-only datasource overlay used by the backend and leaves the two
MySQL processes running. It never imports or overwrites application seed data.

Re-run after "重置业务数据并保留配置" because rebuilding the master database breaks
the replication position; use -ReinitializeReplica to re-clone the replica first.
#>
[CmdletBinding()]
param(
    [int]$SlavePort = 3309,
    [switch]$ReinitializeReplica,
    [string]$MysqlServer,
    [string]$MysqlClient,
    [string]$Mysqldump
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$runtimeRoot = Join-Path $projectRoot '.runtime'
. (Join-Path (Split-Path -Parent $PSScriptRoot) 'local-tools.ps1')
if (-not $MysqlServer) { $MysqlServer = Resolve-LocalMysqlTool mysqld.exe }
if (-not $MysqlClient) { $MysqlClient = Resolve-LocalMysqlTool mysql.exe }
if (-not $Mysqldump) { $Mysqldump = Resolve-LocalMysqlTool mysqldump.exe }

$secretsPath = Join-Path $runtimeRoot 'secrets.local.json'
$masterAdminOptions = Join-Path $runtimeRoot 'mysql-admin.local.ini'
$masterData = Join-Path $runtimeRoot 'mysql\data'
$clusterRoot = Join-Path $runtimeRoot 'cluster'
$clusterSecretsPath = Join-Path $clusterRoot 'secrets.local.json'
$slaveRoot = Join-Path $clusterRoot 'mysql-slave'
$slaveData = Join-Path $slaveRoot 'data'
$slaveAdminOptions = Join-Path $clusterRoot 'mysql-slave-admin.local.ini'
$clusterConfigPath = Join-Path $clusterRoot 'application-cluster.local.yaml'
$slaveConfigPath = Join-Path $clusterRoot 'slave.local.json'
$dumpPath = Join-Path $clusterRoot 'initial-replica.sql'

function Test-LocalPort([int]$Port) {
    $socket = [Net.Sockets.TcpClient]::new()
    try { return $socket.ConnectAsync('127.0.0.1', $Port).Wait(500) -and $socket.Connected }
    catch { return $false } finally { $socket.Dispose() }
}
function Wait-LocalPort([string]$Name, [int]$Port) {
    for ($attempt = 0; $attempt -lt 120; $attempt++) {
        if (Test-LocalPort $Port) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "$Name did not start on port $Port; check .runtime/logs."
}
function Start-QuotedProcess([string]$FilePath, [string[]]$Arguments, [string]$WorkingDirectory,
                             [string]$StdOut, [string]$StdErr) {
    $quoted = @($Arguments | ForEach-Object { if ($_ -match '\s') { '"' + $_ + '"' } else { $_ } })
    return Start-Process -FilePath $FilePath -ArgumentList $quoted -WorkingDirectory $WorkingDirectory `
        -WindowStyle Hidden -PassThru -RedirectStandardOutput $StdOut -RedirectStandardError $StdErr
}
function Invoke-Mysql([string]$Sql, [string]$OptionsFile, [switch]$AnonymousRoot, [int]$Port = 0) {
    if ($AnonymousRoot) {
        $output = & $MysqlClient --no-defaults --protocol=TCP --host=127.0.0.1 "--port=$Port" --user=root "--execute=$Sql" 2>&1
    } else {
        $output = & $MysqlClient "--defaults-extra-file=$OptionsFile" --batch --skip-column-names "--execute=$Sql" 2>&1
    }
    if ($LASTEXITCODE -ne 0) { throw "MySQL command failed: $($output -join [Environment]::NewLine)" }
    return $output
}
function Get-ReplicaStatus([string]$OptionsFile) {
    $output = & $MysqlClient "--defaults-extra-file=$OptionsFile" --vertical --execute="SHOW REPLICA STATUS" 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Cannot read replica status: $($output -join [Environment]::NewLine)" }
    return ($output -join "`n")
}
function Get-SqlUserName([string]$Value, [string]$Field) {
    if ($Value -notmatch '^[A-Za-z0-9_]+$') { throw "$Field contains unsupported characters." }
    return $Value
}
function New-LocalSecret([int]$Bytes = 24) {
    return [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes($Bytes)).ToLowerInvariant()
}

# ---------------------------------------------------------------------------
# Validate the existing local runtime before interrupting any service.
# ---------------------------------------------------------------------------
foreach ($required in @($secretsPath, $masterAdminOptions, (Join-Path $masterData 'auto.cnf'))) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Local runtime prerequisite missing: $required. Initialize and start the local application first."
    }
}
$secrets = Get-Content -LiteralPath $secretsPath -Raw | ConvertFrom-Json -AsHashtable
$masterPort = [int]$secrets.MysqlPort
if ($masterPort -lt 1 -or $masterPort -gt 65535 -or $SlavePort -lt 1 -or $SlavePort -gt 65535 -or $SlavePort -eq $masterPort) {
    throw 'Master and replica ports must be valid and different.'
}
$dbUser = Get-SqlUserName $secrets.DbUsername 'DbUsername'
$secretsChanged = $false
if (-not $secrets.DbReadonlyUsername) {
    $secrets.DbReadonlyUsername = 'yudao_mes_ro'
    $secretsChanged = $true
}
$roUser = Get-SqlUserName $secrets.DbReadonlyUsername 'DbReadonlyUsername'
if (-not $secrets.DbReadonlyPassword) {
    $secrets.DbReadonlyPassword = New-LocalSecret
    $secretsChanged = $true
}
if ($secretsChanged) { $secrets | ConvertTo-Json | Set-Content -LiteralPath $secretsPath -Encoding utf8NoBOM }

New-Item -ItemType Directory -Force -Path $clusterRoot, (Join-Path $clusterRoot 'mysql-slave'), (Join-Path $runtimeRoot 'logs') | Out-Null
if (Test-Path -LiteralPath $clusterSecretsPath) {
    $clusterSecrets = Get-Content -LiteralPath $clusterSecretsPath -Raw | ConvertFrom-Json -AsHashtable
} else {
    $clusterSecrets = @{}
}
if (-not $clusterSecrets.SlaveRootPassword) { $clusterSecrets.SlaveRootPassword = New-LocalSecret }
if (-not $clusterSecrets.ReplicationUser) { $clusterSecrets.ReplicationUser = 'yudao_repl' }
$clusterSecrets.ReplicationUser = Get-SqlUserName $clusterSecrets.ReplicationUser 'ReplicationUser'
# MySQL 8 limits the replication source password to 32 characters.
if (-not $clusterSecrets.ReplicationPassword -or $clusterSecrets.ReplicationPassword.Length -gt 32) {
    $clusterSecrets.ReplicationPassword = New-LocalSecret -Bytes 16
}
$clusterSecrets | ConvertTo-Json | Set-Content -LiteralPath $clusterSecretsPath -Encoding utf8NoBOM

# Only delete the replica copy after proving the path is the dedicated cluster data directory.
$slaveRootFull = [IO.Path]::GetFullPath($slaveRoot)
$slaveDataFull = [IO.Path]::GetFullPath($slaveData)
if (-not $slaveDataFull.StartsWith($slaveRootFull + [IO.Path]::DirectorySeparatorChar)) {
    throw 'Refusing to manage a replica data path outside .runtime/cluster/mysql-slave.'
}
$masterArgs = Get-LocalMysqlServerArguments -DataDir $masterData -Port $masterPort -ServerId 1 `
    -LogError (Join-Path $runtimeRoot 'logs\mysql-error.log')
$slaveArgs = Get-LocalMysqlServerArguments -DataDir $slaveData -Port $SlavePort -ServerId 2 -Replica `
    -LogError (Join-Path $runtimeRoot 'logs\mysql-slave-error.log')

$maintenanceLease = Enter-LocalMaintenanceLock -ProjectRoot $projectRoot
try {
    Write-Host 'Stopping managed FazeMES services before changing MySQL replication settings...'
    & (Join-Path $projectRoot 'deploy\stop-local.ps1')

    # Remove the old replica copy only after its process has stopped and the path was
    # validated above (outside the data directory itself).
    if ($ReinitializeReplica -and (Test-Path -LiteralPath $slaveData)) {
        Remove-Item -LiteralPath $slaveData -Recurse -Force
    }

    if (Test-LocalPort $masterPort) { throw "Port $masterPort is still occupied; the master was not restarted." }
    if (Test-LocalPort $SlavePort) { throw "Replica port $SlavePort is occupied by another process; it was not changed." }

    # 1. Start the existing master with binlog + GTID flags.
    $masterProcess = Start-QuotedProcess $MysqlServer $masterArgs $runtimeRoot `
        (Join-Path $runtimeRoot 'logs\mysql.stdout.log') (Join-Path $runtimeRoot 'logs\mysql.stderr.log')
    Set-Content -LiteralPath (Join-Path $runtimeRoot 'mysql.pid') -Value $masterProcess.Id
    Wait-LocalPort 'mysql' $masterPort
    if ($masterProcess.HasExited) { throw 'MySQL master exited during startup; check .runtime/logs/mysql-error.log.' }
    $masterProbe = Invoke-Mysql 'SELECT @@server_id, @@log_bin, @@gtid_mode;' $masterAdminOptions
    if (($masterProbe -join ' ').Trim() -notmatch '^1\s+1\s+ON$') {
        throw "Master is not running with server_id=1, log_bin=ON and gtid_mode=ON: $($masterProbe -join ' ')"
    }

    # 2. Initialise and start the replica.
    $newSlave = -not (Test-Path -LiteralPath (Join-Path $slaveData 'auto.cnf'))
    if ($newSlave) {
        if ((Test-Path -LiteralPath $slaveData) -and @(Get-ChildItem -LiteralPath $slaveData -Force).Count -gt 0) {
            throw 'Replica data directory is nonempty but incomplete. Rerun with -ReinitializeReplica.'
        }
        New-Item -ItemType Directory -Force -Path $slaveData | Out-Null
        & $MysqlServer --no-defaults --initialize-insecure "--datadir=$slaveData" --console *> (Join-Path $runtimeRoot 'logs\mysql-slave-init.log')
        if ($LASTEXITCODE -ne 0) { throw 'Replica initialization failed; check .runtime/logs/mysql-slave-init.log.' }
        # A freshly initialized data directory has no password; discard any stale client options.
        if (Test-Path -LiteralPath $slaveAdminOptions) { Remove-Item -LiteralPath $slaveAdminOptions -Force }
    }
    $slaveProcess = Start-QuotedProcess $MysqlServer $slaveArgs $runtimeRoot `
        (Join-Path $runtimeRoot 'logs\mysql-slave.stdout.log') (Join-Path $runtimeRoot 'logs\mysql-slave.stderr.log')
    Set-Content -LiteralPath (Join-Path $runtimeRoot 'mysql-slave.pid') -Value $slaveProcess.Id
    Wait-LocalPort 'mysql-slave' $SlavePort
    if ($slaveProcess.HasExited) { throw 'MySQL replica exited during startup; check .runtime/logs/mysql-slave-error.log.' }

    if (-not (Test-Path -LiteralPath $slaveAdminOptions)) {
        # A freshly initialized data directory has root@localhost with no password.
        $escape = $clusterSecrets.SlaveRootPassword.Replace("'", "''")
        Invoke-Mysql "ALTER USER 'root'@'localhost' IDENTIFIED BY '$escape';" -AnonymousRoot -Port $SlavePort
        "[client]`nhost=127.0.0.1`nport=$SlavePort`nprotocol=TCP`nuser=root`npassword=$($clusterSecrets.SlaveRootPassword)`ndefault-character-set=utf8mb4" |
            Set-Content -LiteralPath $slaveAdminOptions -Encoding utf8NoBOM
    }
    $slaveServerProbe = Invoke-Mysql 'SELECT @@server_id, @@read_only;' $slaveAdminOptions
    if (($slaveServerProbe -join ' ').Trim() -notmatch '^2\s+1$') { throw 'Replica is not server_id=2 in read_only mode.' }

    # 3. Decide whether this is a clone or an existing configured replica.
    $replicaStatus = Get-ReplicaStatus $slaveAdminOptions
    $hasSource = $replicaStatus -match '(?m)^[ \t]*Source_Host:[ \t]*\S+'
    $isClone = $newSlave -or $ReinitializeReplica
    if (-not $isClone -and -not $hasSource) {
        throw 'Replica data exists but no replication source is configured. Rerun with -ReinitializeReplica to re-clone it.'
    }
    if (-not $isClone) {
        if ($replicaStatus -notmatch "(?m)^[ \t]*Source_Host:[ \t]*127\.0\.0\.1[ \t]*\r?$" -or
            $replicaStatus -notmatch "(?m)^[ \t]*Source_Port:[ \t]*$masterPort[ \t]*\r?$") {
            throw 'Replica is configured for a different master. Rerun with -ReinitializeReplica.'
        }
    }

    # 4. Clone the master database before creating post-snapshot accounts/events.
    if ($isClone) {
        Write-Host 'Taking a consistent GTID snapshot of yudao_mes for the replica...'
        $dumpOutput = & $Mysqldump "--defaults-extra-file=$masterAdminOptions" --single-transaction `
            --set-gtid-purged=ON --routines --events --triggers --hex-blob --databases yudao_mes `
            "--result-file=$dumpPath" 2>&1
        if ($LASTEXITCODE -ne 0) { throw "mysqldump failed: $($dumpOutput -join [Environment]::NewLine)" }
        Write-Host 'Importing the snapshot into the replica...'
        $importOutput = & $MysqlClient "--defaults-extra-file=$slaveAdminOptions" --default-character-set=utf8mb4 `
            "--execute=source $($dumpPath.Replace('\','/'))" 2>&1
        if ($LASTEXITCODE -ne 0) { throw "Replica snapshot import failed: $($importOutput -join [Environment]::NewLine)" }
    }

    # 5. Least-privilege accounts on the master. CREATE IF NOT EXISTS keeps reruns stable;
    #    on a fresh clone these post-snapshot events are replicated to the replica.
    $roPassword = $secrets.DbReadonlyPassword.Replace("'", "''")
    $replPassword = $clusterSecrets.ReplicationPassword.Replace("'", "''")
    $roAccountSql = @"
CREATE USER IF NOT EXISTS '$roUser'@'127.0.0.1' IDENTIFIED BY '$roPassword';
CREATE USER IF NOT EXISTS '$roUser'@'localhost' IDENTIFIED BY '$roPassword';
GRANT SELECT ON yudao_mes.* TO '$roUser'@'127.0.0.1';
GRANT SELECT ON yudao_mes.* TO '$roUser'@'localhost';
"@
    $replAccountSql = @"
CREATE USER IF NOT EXISTS '$($clusterSecrets.ReplicationUser)'@'127.0.0.1' IDENTIFIED BY '$replPassword';
CREATE USER IF NOT EXISTS '$($clusterSecrets.ReplicationUser)'@'localhost' IDENTIFIED BY '$replPassword';
GRANT REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO '$($clusterSecrets.ReplicationUser)'@'127.0.0.1';
GRANT REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO '$($clusterSecrets.ReplicationUser)'@'localhost';
"@
    Invoke-Mysql ($roAccountSql + $replAccountSql) $masterAdminOptions | Out-Null

    # 6. Configure and start replication.
    if ($isClone) {
        $sourceSql = @"
CHANGE REPLICATION SOURCE TO SOURCE_HOST='127.0.0.1', SOURCE_PORT=$masterPort,
  SOURCE_USER='$($clusterSecrets.ReplicationUser)', SOURCE_PASSWORD='$replPassword',
  SOURCE_AUTO_POSITION=1, GET_SOURCE_PUBLIC_KEY=1, SOURCE_CONNECT_RETRY=5;
"@
        Invoke-Mysql $sourceSql $slaveAdminOptions | Out-Null
        Invoke-Mysql 'START REPLICA;' $slaveAdminOptions | Out-Null
    } else {
        $running = (Get-ReplicaStatus $slaveAdminOptions)
        if ($running -notmatch '(?m)^[ \t]*Replica_IO_Running:[ \t]*Yes[ \t]*\r?$' -or
            $running -notmatch '(?m)^[ \t]*Replica_SQL_Running:[ \t]*Yes[ \t]*\r?$') {
            Invoke-Mysql 'START REPLICA;' $slaveAdminOptions | Out-Null
        }
    }

    $replicating = $false
    for ($attempt = 0; $attempt -lt 120; $attempt++) {
        $status = Get-ReplicaStatus $slaveAdminOptions
        $ioOk = $status -match '(?m)^[ \t]*Replica_IO_Running:[ \t]*Yes[ \t]*\r?$'
        $sqlOk = $status -match '(?m)^[ \t]*Replica_SQL_Running:[ \t]*Yes[ \t]*\r?$'
        $caughtUp = $status -match '(?m)^[ \t]*Seconds_Behind_Source:[ \t]*0[ \t]*\r?$'
        if ($ioOk -and $sqlOk -and $caughtUp) { $replicating = $true; break }
        Start-Sleep -Milliseconds 500
    }
    if (-not $replicating) {
        $status = Get-ReplicaStatus $slaveAdminOptions
        $ioError = ([regex]::Match($status, '(?m)^[ \t]*Last_IO_Error:[ \t]*(.*)$')).Groups[1].Value
        $sqlError = ([regex]::Match($status, '(?m)^[ \t]*Last_SQL_Error:[ \t]*(.*)$')).Groups[1].Value
        throw "Replication did not become healthy. IO: $ioError; SQL: $sqlError"
    }

    # The replica snapshot predates accounts that already existed before the dump, so make
    # sure the read-only account exists locally as well. Replication is caught up, so this
    # cannot race a pending CREATE USER event.
    Invoke-Mysql $roAccountSql $slaveAdminOptions | Out-Null
    Invoke-Mysql 'SET GLOBAL super_read_only=ON;' $slaveAdminOptions | Out-Null

    # 7. Persist the descriptor used by the local startup scripts and the Spring overlay.
    $jdbcSuffix = '?useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&nullCatalogMeansCurrent=true&rewriteBatchedStatements=true'
    $overlay = @"
# Generated by deploy/cluster/setup-mysql-replication.ps1. Do not commit (it contains a password).
spring:
  datasource:
    dynamic:
      datasource:
        slave:
          lazy: true
          url: 'jdbc:mysql://127.0.0.1:$SlavePort/yudao_mes$jdbcSuffix'
          username: '$roUser'
          password: '$($secrets.DbReadonlyPassword)'
logging:
  level:
    com.baomidou.dynamic.datasource: debug
"@
    $overlay | Set-Content -LiteralPath $clusterConfigPath -Encoding utf8NoBOM
    @{ Port = $SlavePort; DataDir = $slaveData; MasterPort = $masterPort } |
        ConvertTo-Json | Set-Content -LiteralPath $slaveConfigPath -Encoding utf8NoBOM
    if (Test-Path -LiteralPath $dumpPath) { Remove-Item -LiteralPath $dumpPath -Force }
}
finally {
    Exit-LocalMaintenanceLock -Lease $maintenanceLease
}
Write-Host 'Replica ready on port ' $SlavePort '; yudao_mes_ro has SELECT only.'
Write-Host 'Master and replica are running. Start the application with 普通启动.cmd or deploy\resume-local.ps1.'
