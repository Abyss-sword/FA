#requires -Version 5.1
<#
.SYNOPSIS
启动（或复用）FitnessAnalyzer 3.4-B 本地认证环境：Keycloak + MailHog + PostgreSQL。

.DESCRIPTION
- 幂等：健康的服务直接复用，只启动缺失的部分；realm/client/账号配置每次都会幂等对齐。
- 固定端口（全部只监听 127.0.0.1）：
    Keycloak  8180   http://127.0.0.1:8180（realm=fitnessanalyzer）
    MailHog   1025   SMTP；8025 Web UI/API（http://127.0.0.1:8025）
    PostgreSQL 55432 db=fitnessanalyzer user=fa
- 日志：.local-cloud/logs/（服务日志 + 每次运行的 *.transcript.log）。
- 首次运行：initdb（UTF8，trust）→ 建库 → 启动 Keycloak（start-dev，数据目录
  .local-cloud/keycloak-data）→ Admin REST 幂等配置 realm / client / audience scope / 测试账号。
- 不安装系统服务、不暴露公网、不改真实 %APPDATA%。

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Start-LocalCloud.ps1
#>
param(
    [switch]$SkipKeycloak,
    [switch]$SkipMailHog,
    [switch]$SkipPostgres,
    [switch]$SkipConfiguration,
    [int]$KeycloakTimeoutSec = 240
)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\LocalCloud.Common.ps1"

$Config = Get-LocalCloudConfig
$nl = [Environment]::NewLine

Initialize-LocalCloudDirectories -Config $Config

$transcriptPath = Join-Path $Config.LogDir ('start-{0}.transcript.log' -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
$transcriptStarted = $false
try {
    Start-Transcript -Path $transcriptPath -Force | Out-Null
    $transcriptStarted = $true
} catch {
    Write-LcWarn ('无法写 transcript 日志（{0}），继续执行' -f $_.Exception.Message)
}

# ----------------------------------------------------------------------------
# PostgreSQL
# ----------------------------------------------------------------------------

function Initialize-PostgresData {
    param($Config)
    $pg = $Config.Postgres
    $initdb = Join-Path $pg.Home 'bin\initdb.exe'
    if (-not (Test-Path -LiteralPath $initdb)) {
        throw ('PostgreSQL 便携版未解压：{0}{1}下载地址：{2}' -f $pg.Home, $nl, $Config.Versions.PostgreSqlUrl)
    }
    $initialized = Test-Path -LiteralPath (Join-Path $pg.DataDir 'PG_VERSION')
    if (-not $initialized) {
        $entries = @(Get-ChildItem -LiteralPath $pg.DataDir -Force -ErrorAction SilentlyContinue)
        if ($entries.Count -gt 0) {
            throw ('数据目录非空但未初始化：{0}；请运行 Reset-LocalCloud.ps1 或手动清理' -f $pg.DataDir)
        }
        Write-LcLog '执行 initdb（UTF8，超级用户 fa，本地 trust 认证）...'
        $initLog = Join-Path $Config.LogDir 'postgres-initdb.log'
        $initArgs = @('-D', $pg.DataDir, '-U', $pg.User, '--auth-local=trust', '--auth-host=trust', '-E', 'UTF8', '--locale=C')
        $out = & $initdb @initArgs 2>&1
        $code = $LASTEXITCODE
        $out | ForEach-Object { $_.ToString() } | Out-File -FilePath $initLog -Encoding utf8
        if ($code -ne 0) {
            throw ('initdb 失败（exit={0}），日志：{1}' -f $code, $initLog)
        }
    } else {
        Write-LcOk ('PostgreSQL 数据目录已初始化：{0}' -f $pg.DataDir)
    }
    # 固定端口/监听地址写入 postgresql.conf（幂等；对既有数据目录同样补齐）
    $conf = Join-Path $pg.DataDir 'postgresql.conf'
    $marker = '# --- fitnessanalyzer local-cloud (3.4-B) ---'
    $content = Get-Content -LiteralPath $conf -Raw
    if ($content -notmatch [regex]::Escape($marker)) {
        $cfgLines = @('', $marker, ('port = {0}' -f $pg.Port), ("listen_addresses = '" + $pg.Host + "'"), 'max_connections = 100', '')
        Add-Content -LiteralPath $conf -Value ($cfgLines -join $nl) -Encoding UTF8
        Write-LcOk ('postgresql.conf 已固定 port={0}，listen_addresses={1}' -f $pg.Port, $pg.Host)
    } else {
        Write-LcOk ('postgresql.conf 端口配置已存在（port={0}）' -f $pg.Port)
    }
    if (-not $initialized) {
        Write-LcOk ('PostgreSQL 初始化完成：{0}（port={1}，host={2}）' -f $pg.DataDir, $pg.Port, $pg.Host)
    }
}

function Start-PostgresService {
    param($Config)
    $pg = $Config.Postgres
    $pgCtl = Join-Path $pg.Home 'bin\pg_ctl.exe'

    $isRunning = $false
    if (Test-Path -LiteralPath (Join-Path $pg.DataDir 'PG_VERSION')) {
        & $pgCtl -D $pg.DataDir status 2>&1 | Out-Null
        $isRunning = ($LASTEXITCODE -eq 0)
    }
    if ($isRunning) {
        Write-LcOk 'PostgreSQL 已在运行（幂等跳过启动）'
    } else {
        $owner = Get-PortOwnerPid -Port $pg.Port
        if ($null -ne $owner) {
            throw ('端口 {0} 已被 PID {1} 占用，但不是本环境管理的 PostgreSQL；请先排查占用进程' -f $pg.Port, $owner)
        }
        Write-LcLog ('启动 PostgreSQL（端口 {0}，日志 {1}）...' -f $pg.Port, $pg.Log)
        $out = & $pgCtl -D $pg.DataDir -l $pg.Log -w -t 90 start 2>&1
        $code = $LASTEXITCODE
        if ($code -ne 0) {
            throw ('pg_ctl start 失败（exit={0}）：{1}{2}日志：{3}' -f $code, (($out | Out-String).Trim()), $nl, $pg.Log)
        }
    }

    $deadline = (Get-Date).AddSeconds(90)
    while ((Get-Date) -lt $deadline) {
        if (Test-TcpPort -Port $pg.Port) { break }
        Start-Sleep -Milliseconds 500
    }
    if (-not (Test-TcpPort -Port $pg.Port)) {
        throw ('PostgreSQL 端口 {0} 在 90 秒内未监听（日志：{1}）' -f $pg.Port, $pg.Log)
    }
    $ownerPid = Get-PortOwnerPid -Port $pg.Port
    Set-Content -LiteralPath $pg.PidFile -Value $ownerPid -Encoding ASCII
    Write-LcOk ('PostgreSQL 监听 127.0.0.1:{0}（PID {1}）' -f $pg.Port, $ownerPid)
}

function Initialize-PostgresDatabase {
    param($Config)
    $pg = $Config.Postgres
    $exists = Invoke-PgQuery -Config $Config -Database 'postgres' -Sql ("SELECT 1 FROM pg_database WHERE datname='" + $pg.Database + "'")
    if ($exists -ne '1') {
        Write-LcLog ('创建数据库 {0}（owner={1}）...' -f $pg.Database, $pg.User)
        $null = Invoke-PgQuery -Config $Config -Database 'postgres' -Sql ('CREATE DATABASE ' + $pg.Database + ' OWNER ' + $pg.User)
        $created = Invoke-PgQuery -Config $Config -Database 'postgres' -Sql ("SELECT 1 FROM pg_database WHERE datname='" + $pg.Database + "'")
        if ($created -ne '1') { throw ('数据库创建后校验失败：{0}' -f $pg.Database) }
    } else {
        Write-LcOk ('数据库 {0} 已存在（幂等跳过创建）' -f $pg.Database)
    }
    # 幂等设置 role 密码；本机 pg_hba 为 trust，备用密码同时满足 JDBC/psql 显式传参
    $safePwd = $pg.Password -replace "'", "''"
    $null = Invoke-PgQuery -Config $Config -Database 'postgres' -Sql ('ALTER ROLE ' + $pg.User + " WITH LOGIN PASSWORD '" + $safePwd + "'")
    $owner = Invoke-PgQuery -Config $Config -Database 'postgres' -Sql ("SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname='" + $pg.Database + "'")
    if ($owner -ne $pg.User) {
        $null = Invoke-PgQuery -Config $Config -Database 'postgres' -Sql ('ALTER DATABASE ' + $pg.Database + ' OWNER TO ' + $pg.User)
        Write-LcOk ('数据库 {0} owner 已改为 {1}' -f $pg.Database, $pg.User)
    }
    # public schema 建表权限（Flyway 需要）
    $null = Invoke-PgQuery -Config $Config -Database $pg.Database -Sql ('GRANT ALL ON SCHEMA public TO ' + $pg.User)
    $one = Invoke-PgQuery -Config $Config -Database $pg.Database -Sql 'SELECT 1'
    if ($one -ne '1') { throw ('PostgreSQL SELECT 1 校验失败（返回：{0}）' -f $one) }
    Write-LcOk ('数据库 {0} 可连接，SELECT 1 = {1}' -f $pg.Database, $one)
}

# ----------------------------------------------------------------------------
# MailHog
# ----------------------------------------------------------------------------

function Start-MailHogService {
    param($Config)
    $mh = $Config.MailHog
    if (-not (Test-Path -LiteralPath $mh.Exe)) {
        throw ('MailHog 未安装：{0}{1}下载地址：{2}' -f $mh.Exe, $nl, $Config.Versions.MailHogUrl)
    }
    $health = Test-MailHogHealth -Config $Config
    if ($health.Running -and -not $health.Error) {
        Set-Content -LiteralPath $mh.PidFile -Value $health.Pid -Encoding ASCII
        Write-LcOk ('MailHog 已在运行（SMTP {0}，UI {1}，收件数 {2}）' -f $mh.SmtpPort, $mh.ApiUrl, $health.MessageCount)
        return
    }
    foreach ($port in @($mh.SmtpPort, $mh.ApiPort)) {
        $owner = Get-PortOwnerPid -Port $port
        if ($null -ne $owner) {
            throw ('端口 {0} 已被 PID {1} 占用，但不是本环境的 MailHog；请先排查占用进程' -f $port, $owner)
        }
    }
    Write-LcLog ('启动 MailHog（SMTP {0}，API {1}，日志 {2}）...' -f $mh.SmtpPort, $mh.ApiUrl, $mh.Log)
    $mhArgs = @(
        '-smtp-bind-addr', ('127.0.0.1:{0}' -f $mh.SmtpPort),
        '-api-bind-addr', ('127.0.0.1:{0}' -f $mh.ApiPort),
        '-ui-bind-addr', ('127.0.0.1:{0}' -f $mh.ApiPort)
    )
    $proc = Start-Process -FilePath $mh.Exe -ArgumentList $mhArgs -PassThru -WindowStyle Hidden -RedirectStandardOutput $mh.Log -RedirectStandardError $mh.ErrLog
    Set-Content -LiteralPath $mh.PidFile -Value $proc.Id -Encoding ASCII
    $deadline = (Get-Date).AddSeconds(60)
    $ready = $false
    while ((Get-Date) -lt $deadline) {
        if ($proc.HasExited) {
            throw ('MailHog 启动后立即退出（exit={0}），错误日志：{1}' -f $proc.ExitCode, $mh.ErrLog)
        }
        try {
            $resp = Invoke-RestMethod -Uri ('{0}?limit=1' -f $mh.ApiMessages) -Method Get -TimeoutSec 5
            $ready = $true
            break
        } catch {
            Start-Sleep -Milliseconds 500
        }
    }
    if (-not $ready) { throw ('MailHog API 在 60 秒内未就绪：{0}（日志：{1}）' -f $mh.ApiMessages, $mh.Log) }
    $health2 = Test-MailHogHealth -Config $Config
    Write-LcOk ('MailHog 监听 127.0.0.1:{0}（SMTP）与 {1}（API），PID {2}，收件数 {3}' -f $mh.SmtpPort, $mh.ApiUrl, $proc.Id, $health2.MessageCount)
}

# ----------------------------------------------------------------------------
# Keycloak
# ----------------------------------------------------------------------------

function Wait-KeycloakStartup {
    param($Config, [int]$TimeoutSec)
    $kc = $Config.Keycloak
    # 首次启动只有 master realm；业务 realm 在配置阶段才创建，因此这里等 master discovery
    $masterDiscovery = ('{0}/realms/master/.well-known/openid-configuration' -f $kc.BaseUrl)
    $masterIssuer = ('{0}/realms/master' -f $kc.BaseUrl)
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $lastError = ''
    while ((Get-Date) -lt $deadline) {
        try {
            $doc = Invoke-RestMethod -Uri $masterDiscovery -Method Get -TimeoutSec 10
            if ($doc.issuer -ne $masterIssuer) {
                throw ('master issuer 不匹配：期望 {0}，实际 {1}（检查 --hostname/--http-port 参数）' -f $masterIssuer, $doc.issuer)
            }
            return $doc
        } catch {
            $lastError = $_.Exception.Message
        }
        Start-Sleep -Milliseconds 1500
    }
    throw ('Keycloak 在 {0} 秒内未就绪（master realm）：{1}（日志：{2} / {3}）' -f $TimeoutSec, $lastError, $kc.Log, $kc.ErrLog)
}

function Get-KeycloakAdminTokenWithRetry {
    param($Config, [int]$TimeoutSec = 90)
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $lastError = $null
    while ((Get-Date) -lt $deadline) {
        try {
            return (Get-KeycloakAdminToken -Config $Config)
        } catch {
            $lastError = $_.Exception.Message
            Start-Sleep -Milliseconds 1500
        }
    }
    throw ('Keycloak 管理员 token 获取失败：{0}' -f $lastError)
}

function Start-KeycloakService {
    param($Config, [int]$TimeoutSec)
    $kc = $Config.Keycloak
    $kcBat = Join-Path $kc.Home 'bin\kc.bat'
    if (-not (Test-Path -LiteralPath $kcBat)) {
        throw ('Keycloak 未解压：{0}{1}下载地址：{2}' -f $kc.Home, $nl, $Config.Versions.KeycloakUrl)
    }

    $health = Test-KeycloakHealth -Config $Config
    if ($health.Running -and -not $health.Error) {
        Set-Content -LiteralPath $kc.PidFile -Value $health.Pid -Encoding ASCII
        Write-LcOk ('Keycloak 已在运行（issuer={0}，JWKS keys={1}，管理员 token OK）' -f $health.Issuer, $health.JwksKeys)
        return
    }
    if ($health.Running) {
        throw ('端口 {0} 已监听，但 Keycloak 健康检查失败：{1}。请先停止占用进程或运行 Stop-LocalCloud.ps1' -f $kc.Port, $health.Error)
    }

    Initialize-KeycloakDataDir -Config $Config

    $firstStart = -not (Test-KeycloakInitialized -Config $Config)
    if ($firstStart) {
        Write-LcLog '首次启动：注入 KEYCLOAK_ADMIN / KEYCLOAK_ADMIN_PASSWORD（仅本次）'
        $env:KEYCLOAK_ADMIN = $kc.AdminUser
        $env:KEYCLOAK_ADMIN_PASSWORD = $kc.AdminPassword
    }

    Write-LcLog ('启动 Keycloak 26（start-dev，端口 {0}，hostname 127.0.0.1，日志 {1}）...' -f $kc.Port, $kc.Log)
    $argLine = '"' + $kcBat + '" start-dev --hostname=' + $kc.BaseUrl + ' --hostname-strict=false --http-port=' + $kc.Port
    $proc = Start-Process -FilePath 'cmd.exe' -ArgumentList @('/c', $argLine) -PassThru -WindowStyle Hidden -RedirectStandardOutput $kc.Log -RedirectStandardError $kc.ErrLog
    Set-Content -LiteralPath $kc.PidFile -Value $proc.Id -Encoding ASCII

    Remove-Item Env:\KEYCLOAK_ADMIN -ErrorAction SilentlyContinue
    Remove-Item Env:\KEYCLOAK_ADMIN_PASSWORD -ErrorAction SilentlyContinue

    Start-Sleep -Seconds 3
    $proc.Refresh()
    if ($proc.HasExited) {
        $outTail = ''
        $errTail = ''
        try { $outTail = (Get-Content -LiteralPath $kc.Log -Tail 40 -ErrorAction SilentlyContinue | Out-String) } catch { }
        try { $errTail = (Get-Content -LiteralPath $kc.ErrLog -Tail 40 -ErrorAction SilentlyContinue | Out-String) } catch { }
        throw ('Keycloak 启动失败（wrapper exit={0}）。stdout 尾部：{1}{2}stderr 尾部：{3}' -f $proc.ExitCode, $nl, $outTail, $errTail)
    }

    $doc = Wait-KeycloakStartup -Config $Config -TimeoutSec $TimeoutSec
    Write-LcOk ('Keycloak 进程就绪（master issuer={0}）；业务 realm 在配置阶段创建/校验' -f $doc.issuer)
}

# ----------------------------------------------------------------------------
# 主流程
# ----------------------------------------------------------------------------

$failed = $false
try {
    Write-LcStep 'FitnessAnalyzer 3.4-B 本地认证环境'
    Write-LcLog ('仓库：{0}' -f $Config.RepoRoot)
    Write-LcLog ('数据目录：{0}' -f $Config.Root)
    Write-LcLog ('日志目录：{0}' -f $Config.LogDir)

    if ($SkipPostgres) {
        Write-LcWarn '按参数跳过 PostgreSQL'
    } else {
        Write-LcStep 'PostgreSQL（127.0.0.1:55432）'
        Initialize-PostgresData -Config $Config
        Start-PostgresService -Config $Config
        Initialize-PostgresDatabase -Config $Config
    }

    if ($SkipMailHog) {
        Write-LcWarn '按参数跳过 MailHog'
    } else {
        Write-LcStep 'MailHog（SMTP 1025 / API 8025）'
        Start-MailHogService -Config $Config
    }

    if ($SkipKeycloak) {
        Write-LcWarn '按参数跳过 Keycloak'
    } else {
        Write-LcStep 'Keycloak（http://127.0.0.1:8180）'
        Start-KeycloakService -Config $Config -TimeoutSec $KeycloakTimeoutSec
        Write-LcStep 'Keycloak realm / client / audience scope 幂等配置'
        $token = Get-KeycloakAdminTokenWithRetry -Config $Config
        Write-LcOk '管理员 token 获取成功（admin / master realm）'
        if ($SkipConfiguration) {
            Write-LcWarn '按参数跳过 realm 配置（-SkipConfiguration）'
        } else {
            Set-KeycloakRealmConfiguration -Config $Config -Token $token
        }
        $faDoc = Wait-KeycloakDiscovery -Config $Config -TimeoutSec 120
        Write-LcOk ('业务 realm 就绪：issuer={0}' -f $faDoc.issuer)
    }

    Write-LcStep '健康检查与状态汇总'
    $kcHealth = $null
    $mhHealth = $null
    $pgHealth = $null
    if (-not $SkipKeycloak) { $kcHealth = Test-KeycloakHealth -Config $Config }
    if (-not $SkipMailHog) { $mhHealth = Test-MailHogHealth -Config $Config }
    if (-not $SkipPostgres) { $pgHealth = Test-PostgresHealth -Config $Config }

    $rows = @()
    if ($null -ne $kcHealth) {
        $rows += [pscustomobject]@{ Service = 'Keycloak'; Endpoint = ('http://127.0.0.1:{0}' -f $kcHealth.Port); Pid = $kcHealth.Pid; Healthy = ($kcHealth.Running -and -not $kcHealth.Error); Detail = $(if ($kcHealth.Error) { $kcHealth.Error } else { 'issuer=' + $kcHealth.Issuer + '; jwks=' + $kcHealth.JwksKeys }) }
    }
    if ($null -ne $mhHealth) {
        $rows += [pscustomobject]@{ Service = 'MailHog'; Endpoint = ('http://127.0.0.1:{0}' -f $mhHealth.ApiPort); Pid = $mhHealth.Pid; Healthy = ($mhHealth.Running -and -not $mhHealth.Error); Detail = $(if ($mhHealth.Error) { $mhHealth.Error } else { 'smtp=1025; messages=' + $mhHealth.MessageCount }) }
    }
    if ($null -ne $pgHealth) {
        $rows += [pscustomobject]@{ Service = 'PostgreSQL'; Endpoint = ('127.0.0.1:{0}' -f $pgHealth.Port); Pid = $pgHealth.Pid; Healthy = ($pgHealth.Running -and -not $pgHealth.Error); Detail = $(if ($pgHealth.Error) { $pgHealth.Error } else { 'version=' + $pgHealth.Version + '; db=' + $pgHealth.Database }) }
    }
    $rows | Format-Table -AutoSize | Out-String | Write-Host

    foreach ($row in $rows) {
        if (-not $row.Healthy) {
            Write-LcError ('{0} 健康检查失败：{1}' -f $row.Service, $row.Detail)
            $failed = $true
        }
    }

    Write-LocalCloudState -Config $Config -KeycloakHealth $kcHealth -MailHogHealth $mhHealth -PostgresHealth $pgHealth
    Write-LcOk ('状态文件已更新：{0}' -f $Config.StateFile)

    Write-LcStep '访问信息（仅本地测试）'
    Write-Host '  Keycloak 管理控制台 : http://127.0.0.1:8180/admin/  （admin / adm_local_2026）'
    Write-Host '  OIDC issuer        : http://127.0.0.1:8180/realms/fitnessanalyzer'
    Write-Host '  MailHog Web UI     : http://127.0.0.1:8025'
    Write-Host '  PostgreSQL         : 127.0.0.1:55432  db=fitnessanalyzer user=fa password=fa_dev_password'
    Write-Host '  测试账号 A         : fa.test.a@fitnessanalyzer.example / FaTestA!2345'
    Write-Host '  测试账号 B         : fa.test.b@fitnessanalyzer.example / FaTestB!2345'
    Write-Host '  停止               : powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Stop-LocalCloud.ps1'
    Write-Host '  状态               : powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Status-LocalCloud.ps1'

    if ($failed) {
        throw '部分服务健康检查未通过，请查看 .local-cloud/logs/ 下的日志'
    }
    Write-LcOk '本地认证环境已就绪'
} catch {
    Write-LcError $_.Exception.Message
    $failed = $true
} finally {
    if ($transcriptStarted) { try { Stop-Transcript | Out-Null } catch { } }
}

if ($failed) { exit 1 } else { exit 0 }
