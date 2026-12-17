#requires -Version 7.4
[CmdletBinding()]
param(
    [ValidateSet('start','restart','restart-backend','restart-frontend','restart-probe','stop','status','migrate','data','probe','retention','demo-start','demo-stop','model-start','model-stop')]
    [string]$Action='start',
    [switch]$KeepAlive,
    [switch]$LegacyDashboard,
    [ValidateRange(16, 10240)][int]$LogRollKiB=10240,
    [ValidateRange(1, 60000)][int]$SlowMs=1000
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/../..").Path
$lab = Join-Path $root '.runtime\ops'
$ports = [ordered]@{mysql=3326; redis=6396; demoRedis=6397; backend=48086; frontend=5186; opsModel=11586}
$ollama = (Get-Command ollama.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
$redisExe = "$root\.runtime\redis-bin\redis-server.exe"
$env:PYTHONDONTWRITEBYTECODE = '1'

function Invoke-OpsHelper([string]$Task) {
    $result = & python -B -X utf8 "$PSScriptRoot/prepare.py" $Task
    if ($LASTEXITCODE) { throw "Ops task failed: $Task. See $lab\logs" }
    return $result
}

function Test-OpsPort([int]$Port) {
    $socket = [Net.Sockets.TcpClient]::new()
    try { return $socket.ConnectAsync('127.0.0.1',$Port).Wait(350) -and $socket.Connected }
    catch { return $false } finally { $socket.Dispose() }
}

function Get-OpsProcess([string]$Name) {
    $file = "$lab\$Name.process.json"
    if (!(Test-Path -LiteralPath $file)) { return }
    $saved = Get-Content -LiteralPath $file -Raw | ConvertFrom-Json
    $proc = Get-Process -Id $saved.id -ErrorAction SilentlyContinue
    if (!$proc -or $proc.StartTime.ToUniversalTime().Ticks -ne $saved.start) { return }
    if ($Name -eq 'opsModel') {
        if (!$ollama -or $proc.Path -ne $ollama -or $proc.CommandLine -notmatch '\s"serve"$' -or
            !(Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort $ports.opsModel -State Listen -OwningProcess $proc.Id -ErrorAction SilentlyContinue)) {
            throw 'Cannot verify isolated model server and port'
        }
        return $proc
    }
    if (!$proc.CommandLine -or !$proc.CommandLine.Contains("$lab\")) { throw "Cannot verify $Name PID $($proc.Id)" }
    if ($Name -eq 'demoRedis' -and ($proc.Path -ne $redisExe -or
        !$proc.CommandLine.Contains('"' + "$lab\demo-redis.conf" + '"'))) { throw 'Unexpected demo process' }
    return $proc
}

function Start-OpsService($Name, $Exe, [string[]]$Arguments, $Directory=$lab, $Environment=@{}) {
    $running = Get-OpsProcess $Name
    if ($running) {
        if (($Name -eq 'backend' -and (!$running.CommandLine.Contains($jar) -or
            !$running.CommandLine.Contains("-Dfazemes.ops.benchmark-legacy=$($LegacyDashboard.IsPresent.ToString().ToLowerInvariant())"))) -or
            ($Name -eq 'frontend' -and !$running.CommandLine.Contains($ui))) {
            throw "$Name is running a different build. Run lab.ps1 restart to activate the selected sources."
        }
        if ($Name -eq 'probe') {
            if (!(Test-OpsHeartbeat)) { throw 'Probe heartbeat expired. Run lab.ps1 restart-probe.' }
            return
        }
        if (!(Test-OpsPort $ports[$Name])) { throw "$Name is not ready" }
        return
    }
    $quoted = $Arguments | ForEach-Object { '"' + $_ + '"' }
    $proc = Start-Process -FilePath $Exe -ArgumentList $quoted -WorkingDirectory $Directory -Environment $Environment `
        -WindowStyle Hidden -RedirectStandardOutput "$lab\logs\$Name.out.log" -RedirectStandardError "$lab\logs\$Name.err.log" -PassThru
    @{id=$proc.Id; start=$proc.StartTime.ToUniversalTime().Ticks} | ConvertTo-Json | Set-Content "$lab\$Name.process.json"
    for ($i=0; $i -lt 720; $i++) {
        if ($proc.HasExited) { throw "$Name exited ($($proc.ExitCode)). See $lab\logs" }
        if ($Name -eq 'probe') {
            if ((Test-OpsHeartbeat) -and (Get-Item "$lab\probe.heartbeat").LastWriteTimeUtc -ge $proc.StartTime.ToUniversalTime()) {
                Write-Host "Independent service probe (PID $($proc.Id))"
                return
            }
            Start-Sleep -Milliseconds 500
            continue
        }
        if (Test-OpsPort $ports[$Name]) { Write-Host "$Name on 127.0.0.1:$($ports[$Name]) (PID $($proc.Id))"; return }
        Start-Sleep -Milliseconds 500
    }
    throw "$Name did not start. See $lab\logs"
}

function Test-OpsHeartbeat {
    return (Test-Path "$lab\probe.heartbeat") -and
        ((Get-Date).ToUniversalTime() - (Get-Item "$lab\probe.heartbeat").LastWriteTimeUtc).TotalSeconds -lt 20
}

function Start-OpsProbe {
    Start-OpsService probe (Get-Command python.exe).Source @('-B','-X','utf8',"$PSScriptRoot\probe.py","$lab\.")
}

function Stop-OpsApp([string]$Name) {
    $proc = Get-OpsProcess $Name
    if (!$proc) { return }
    Stop-Process -InputObject $proc
    if (!$proc.WaitForExit(20000)) { throw "$Name still running" }
    Write-Host "Stopped $Name ($($proc.Id))"
}

function Start-OpsDemo {
    if ((Test-OpsPort $ports.demoRedis) -and !(Get-OpsProcess demoRedis)) { throw 'Port 6397 already in use' }
    Invoke-OpsHelper demo
    Start-OpsService demoRedis $redisExe @("$lab\demo-redis.conf")
}

function Start-OpsModel {
    if ((Test-OpsPort $ports.opsModel) -and !(Get-OpsProcess opsModel)) { throw 'Port 11586 already in use' }
    if (!$ollama) {
        Write-Warning 'Local Ollama unavailable. The assistant will show verified evidence without AI analysis.'
        return
    }
    Start-OpsService opsModel $ollama @('serve') $lab @{
        OLLAMA_HOST='127.0.0.1:11586'; OLLAMA_NO_CLOUD='1'; OLLAMA_NUM_PARALLEL='1'
        OLLAMA_DEBUG='false'; OLLAMA_KEEP_ALIVE='5m'
    }
}

Invoke-OpsHelper setup
if ($Action -eq 'model-start') {
    Start-OpsModel
    if ($KeepAlive -and $ollama) { Wait-Process -Id (Get-OpsProcess opsModel).Id }
    return
}
if ($Action -eq 'model-stop') {
    Stop-OpsApp opsModel
    return
}
if ($Action -eq 'demo-stop') {
    Stop-OpsApp demoRedis
    if (Test-OpsPort $ports.demoRedis) { throw 'Unowned port 6397 left untouched' }
    return
}
if ($Action -eq 'demo-start') {
    Start-OpsDemo
    if ($KeepAlive) { Wait-Process -Id (Get-OpsProcess demoRedis).Id }
    return
}
if ($Action -eq 'status') {
    foreach ($name in $ports.Keys) {
        $proc = Get-OpsProcess $name
        [pscustomobject]@{Service=$name; Port=$ports[$name]; OwnedPid=$proc.Id; Listening=(Test-OpsPort $ports[$name])}
    }
    $proc = Get-OpsProcess probe
    [pscustomobject]@{Service='probe'; Port=$null; OwnedPid=$proc.Id; Listening=($null -ne $proc -and (Test-OpsHeartbeat))}
    return
}
if ($Action -eq 'stop') {
    foreach ($name in 'probe','frontend','backend','opsModel','demoRedis','redis','mysql') {
        $proc = Get-OpsProcess $name
        if (!$proc) { continue }
        if ($name -eq 'mysql') {
            Invoke-OpsHelper check
            & mysqladmin.exe "--defaults-file=$lab\root.ini" --protocol=tcp --host=127.0.0.1 --port=3326 --user=root shutdown
            if ($LASTEXITCODE) { throw 'MySQL shutdown failed' }
        } else {
            Stop-Process -InputObject $proc
        }
        if (!$proc.WaitForExit(20000)) { throw "$name still running" }
        Write-Host "Stopped $name ($($proc.Id))"
    }
    return
}
if ($Action -eq 'migrate') {
    if (!(Get-OpsProcess mysql)) { throw 'Start the isolated database first' }
    Invoke-OpsHelper migrate
    return
}
if ($Action -eq 'restart-probe') {
    if (!(Get-OpsProcess mysql)) { throw 'Start the isolated database first' }
    Invoke-OpsHelper check
    Stop-OpsApp probe
    Start-OpsProbe
    if ($KeepAlive) { Wait-Process -Id (Get-OpsProcess probe).Id }
    return
}
if ($Action -eq 'retention') {
    if (!(Get-OpsProcess mysql)) { throw 'Start the isolated database first' }
    & python -B -X utf8 "$PSScriptRoot/retention.py"
    if ($LASTEXITCODE) { throw 'Cannot read retention counts' }
    return
}
foreach ($name in $ports.Keys) {
    if ((Test-OpsPort $ports[$name]) -and !(Get-OpsProcess $name)) {
        throw "Port $($ports[$name]) is in use. No existing process was stopped."
    }
}

if (!(Test-Path "$lab\accounts.local.json")) { Invoke-OpsHelper prepare }
$fresh = !(Test-Path "$lab\mysql\auto.cnf")
$options = @('--no-defaults',"--datadir=$lab\mysql",'--bind-address=127.0.0.1','--port=3326','--mysqlx=0',
             '--skip-log-bin','--event-scheduler=OFF','--secure-file-priv=NULL','--character-set-server=utf8mb4',
             '--collation-server=utf8mb4_unicode_ci',"--log-error=$lab\logs\mysql.log")
if ($fresh) {
    if (Test-Path "$lab\mysql") { throw 'Partial data directory, refusing to overwrite.' }
    & mysqld.exe --no-defaults --initialize-insecure "--datadir=$lab\mysql" --console *> "$lab\logs\init.log"
    if ($LASTEXITCODE) { throw "MySQL initialization failed. See $lab\logs\init.log" }
    $options += "--init-file=$lab\init.sql"
}
Start-OpsService mysql mysqld.exe $options
if ($fresh) { Invoke-OpsHelper bootstrap }
Invoke-OpsHelper migrate
Start-OpsService redis $redisExe @("$lab\redis.conf")
if ($Action -in 'start','data','probe','restart') { Start-OpsDemo }
if ($Action -in 'start','restart') { Start-OpsModel }
if ($Action -eq 'probe') {
    Start-OpsProbe
    if ($KeepAlive) { Wait-Process -Id (Get-OpsProcess probe).Id }
    return
}
if ($Action -eq 'data') {
    if ($KeepAlive) { Wait-Process -Id (Get-OpsProcess mysql).Id }
    return
}
if ($Action -ne 'restart-backend') {
    if ($Action -eq 'restart-frontend' -and !(Get-OpsProcess backend)) { throw 'Start the lab backend first' }
    $ui = Invoke-OpsHelper frontend | Select-Object -Last 1
    if (!(Test-Path -LiteralPath "$ui\ops.config.ts")) { throw 'Missing isolated frontend' }
}
if ($Action -ne 'restart-frontend') {
    $jar = Invoke-OpsHelper backend | Select-Object -Last 1
    if (!(Test-Path -LiteralPath $jar)) { throw 'Missing isolated backend' }
}
if ($Action -in 'restart','restart-frontend') { Stop-OpsApp frontend }
if ($Action -ne 'restart-frontend') {
    if ($Action -in 'restart','restart-backend') { Stop-OpsApp backend }
    Start-OpsService backend java.exe @('-Xms128m','-Xmx1250m','-Dfile.encoding=UTF-8','-Duser.timezone=Asia/Shanghai',
        "-Dfazemes.ops.log-dir=$lab\logs","-Dfazemes.ops.roll-size=$LogRollKiB KB","-Dfazemes.ops.slow-ms=$SlowMs",
        "-Dfazemes.ops.benchmark-legacy=$($LegacyDashboard.IsPresent.ToString().ToLowerInvariant())",
        '-jar',$jar,'--spring.profiles.active=ops','--logging.config=classpath:log4j2-spring.xml','--mes.dv.tasks.enabled=false')
}
if ($Action -eq 'restart-backend') {
    if ($KeepAlive) { Wait-Process -Id (Get-OpsProcess backend).Id }
    return
}
Start-OpsService frontend node.exe @("$ui\node_modules\vite\bin\vite.js",'--config',"$ui\ops.config.ts",
    '--mode','env.local','--host','127.0.0.1','--port','5186','--strictPort') $ui @{
    CI='true'; VITE_API_PROXY_TARGET='http://127.0.0.1:48086'; VITE_PORT='5186'; VITE_OPEN='false'
    VITE_APP_DEFAULT_LOGIN_TENANT='运维测试工厂'; VITE_APP_DEFAULT_LOGIN_USERNAME='opsadmin'; VITE_APP_DEFAULT_LOGIN_PASSWORD=''
}
$probe = 'http://127.0.0.1:5186/admin-api/system/tenant/get-by-website?website=127.0.0.1:5186'
$answer = Invoke-RestMethod -NoProxy -Uri $probe -TimeoutSec 45
if ($answer.code -ne 0 -or $answer.data.name -ne '运维测试工厂') { throw 'Ops proxy or tenant mismatch' }
Start-OpsProbe
Write-Host "FazeMES Ops: http://127.0.0.1:5186/infra/ops"
if ($KeepAlive) { Wait-Process -Id (Get-OpsProcess frontend).Id }
