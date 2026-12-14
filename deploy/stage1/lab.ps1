#requires -Version 7.4
[CmdletBinding()]
param([ValidateSet('start','stop','save','restore')][string]$Action='start', [switch]$KeepAlive)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$lab = Join-Path $root '.runtime\stage1'
$src = Join-Path $lab 'src'
$jar = "$src\backend\yudao-server\target\yudao-server.jar"
$mysql = (Get-Command mysql.exe).Source
$client = @("--defaults-file=$lab\s1.ini",'--protocol=tcp','--host=127.0.0.1','--port=3325','--user=s1','fazemes_stage1')
$ports = [ordered]@{mysql=3325; redis=6395; backend=48085; frontend=5185}
foreach ($dir in "$root\.runtime",$lab,"$lab\mysql","$lab\redis") {
    if ((Test-Path -LiteralPath $dir) -and ((Get-Item -LiteralPath $dir).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Refusing a redirected data directory: $dir"
    }
}

function Test-LabPort([int]$Port) {
    $socket = [Net.Sockets.TcpClient]::new()
    try { return $socket.ConnectAsync('127.0.0.1',$Port).Wait(350) -and $socket.Connected }
    catch { return $false } finally { $socket.Dispose() }
}

function Assert-LabDatabase {
    $info = & $mysql @client -N -B --raw -e "SELECT @@port, DATABASE(), @@datadir"
    $expected = [IO.Path]::GetFullPath("$lab\mysql")
    if ($LASTEXITCODE -or !$info -or $info.TrimEnd('\') -ne "3325`tfazemes_stage1`t$expected") {
        throw 'Unexpected database or data directory. Refusing to write.'
    }
}

function Start-LabService($Name, $Exe, [string[]]$Arguments, $Directory=$lab, $Environment=@{}) {
    $quoted = $Arguments | ForEach-Object { '"' + $_ + '"' }
    $process = Start-Process -FilePath $Exe -ArgumentList $quoted -WorkingDirectory $Directory -Environment $Environment `
        -WindowStyle Hidden -RedirectStandardOutput "$lab\$Name.out.log" -RedirectStandardError "$lab\$Name.err.log" -PassThru
    $process.Id | Set-Content -LiteralPath "$lab\$Name.pid"
    for ($i=0; $i -lt 480; $i++) {
        if ($process.HasExited) { throw "$Name exited ($($process.ExitCode)). See $lab\$Name.err.log and $Name.out.log" }
        if (Test-LabPort $ports[$Name]) { Write-Host "$Name on 127.0.0.1:$($ports[$Name]) (PID $($process.Id))"; return }
        Start-Sleep -Milliseconds 600
    }
    throw "$Name did not start. See $lab"
}

if ($Action -eq 'stop') {
    foreach ($name in 'frontend','backend','redis','mysql') {
        if (!(Test-Path "$lab\$name.pid")) { continue }
        $id = [int](Get-Content "$lab\$name.pid" -Raw)
        $proc = Get-Process -Id $id -ErrorAction SilentlyContinue
        if (!$proc) { continue }
        if (!$proc.CommandLine -or !$proc.CommandLine.Contains("$lab\")) { throw "Unverified $name process $id" }
        if ($name -eq 'mysql') {
            Assert-LabDatabase
            & mysqladmin.exe "--defaults-file=$lab\root.ini" --host=127.0.0.1 --port=3325 --user=root shutdown
            if ($LASTEXITCODE) { throw 'MySQL shutdown failed' }
        } else {
            # This Redis instance is memory-only. The app and Vite have no shared processes.
            Stop-Process -InputObject $proc
        }
        if (!$proc.WaitForExit(20000)) { throw "$name still running" }
        Write-Host "Stopped $name ($id)"
    }
    return
}

$snapshot = "$lab\baseline.sql"
if ($Action -eq 'save') {
    Assert-LabDatabase
    if (Test-Path $snapshot) { throw 'Baseline already exists. Preserve the original snapshot.' }
    $sessions = & $mysql @client -N -e 'SELECT (SELECT COUNT(*) FROM system_oauth2_access_token WHERE deleted=0)+(SELECT COUNT(*) FROM system_oauth2_refresh_token WHERE deleted=0)'
    if ($LASTEXITCODE -or $sessions -ne '0') { throw 'Sign out of the test users before saving.' }
    # Logout is a soft delete. Save table definitions but never persist session rows in the baseline.
    $dump = @("--defaults-file=$lab\s1.ini",'--host=127.0.0.1','--port=3325','--user=s1','--single-transaction',
              '--no-tablespaces','--set-gtid-purged=OFF','--hex-blob','--default-character-set=utf8mb4')
    & mysqldump.exe @dump --no-data "--result-file=$snapshot.part" fazemes_stage1
    if ($LASTEXITCODE) { throw 'Schema snapshot failed' }
    & mysqldump.exe @dump --no-create-info --skip-triggers --ignore-table=fazemes_stage1.system_oauth2_access_token `
        --ignore-table=fazemes_stage1.system_oauth2_refresh_token "--result-file=$snapshot.data" fazemes_stage1
    if ($LASTEXITCODE) { throw 'Snapshot failed' }
    $stream = [IO.File]::OpenWrite("$snapshot.part")
    try {
        $stream.Position = $stream.Length
        $stream.Write([IO.File]::ReadAllBytes("$snapshot.data"))
    } finally { $stream.Dispose() }
    Rename-Item -LiteralPath "$snapshot.part" -NewName 'baseline.sql'
    (Get-FileHash $snapshot).Hash | Set-Content "$snapshot.sha256"
    Remove-Item -LiteralPath "$snapshot.data"
    return
}

foreach ($port in $ports.Values) {
    if (Test-LabPort $port) { throw "Port $port in use. Stop only your own stage1 processes first." }
}
if ($Action -eq 'restore') {
    if (!(Test-Path "$lab\mysql\auto.cnf") -or !(Test-Path "$snapshot.sha256") -or
        (Get-FileHash $snapshot).Hash -ne (Get-Content "$snapshot.sha256")) { throw 'Missing lab or damaged baseline.' }
}
if (!(Test-Path "$lab\accounts.local.json")) {
    & python -X utf8 "$PSScriptRoot\prepare.py"
    if ($LASTEXITCODE) { throw 'Stage 1 preparation failed' }
}
if (!(Test-Path $jar)) {
    & "$root\.runtime\tools\apache-maven-3.9.11\bin\mvn.cmd" -o -s "$src\deploy\maven-local-settings.xml" `
        -B -ntp -f "$src\backend\pom.xml" -pl yudao-server -am package -DskipTests *> "$lab\maven.log"
    if ($LASTEXITCODE) { throw "Build failed. See $lab\maven.log" }
}
if (!(Test-Path "$src\frontend\node_modules")) {
    New-Item -ItemType Junction -Path "$src\frontend\node_modules" -Target "$root\frontend\node_modules" | Out-Null
}

$fresh = !(Test-Path "$lab\mysql\auto.cnf")
$options = @('--no-defaults',"--datadir=$lab\mysql",'--bind-address=127.0.0.1','--port=3325','--mysqlx=0',
             '--skip-log-bin','--event-scheduler=OFF','--secure-file-priv=NULL','--character-set-server=utf8mb4',
             '--collation-server=utf8mb4_unicode_ci',"--log-error=$lab\mysql.log")
if ($fresh) {
    if (Test-Path "$lab\mysql") { throw 'Incomplete data directory. No overwrite.' }
    & mysqld.exe --no-defaults --initialize-insecure "--datadir=$lab\mysql" --console *> "$lab\init.log"
    if ($LASTEXITCODE) { throw "MySQL init failed. See $lab\init.log" }
    $options += "--init-file=$lab\init.sql"
}
Start-LabService mysql mysqld.exe $options
Assert-LabDatabase
if ($fresh -or $Action -eq 'restore') {
    $file = if ($fresh) { "$lab\seed.sql" } else { $snapshot }
    $quoted = $client | ForEach-Object { '"' + $_ + '"' }
    if (Test-Path "$lab\imported") { Clear-Content -LiteralPath "$lab\imported" }
    $import = Start-Process -FilePath $mysql -ArgumentList $quoted -WindowStyle Hidden -PassThru -Wait `
        -RedirectStandardInput $file -RedirectStandardError "$lab\import.err.log"
    if ($import.ExitCode) { throw "Import failed. See $lab\import.err.log" }
    'ok' | Set-Content "$lab\imported"
    if ($fresh) { Remove-Item -LiteralPath "$lab\seed.sql","$lab\init.sql" }
}
if (!(Test-Path "$lab\imported") -or (Get-Content "$lab\imported") -ne 'ok') { throw 'Unverified import. Check import.err.log' }
# The November operations backup predates the current app's scheduled cleanup table.
$tableCount = & $mysql @client -N -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='mes_face_cleanup'"
if ($LASTEXITCODE) { throw 'Schema probe failed' }
if ($tableCount -eq '0') {
    $migration = "$root\database\migrations\20261127_face_versions.sql"
    $result = Start-Process -FilePath $mysql -ArgumentList ($client | ForEach-Object { '"' + $_ + '"' }) -WindowStyle Hidden -PassThru -Wait `
        -RedirectStandardInput $migration -RedirectStandardError "$lab\migration.err.log"
    if ($result.ExitCode) { throw 'Local schema update failed' }
}
Start-LabService redis "$root\.runtime\redis-bin\redis-server.exe" @("$lab\redis.conf")
Start-LabService backend java.exe @('-Xms128m','-Xmx1250m','-Dfile.encoding=UTF-8','-Duser.timezone=Asia/Shanghai',
    '-jar',$jar,'--spring.profiles.active=stage1','--mes.dv.tasks.enabled=false')
Start-LabService frontend node.exe @("$src\frontend\node_modules\vite\bin\vite.js",'--config',"$src\frontend\stage1.config.ts",
    '--mode','env.local','--host','127.0.0.1','--port','5185','--strictPort') "$src\frontend" @{
    CI='true'; VITE_API_PROXY_TARGET='http://127.0.0.1:48085'; VITE_PORT='5185'; VITE_OPEN='false'
    VITE_APP_DEFAULT_LOGIN_USERNAME='stage1admin'; VITE_APP_DEFAULT_LOGIN_PASSWORD=''
}
$probe = 'http://127.0.0.1:5185/admin-api/system/tenant/get-by-website?website=127.0.0.1:5185'
if ((Invoke-RestMethod -NoProxy -Uri $probe -TimeoutSec 40).code -ne 0) { throw 'Proxy check failed' }
Write-Host "Stage 1: http://127.0.0.1:5185/mes/pro/work-order | build $(Get-Content "$lab\src.commit")"
if ($KeepAlive) { Wait-Process -Id ([int](Get-Content "$lab\backend.pid")) }
