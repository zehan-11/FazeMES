#requires -Version 7.4
[CmdletBinding()]
param([ValidateSet('start','stop','status','migrate','data')][string]$Action='start', [switch]$KeepAlive)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/../..").Path
$lab = Join-Path $root '.runtime\ops'
$ports = [ordered]@{mysql=3326; redis=6396; backend=48086; frontend=5186}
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
    if (!$proc.CommandLine -or !$proc.CommandLine.Contains("$lab\")) { throw "Cannot verify $Name PID $($proc.Id)" }
    return $proc
}

function Start-OpsService($Name, $Exe, [string[]]$Arguments, $Directory=$lab, $Environment=@{}) {
    if (Get-OpsProcess $Name) {
        if (!(Test-OpsPort $ports[$Name])) { throw "$Name is not ready" }
        return
    }
    $quoted = $Arguments | ForEach-Object { '"' + $_ + '"' }
    $proc = Start-Process -FilePath $Exe -ArgumentList $quoted -WorkingDirectory $Directory -Environment $Environment `
        -WindowStyle Hidden -RedirectStandardOutput "$lab\logs\$Name.out.log" -RedirectStandardError "$lab\logs\$Name.err.log" -PassThru
    @{id=$proc.Id; start=$proc.StartTime.ToUniversalTime().Ticks} | ConvertTo-Json | Set-Content "$lab\$Name.process.json"
    for ($i=0; $i -lt 480; $i++) {
        if ($proc.HasExited) { throw "$Name exited ($($proc.ExitCode)). See $lab\logs" }
        if (Test-OpsPort $ports[$Name]) { Write-Host "$Name on 127.0.0.1:$($ports[$Name]) (PID $($proc.Id))"; return }
        Start-Sleep -Milliseconds 500
    }
    throw "$Name did not start. See $lab\logs"
}

Invoke-OpsHelper setup
if ($Action -eq 'status') {
    foreach ($name in $ports.Keys) {
        $proc = Get-OpsProcess $name
        [pscustomobject]@{Service=$name; Port=$ports[$name]; OwnedPid=$proc.Id; Listening=(Test-OpsPort $ports[$name])}
    }
    return
}
if ($Action -eq 'stop') {
    foreach ($name in 'frontend','backend','redis','mysql') {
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
Start-OpsService redis "$root\.runtime\redis-bin\redis-server.exe" @("$lab\redis.conf")
if ($Action -eq 'data') {
    if ($KeepAlive) { Wait-Process -Id (Get-OpsProcess mysql).Id }
    return
}
$build = Invoke-OpsHelper build | Select-Object -Last 1 | ConvertFrom-Json
$jar = $build.backend
$ui = $build.frontend
Start-OpsService backend java.exe @('-Xms128m','-Xmx1250m','-Dfile.encoding=UTF-8','-Duser.timezone=Asia/Shanghai',
    '-jar',$jar,'--spring.profiles.active=ops','--mes.dv.tasks.enabled=false')
Start-OpsService frontend node.exe @("$ui\node_modules\vite\bin\vite.js",'--config',"$ui\ops.config.ts",
    '--mode','env.local','--host','127.0.0.1','--port','5186','--strictPort') $ui @{
    CI='true'; VITE_API_PROXY_TARGET='http://127.0.0.1:48086'; VITE_PORT='5186'; VITE_OPEN='false'
    VITE_APP_DEFAULT_LOGIN_TENANT='运维测试工厂'; VITE_APP_DEFAULT_LOGIN_USERNAME='opsadmin'; VITE_APP_DEFAULT_LOGIN_PASSWORD=''
}
$probe = 'http://127.0.0.1:5186/admin-api/system/tenant/get-by-website?website=127.0.0.1:5186'
$answer = Invoke-RestMethod -NoProxy -Uri $probe -TimeoutSec 45
if ($answer.code -ne 0 -or $answer.data.name -ne '运维测试工厂') { throw 'Ops proxy or tenant mismatch' }
Write-Host "FazeMES Ops: http://127.0.0.1:5186/infra/ops"
if ($KeepAlive) { Wait-Process -Id ([int](Get-Content "$lab\backend.process.json" -Raw | ConvertFrom-Json).id) }
