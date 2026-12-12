# ============================================================================
# FitnessAnalyzer 3.4-B 本地认证环境 —— 公共定义与工具函数
# ----------------------------------------------------------------------------
# 被 scripts/dev/Start-LocalCloud.ps1 / Stop-LocalCloud.ps1 /
# Status-LocalCloud.ps1 / Reset-LocalCloud.ps1 以点源（dot-source）方式引用：
#   . "$PSScriptRoot\LocalCloud.Common.ps1"
#
# 约定：
#   * 所有端口固定，不做动态漂移；
#   * 全部服务只监听 127.0.0.1，禁止公网暴露；
#   * 运行数据（realm/数据库/邮件）都落在 .local-cloud/ 下，已被 .gitignore 忽略；
#   * 本文件只定义函数与常量，除解析仓库路径外无副作用。
# ============================================================================

$ErrorActionPreference = 'Stop'

# 仓库根目录：本文件位于 <repo>\scripts\dev\LocalCloud.Common.ps1
$LocalCloudRepoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..')).Path

# 固定版本与下载地址（仅文档/错误提示使用；二进制不提交）
$LocalCloudSources = [pscustomobject]@{
    KeycloakVersion   = '26.8.2'
    KeycloakUrl       = 'https://github.com/keycloak/keycloak/releases/download/26.8.2/keycloak-26.8.2.zip'
    MailHogVersion    = '1.0.1'
    MailHogUrl        = 'https://github.com/mailhog/MailHog/releases/download/v1.0.1/MailHog_windows_amd64.exe'
    PostgreSqlVersion = '16.8.0 (zonky embedded, 精简包/无 psql)'
    PostgreSqlUrl     = 'https://maven.aliyun.com/repository/central/io/zonky/test/postgres/embedded-postgres-binaries-windows-amd64/16.8.0/embedded-postgres-binaries-windows-amd64-16.8.0.jar'
    PostgreSqlEdbUrl  = 'https://get.enterprisedb.com/postgresql/postgresql-16.9-1-windows-x64-binaries.zip'
}

<#
.SYNOPSIS
返回本地认证环境的全部路径与固定参数（单一事实来源）。
#>
function Get-LocalCloudConfig {
    $repo = $LocalCloudRepoRoot
    $cloud = Join-Path $repo '.local-cloud'
    $bin = Join-Path $cloud 'bin'
    $logs = Join-Path $cloud 'logs'
    $pids = Join-Path $cloud 'pids'

    $kcBase = 'http://127.0.0.1:8180'
    $realm = 'fitnessanalyzer'
    $clientId = 'fitnessanalyzer-desktop'
    $scopeName = 'fitnessanalyzer-cloud'
    $audience = 'fitnessanalyzer-cloud-api'
    $callback = 'http://127.0.0.1:49213/callback'
    $logout = 'http://127.0.0.1:49213/logout'
    $webOrigin = 'http://127.0.0.1:49213'

    return [pscustomobject]@{
        RepoRoot     = $repo
        Root         = $cloud
        BinDir       = $bin
        DownloadDir  = Join-Path $cloud 'downloads'
        LogDir       = $logs
        PidDir       = $pids
        KeycloakData = Join-Path $cloud 'keycloak-data'
        PgData       = Join-Path $cloud 'pgdata'
        KeycloakHome = Join-Path $bin 'keycloak-26.8.2'
        PgHome       = Join-Path $bin 'pgsql'
        MailHogExe   = Join-Path $bin 'MailHog.exe'
        StateFile    = Join-Path $cloud 'STATE.md'
        ScriptsDevDir = Join-Path $repo 'scripts\dev'
        Versions     = $LocalCloudSources
        Keycloak = [pscustomobject]@{
            Version       = $LocalCloudSources.KeycloakVersion
            Home          = Join-Path $bin 'keycloak-26.8.2'
            HostName      = '127.0.0.1'
            Port          = 8180
            BaseUrl       = $kcBase
            Realm         = $realm
            Issuer        = ('{0}/realms/{1}' -f $kcBase, $realm)
            DiscoveryUrl  = ('{0}/realms/{1}/.well-known/openid-configuration' -f $kcBase, $realm)
            TokenUrl      = ('{0}/realms/{1}/protocol/openid-connect/token' -f $kcBase, $realm)
            AuthorizeUrl  = ('{0}/realms/{1}/protocol/openid-connect/auth' -f $kcBase, $realm)
            AdminUser     = 'admin'
            AdminPassword = 'adm_local_2026'
            ClientId      = $clientId
            ClientScope   = $scopeName
            Audience      = $audience
            CallbackUri   = $callback
            LogoutUri     = $logout
            WebOrigin     = $webOrigin
            Log           = Join-Path $logs 'keycloak.log'
            ErrLog        = Join-Path $logs 'keycloak.err.log'
            DataDir       = Join-Path $cloud 'keycloak-data'
            PidFile       = Join-Path $pids 'keycloak.pid'
        }
        MailHog = [pscustomobject]@{
            Version     = $LocalCloudSources.MailHogVersion
            Exe         = Join-Path $bin 'MailHog.exe'
            SmtpPort    = 1025
            ApiPort     = 8025
            ApiUrl      = 'http://127.0.0.1:8025'
            ApiMessages = 'http://127.0.0.1:8025/api/v2/messages'
            UiUrl       = 'http://127.0.0.1:8025'
            Log         = Join-Path $logs 'mailhog.log'
            ErrLog      = Join-Path $logs 'mailhog.err.log'
            PidFile     = Join-Path $pids 'mailhog.pid'
        }
        Postgres = [pscustomobject]@{
            Version  = $LocalCloudSources.PostgreSqlVersion
            Home     = Join-Path $bin 'pgsql'
            Port     = 55432
            Host     = '127.0.0.1'
            User     = 'fa'
            Password = 'fa_dev_password'
            Database = 'fitnessanalyzer'
            DataDir  = Join-Path $cloud 'pgdata'
            Log      = Join-Path $logs 'postgres.log'
            PidFile  = Join-Path $pids 'postgres.pid'
            JdbcUrl  = 'jdbc:postgresql://127.0.0.1:55432/fitnessanalyzer'
            JdbcJar  = Join-Path $bin 'pgjdbc\postgresql-42.7.4.jar'
        }
        Users = @(
            [pscustomobject]@{ Email = 'fa.test.a@fitnessanalyzer.example'; Password = 'FaTestA!2345'; FirstName = 'FA'; LastName = 'TestA' }
            [pscustomobject]@{ Email = 'fa.test.b@fitnessanalyzer.example'; Password = 'FaTestB!2345'; FirstName = 'FA'; LastName = 'TestB' }
        )
    }
}

# ----------------------------------------------------------------------------
# 日志与提示
# ----------------------------------------------------------------------------

function Write-LcLog {
    param([Parameter(Mandatory = $true)][string]$Message)
    Write-Host ('[{0}] {1}' -f (Get-Date -Format 'HH:mm:ss'), $Message)
}

function Write-LcStep {
    param([Parameter(Mandatory = $true)][string]$Message)
    Write-Host ''
    Write-Host ('==== {0} ====' -f $Message) -ForegroundColor Cyan
}

function Write-LcOk {
    param([Parameter(Mandatory = $true)][string]$Message)
    Write-Host ('  [OK]   {0}' -f $Message) -ForegroundColor Green
}

function Write-LcWarn {
    param([Parameter(Mandatory = $true)][string]$Message)
    Write-Host ('  [WARN] {0}' -f $Message) -ForegroundColor Yellow
}

function Write-LcError {
    param([Parameter(Mandatory = $true)][string]$Message)
    Write-Host ('  [FAIL] {0}' -f $Message) -ForegroundColor Red
}

<#
.SYNOPSIS
确保 .local-cloud 的目录骨架存在（幂等）。
#>
function Initialize-LocalCloudDirectories {
    param([Parameter(Mandatory = $true)]$Config)
    foreach ($d in @($Config.Root, $Config.BinDir, $Config.DownloadDir, $Config.LogDir, $Config.PidDir, $Config.KeycloakData, $Config.PgData)) {
        if (-not (Test-Path -LiteralPath $d)) {
            New-Item -ItemType Directory -Force -Path $d | Out-Null
        }
    }
}

# ----------------------------------------------------------------------------
# TCP / 进程基础工具
# ----------------------------------------------------------------------------

<#
.SYNOPSIS
检测某个 TCP 端口是否已有进程监听。
#>
function Test-TcpPort {
    param(
        [string]$TargetHost = '127.0.0.1',
        [Parameter(Mandatory = $true)][int]$Port,
        [int]$TimeoutMs = 1000
    )
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $iar = $client.BeginConnect($TargetHost, $Port, $null, $null)
        if ($iar.AsyncWaitHandle.WaitOne($TimeoutMs, $false)) {
            $client.EndConnect($iar)
            return $true
        }
        return $false
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

<#
.SYNOPSIS
返回监听指定端口的进程 PID；没有监听者返回 $null。
#>
function Get-PortOwnerPid {
    param([Parameter(Mandatory = $true)][int]$Port)
    $conn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -eq $conn) { return $null }
    return [int]$conn.OwningProcess
}

<#
.SYNOPSIS
等待端口释放；超时抛错。
#>
function Wait-TcpPortClosed {
    param(
        [Parameter(Mandatory = $true)][int]$Port,
        [int]$TimeoutSec = 60,
        [string]$Label = '端口'
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        if (-not (Test-TcpPort -Port $Port -TimeoutMs 500)) { return }
        Start-Sleep -Milliseconds 500
    }
    if (Test-TcpPort -Port $Port -TimeoutMs 500) {
        throw ('{0} {1} 在 {2} 秒内未释放（占用 PID: {3}）' -f $Label, $Port, $TimeoutSec, (Get-PortOwnerPid -Port $Port))
    }
}

<#
.SYNOPSIS
安全停止单个进程（不存在则忽略）。
#>
function Stop-LcProcess {
    param(
        [int]$ProcessId,
        [string]$Label = '进程'
    )
    if (-not $ProcessId) { return }
    $p = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if ($null -eq $p) { return }
    Write-LcLog ('停止{0}：PID {1}（{2}）' -f $Label, $ProcessId, $p.ProcessName)
    Stop-Process -Id $ProcessId -Force -ErrorAction SilentlyContinue
    $null = $p.WaitForExit(15000)
}

<#
.SYNOPSIS
通过 PID 文件停止服务（文件不存在则忽略）。
#>
function Stop-LcProcessFromPidFile {
    param(
        [Parameter(Mandatory = $true)][string]$PidFile,
        [string]$Label = '进程'
    )
    if (-not (Test-Path -LiteralPath $PidFile)) { return }
    $raw = (Get-Content -LiteralPath $PidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
    $procId = 0
    if ([int]::TryParse(([string]$raw).Trim(), [ref]$procId) -and $procId -gt 0) {
        Stop-LcProcess -ProcessId $procId -Label $Label
    }
    Remove-Item -LiteralPath $PidFile -Force -ErrorAction SilentlyContinue
}

# ----------------------------------------------------------------------------
# HTTP / JSON 工具
# ----------------------------------------------------------------------------

<#
.SYNOPSIS
轮询 HTTP GET 直到返回 2xx，返回 JSON 对象；超时抛错。
#>
function Wait-HttpJson {
    param(
        [Parameter(Mandatory = $true)][string]$Url,
        [int]$TimeoutSec = 120,
        [int]$PollIntervalMs = 1000,
        [string]$Label = 'HTTP 服务'
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $lastError = ''
    while ((Get-Date) -lt $deadline) {
        try {
            $resp = Invoke-WebRequest -Uri $Url -Method Get -UseBasicParsing -TimeoutSec 10
            if ($resp.StatusCode -ge 200 -and $resp.StatusCode -lt 300) {
                return ($resp.Content | ConvertFrom-Json)
            }
            $lastError = ('HTTP ' + $resp.StatusCode)
        } catch {
            $lastError = $_.Exception.Message
        }
        Start-Sleep -Milliseconds $PollIntervalMs
    }
    throw ('{0} 在 {1} 秒内未就绪（{2}）：{3}' -f $Label, $TimeoutSec, $Url, $lastError)
}

function Get-HttpErrorDetail {
    param($ErrorRecord)
    $status = 0
    try { $status = [int]$ErrorRecord.Exception.Response.StatusCode } catch { $status = 0 }
    $body = ''
    try {
        $stream = $ErrorRecord.Exception.Response.GetResponseStream()
        if ($null -ne $stream) {
            $reader = New-Object System.IO.StreamReader($stream)
            $body = $reader.ReadToEnd()
            $reader.Dispose()
        }
    } catch { $body = '' }
    return [pscustomobject]@{ Status = $status; Body = $body; Message = $ErrorRecord.Exception.Message }
}

# ----------------------------------------------------------------------------
# Keycloak
# ----------------------------------------------------------------------------

<#
.SYNOPSIS
等待 Keycloak realm 的 discovery 可用，并严格校验 issuer。
#>
function Wait-KeycloakDiscovery {
    param(
        [Parameter(Mandatory = $true)]$Config,
        [int]$TimeoutSec = 240
    )
    $kc = $Config.Keycloak
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $lastError = ''
    while ((Get-Date) -lt $deadline) {
        $doc = $null
        try {
            $doc = Invoke-RestMethod -Uri $kc.DiscoveryUrl -Method Get -TimeoutSec 10
        } catch {
            $lastError = $_.Exception.Message
            $doc = $null
        }
        if ($null -ne $doc) {
            if ($doc.issuer -ne $kc.Issuer) {
                throw ('Keycloak issuer 不匹配：期望 {0}，实际 {1}（检查 --hostname/--http-port）' -f $kc.Issuer, $doc.issuer)
            }
            return $doc
        }
        Start-Sleep -Milliseconds 1500
    }
    throw ('Keycloak 在 {0} 秒内未就绪：{1}（日志见 {2}）' -f $TimeoutSec, $lastError, $kc.Log)
}

<#
.SYNOPSIS
用本地管理员账号获取 master realm 的 access token（Admin REST 用）。
#>
function Get-KeycloakAdminToken {
    param([Parameter(Mandatory = $true)]$Config)
    $kc = $Config.Keycloak
    $body = @{
        grant_type = 'password'
        client_id  = 'admin-cli'
        username   = $kc.AdminUser
        password   = $kc.AdminPassword
    }
    try {
        $resp = Invoke-RestMethod -Method Post -Uri ('{0}/realms/master/protocol/openid-connect/token' -f $kc.BaseUrl) -ContentType 'application/x-www-form-urlencoded' -Body $body -TimeoutSec 20
        return $resp.access_token
    } catch {
        $detail = Get-HttpErrorDetail -ErrorRecord $_
        throw ('获取 Keycloak 管理员 token 失败（HTTP {0}）：{1} {2}。若为 401，请确认首次启动已注入 KEYCLOAK_ADMIN，或执行 Reset-LocalCloud.ps1 重建。' -f $detail.Status, $detail.Message, $detail.Body)
    }
}

<#
.SYNOPSIS
调用 Keycloak Admin REST API（自动加 Bearer token）。
#>
function Invoke-KcAdmin {
    param(
        [Parameter(Mandatory = $true)]$Config,
        [Parameter(Mandatory = $true)][string]$Token,
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Path,
        $Body = $null
    )
    $uri = ('{0}/admin/realms{1}' -f $Config.Keycloak.BaseUrl, $Path)
    $headers = @{ Authorization = ('Bearer ' + $Token) }
    try {
        if ($null -ne $Body) {
            # 注意：用 -InputObject 而不是管道，否则单元素数组会被展开成标量（Keycloak 期望 JSON 数组）
            $json = ConvertTo-Json -InputObject $Body -Depth 20 -Compress
            $bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
            return Invoke-RestMethod -Method $Method -Uri $uri -Headers $headers -ContentType 'application/json; charset=utf-8' -Body $bytes -TimeoutSec 30
        }
        return Invoke-RestMethod -Method $Method -Uri $uri -Headers $headers -TimeoutSec 30
    } catch {
        $detail = Get-HttpErrorDetail -ErrorRecord $_
        throw ('Keycloak Admin API {0} {1} 失败（HTTP {2}）：{3} {4}' -f $Method, $Path, $detail.Status, $detail.Message, $detail.Body)
    }
}

<#
.SYNOPSIS
GET 一个列表端点并返回“真正的数组”。
说明：Windows PowerShell 5.1 的 Invoke-RestMethod 对空 JSON 数组返回 $null，
而 @($null) 会得到“含一个 $null 元素的数组”（Count=1），会导致把“无结果”误判为“找到但 id 为空”。
#>
function Get-KcList {
    param(
        [Parameter(Mandatory = $true)]$Config,
        [Parameter(Mandatory = $true)][string]$Token,
        [Parameter(Mandatory = $true)][string]$Path
    )
    $raw = Invoke-KcAdmin -Config $Config -Token $Token -Method 'GET' -Path $Path
    return @($raw | Where-Object { $null -ne $_ })
}

<#
.SYNOPSIS
判断 realm 是否已存在。
#>
function Test-KeycloakRealmExists {
    param(
        [Parameter(Mandatory = $true)]$Config,
        [Parameter(Mandatory = $true)][string]$Token
    )
    try {
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'GET' -Path ('/' + $Config.Keycloak.Realm)
        return $true
    } catch {
        if ($_.Exception.Message -match 'HTTP 404') { return $false }
        throw
    }
}

<#
.SYNOPSIS
幂等配置 fitnessanalyzer realm、桌面 public client、audience client scope、测试账号。
说明：只调用 Admin REST，不修改 Keycloak 默认认证流程（注册/邮箱验证/忘记密码保持启用）。
#>
function Set-KeycloakRealmConfiguration {
    param(
        [Parameter(Mandatory = $true)]$Config,
        [Parameter(Mandatory = $true)][string]$Token
    )
    $kc = $Config.Keycloak
    $realm = $kc.Realm

    # 1) realm：不存在则创建，随后用部分字段幂等更新
    if (-not (Test-KeycloakRealmExists -Config $Config -Token $Token)) {
        Write-LcLog ('创建 realm：{0}' -f $realm)
        $createRealm = [ordered]@{ realm = $realm; enabled = $true; displayName = 'FitnessAnalyzer (Local)' }
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'POST' -Path '' -Body $createRealm
    }
    $realmUpdate = [ordered]@{
        realm                  = $realm
        enabled                = $true
        displayName            = 'FitnessAnalyzer (Local)'
        sslRequired            = 'NONE'
        registrationAllowed    = $true
        verifyEmail            = $true
        loginWithEmailAllowed  = $true
        resetPasswordAllowed   = $true
        duplicateEmailsAllowed = $false
        editUsernameAllowed    = $false
        smtpServer             = [ordered]@{
            host               = '127.0.0.1'
            port               = '1025'
            from               = 'noreply@fitnessanalyzer.local'
            fromDisplayName    = 'FitnessAnalyzer'
            replyTo            = 'noreply@fitnessanalyzer.local'
            replyToDisplayName = 'FitnessAnalyzer'
            starttls           = 'false'
            ssl                = 'false'
            auth               = 'false'
        }
    }
    $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'PUT' -Path ('/' + $realm) -Body $realmUpdate
    Write-LcOk ('realm {0}：registration/verifyEmail/resetPassword/sslRequired=NONE/SMTP 已设置' -f $realm)

    # 2) 桌面 public client（Authorization Code + PKCE S256 + loopback）
    $clients = Get-KcList -Config $Config -Token $Token -Path ('/{0}/clients?clientId={1}' -f $realm, $kc.ClientId)
    $clientRep = [ordered]@{
        clientId                  = $kc.ClientId
        name                      = 'FitnessAnalyzer Desktop (Local)'
        description               = '桌面端 OIDC public client：Authorization Code + PKCE(S256) + loopback（本地测试，非生产）'
        enabled                   = $true
        protocol                  = 'openid-connect'
        publicClient              = $true
        bearerOnly                = $false
        standardFlowEnabled       = $true
        implicitFlowEnabled       = $false
        directAccessGrantsEnabled = $true
        serviceAccountsEnabled    = $false
        consentRequired           = $false
        fullScopeAllowed          = $true
        redirectUris              = @($kc.CallbackUri, $kc.LogoutUri)
        webOrigins                = @($kc.WebOrigin)
        attributes                = [ordered]@{
            'pkce.code.challenge.method'                = 'S256'
            'post.logout.redirect.uris'                 = $kc.LogoutUri
            'oauth2.device.authorization.grant.enabled' = 'false'
            'oidc.ciba.grant.enabled'                   = 'false'
        }
    }
    if ($clients.Count -eq 0) {
        Write-LcLog ('创建 client：{0}' -f $kc.ClientId)
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'POST' -Path ('/{0}/clients' -f $realm) -Body $clientRep
        $clients = Get-KcList -Config $Config -Token $Token -Path ('/{0}/clients?clientId={1}' -f $realm, $kc.ClientId)
    } else {
        $clientRep['id'] = $clients[0].id
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'PUT' -Path ('/{0}/clients/{1}' -f $realm, $clients[0].id) -Body $clientRep
    }
    if ($clients.Count -eq 0) { throw ('client {0} 创建后读取失败' -f $kc.ClientId) }
    $clientUuid = $clients[0].id
    Write-LcOk ('client {0}：public + standard flow + PKCE S256 + 精确 redirectUris/webOrigins（direct grant 仅供测试）' -f $kc.ClientId)

    # 3) audience client scope：fitnessanalyzer-cloud（Audience mapper → fitnessanalyzer-cloud-api）
    $scopes = Get-KcList -Config $Config -Token $Token -Path ('/{0}/client-scopes' -f $realm)
    $scope = $scopes | Where-Object { $_.name -eq $kc.ClientScope } | Select-Object -First 1
    $scopeRep = [ordered]@{
        name        = $kc.ClientScope
        description = '云 API audience scope（本地测试）：access token aud += fitnessanalyzer-cloud-api'
        protocol    = 'openid-connect'
        attributes  = [ordered]@{
            'include.in.token.scope'    = 'true'
            'display.on.consent.screen' = 'false'
        }
    }
    if ($null -eq $scope) {
        Write-LcLog ('创建 client scope：{0}' -f $kc.ClientScope)
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'POST' -Path ('/{0}/client-scopes' -f $realm) -Body $scopeRep
    } else {
        $scopeRep['id'] = $scope.id
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'PUT' -Path ('/{0}/client-scopes/{1}' -f $realm, $scope.id) -Body $scopeRep
    }
    $scopes = Get-KcList -Config $Config -Token $Token -Path ('/{0}/client-scopes' -f $realm)
    $scope = $scopes | Where-Object { $_.name -eq $kc.ClientScope } | Select-Object -First 1
    if ($null -eq $scope) { throw ('client scope {0} 创建后读取失败' -f $kc.ClientScope) }

    # 3.1) Audience mapper（存在则更新，不存在则创建）
    $mapperRep = [ordered]@{
        name            = 'audience-fitnessanalyzer-cloud-api'
        protocol        = 'openid-connect'
        protocolMapper  = 'oidc-audience-mapper'
        consentRequired = $false
        config          = [ordered]@{
            'included.custom.audience'  = $kc.Audience
            'access.token.claim'        = 'true'
            'id.token.claim'            = 'false'
            'introspection.token.claim' = 'true'
            'userinfo.token.claim'      = 'false'
        }
    }
    $mappers = Get-KcList -Config $Config -Token $Token -Path ('/{0}/client-scopes/{1}/protocol-mappers/models' -f $realm, $scope.id)
    $mapper = $mappers | Where-Object { $_.name -eq 'audience-fitnessanalyzer-cloud-api' } | Select-Object -First 1
    if ($null -eq $mapper) {
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'POST' -Path ('/{0}/client-scopes/{1}/protocol-mappers/models' -f $realm, $scope.id) -Body $mapperRep
    } else {
        $mapperRep['id'] = $mapper.id
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'PUT' -Path ('/{0}/client-scopes/{1}/protocol-mappers/models/{2}' -f $realm, $scope.id, $mapper.id) -Body $mapperRep
    }
    Write-LcOk ('client scope {0}：Audience mapper → {1}' -f $kc.ClientScope, $kc.Audience)

    # 3.2) 设为桌面 client 的默认 scope（已是默认则跳过）
    $assigned = Get-KcList -Config $Config -Token $Token -Path ('/{0}/clients/{1}/default-client-scopes' -f $realm, $clientUuid)
    $already = $assigned | Where-Object { $_.id -eq $scope.id } | Select-Object -First 1
    if ($null -eq $already) {
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'PUT' -Path ('/{0}/clients/{1}/default-client-scopes/{2}' -f $realm, $clientUuid, $scope.id)
        Write-LcOk ('{0} 默认 scope += {1}' -f $kc.ClientId, $kc.ClientScope)
    } else {
        Write-LcOk ('{0} 默认 scope 已包含 {1}' -f $kc.ClientId, $kc.ClientScope)
    }

    # 4) 测试账号（邮箱已验证、密码固定；重复执行会重设密码，保证脚本可重建）
    foreach ($u in $Config.Users) {
        $found = Get-KcList -Config $Config -Token $Token -Path ('/{0}/users?username={1}&exact=true' -f $realm, [uri]::EscapeDataString($u.Email))
        $userRep = [ordered]@{
            username      = $u.Email
            email         = $u.Email
            firstName     = $u.FirstName
            lastName      = $u.LastName
            enabled       = $true
            emailVerified = $true
        }
        if ($found.Count -eq 0) {
            Write-LcLog ('创建测试用户：{0}' -f $u.Email)
            $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'POST' -Path ('/{0}/users' -f $realm) -Body $userRep
            $found = Get-KcList -Config $Config -Token $Token -Path ('/{0}/users?username={1}&exact=true' -f $realm, [uri]::EscapeDataString($u.Email))
        } else {
            $userRep['id'] = $found[0].id
            $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'PUT' -Path ('/{0}/users/{1}' -f $realm, $found[0].id) -Body $userRep
        }
        if ($found.Count -eq 0) { throw ('测试用户 {0} 创建后读取失败' -f $u.Email) }
        $userId = $found[0].id
        $pwdRep = [ordered]@{ type = 'password'; value = $u.Password; temporary = $false }
        $null = Invoke-KcAdmin -Config $Config -Token $Token -Method 'PUT' -Path ('/{0}/users/{1}/reset-password' -f $realm, $userId) -Body $pwdRep
        Write-LcOk ('测试用户 {0}：emailVerified=true，密码已设置' -f $u.Email)
    }

    # 5) 保留默认认证流程：确认注册/重置凭据流程仍在（只读检查，不修改）
    $flows = Get-KcList -Config $Config -Token $Token -Path ('/{0}/authentication/flows' -f $realm)
    $flowNames = ($flows | ForEach-Object { $_.alias }) -join ', '
    foreach ($required in @('registration', 'reset credentials')) {
        if ($flowNames -notmatch [regex]::Escape($required)) {
            throw ('Keycloak 默认流程缺失：{0}（当前：{1}）' -f $required, $flowNames)
        }
    }
    Write-LcOk ('默认认证流程保留：registration / reset credentials 均存在（未修改）')
}

<#
.SYNOPSIS
测试 Keycloak 健康：discovery、issuer、JWKS、管理员 token。
#>
function Test-KeycloakHealth {
    param([Parameter(Mandatory = $true)]$Config)
    $kc = $Config.Keycloak
    $result = [pscustomobject]@{
        Running = $false; Port = $kc.Port; Pid = $null; Issuer = $null
        RealmReady = $false; JwksKeys = 0; AdminToken = $false; Error = $null
    }
    if (-not (Test-TcpPort -Port $kc.Port)) {
        $result.Error = ('端口 {0} 未监听' -f $kc.Port)
        return $result
    }
    $result.Running = $true
    $result.Pid = Get-PortOwnerPid -Port $kc.Port
    try {
        # 基础就绪只看 master realm：首次启动时 fitnessanalyzer realm 还不存在，属正常状态
        $masterDiscovery = ('{0}/realms/master/.well-known/openid-configuration' -f $kc.BaseUrl)
        $masterIssuer = ('{0}/realms/master' -f $kc.BaseUrl)
        $masterDoc = Invoke-RestMethod -Uri $masterDiscovery -Method Get -TimeoutSec 10
        if ($masterDoc.issuer -ne $masterIssuer) {
            throw ('master issuer 不匹配：期望 {0}，实际 {1}' -f $masterIssuer, $masterDoc.issuer)
        }
        $result.AdminToken = $null -ne (Get-KeycloakAdminToken -Config $Config)
        # 业务 realm：已存在则记录 issuer/JWKS；不存在时不视为错误（由配置阶段创建）
        try {
            $faDoc = Invoke-RestMethod -Uri $kc.DiscoveryUrl -Method Get -TimeoutSec 10
            if ($faDoc.issuer -eq $kc.Issuer) {
                $result.Issuer = $faDoc.issuer
                $result.RealmReady = $true
                $jwks = Invoke-RestMethod -Uri $faDoc.jwks_uri -Method Get -TimeoutSec 10
                if ($null -ne $jwks.keys) { $result.JwksKeys = @($jwks.keys).Count }
            }
        } catch { }
    } catch {
        $result.Error = $_.Exception.Message
    }
    return $result
}

<#
.SYNOPSIS
测试 MailHog 健康：SMTP 端口 + 收件 API。
#>
function Test-MailHogHealth {
    param([Parameter(Mandatory = $true)]$Config)
    $mh = $Config.MailHog
    $result = [pscustomobject]@{
        Running = $false; SmtpPort = $mh.SmtpPort; ApiPort = $mh.ApiPort
        Pid = $null; MessageCount = 0; UiUrl = $mh.UiUrl; Error = $null
    }
    if (-not (Test-TcpPort -Port $mh.ApiPort)) {
        $result.Error = ('端口 {0} 未监听' -f $mh.ApiPort)
        return $result
    }
    $result.Running = $true
    $result.Pid = Get-PortOwnerPid -Port $mh.ApiPort
    try {
        $resp = Invoke-RestMethod -Uri ('{0}?limit=1' -f $mh.ApiMessages) -Method Get -TimeoutSec 10
        $result.MessageCount = [int]$resp.total
    } catch {
        $result.Error = $_.Exception.Message
    }
    return $result
}

# ----------------------------------------------------------------------------
# PostgreSQL
# ----------------------------------------------------------------------------

<#
.SYNOPSIS
执行一条 PostgreSQL 查询并返回去空白后的文本；失败抛错。

.DESCRIPTION
两种模式，对调用方输出一致：
  1) 便携包自带 psql.exe（完整 EDB 发行包）→ psql -t -A；
  2) 精简包（zonky embedded-postgres-binaries，只有 initdb/pg_ctl/postgres）→
     Java 单文件 JDBC helper（scripts/dev/LocalCloudSql.java + .local-cloud/bin/pgjdbc/postgresql-*.jar），
     因此启动脚本不依赖 psql.exe / createdb.exe。
#>
function Invoke-PgQuery {
    param(
        [Parameter(Mandatory = $true)]$Config,
        [string]$Database = 'postgres',
        [Parameter(Mandatory = $true)][string]$Sql
    )
    $pg = $Config.Postgres
    $psql = Join-Path $pg.Home 'bin\psql.exe'
    if (Test-Path -LiteralPath $psql) {
        $env:PGCONNECT_TIMEOUT = '5'
        # 原生程序的 stderr 在 $ErrorActionPreference=Stop 下会被当成终止错误，这里临时降级
        $previousEap = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        $output = & $psql -w -h $pg.Host -p $pg.Port -U $pg.User -d $Database -t -A -c $Sql 2>&1
        $exit = $LASTEXITCODE
        $ErrorActionPreference = $previousEap
        Remove-Item Env:\PGCONNECT_TIMEOUT -ErrorAction SilentlyContinue
        if ($exit -ne 0) {
            throw ('psql 执行失败（exit={0}）：{1}' -f $exit, (($output | Out-String).Trim()))
        }
        return (($output | Out-String).Trim())
    }

    # ---- JDBC helper 模式（zonky 精简包无 psql）----
    $java = Get-Command java -ErrorAction SilentlyContinue
    if ($null -eq $java) {
        throw '未找到 java：JDBC 模式需要 Java 17+（或改用带 psql.exe 的完整 PostgreSQL 发行包）'
    }
    $jar = $pg.JdbcJar
    $helper = Join-Path $Config.ScriptsDevDir 'LocalCloudSql.java'
    if (-not (Test-Path -LiteralPath $jar)) {
        throw ('缺少 PostgreSQL JDBC 驱动：{0}（见 docs/3.4-B_本地认证环境.md §4.2）' -f $jar)
    }
    if (-not (Test-Path -LiteralPath $helper)) {
        throw ('缺少 JDBC helper：{0}' -f $helper)
    }
    $url = ('jdbc:postgresql://{0}:{1}/{2}' -f $pg.Host, $pg.Port, $Database)
    $previousEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $output = & java -cp $jar $helper $url $pg.User $pg.Password $Sql 2>&1
    $exit = $LASTEXITCODE
    $ErrorActionPreference = $previousEap
    if ($exit -ne 0) {
        throw ('JDBC 查询失败（exit={0}）：{1}' -f $exit, (($output | Out-String).Trim()))
    }
    return (($output | Out-String).Trim())
}

<#
.SYNOPSIS
测试 PostgreSQL 健康：SELECT 1、版本、目标库与编码。
#>
function Test-PostgresHealth {
    param([Parameter(Mandatory = $true)]$Config)
    $pg = $Config.Postgres
    $result = [pscustomobject]@{
        Running = $false; Port = $pg.Port; Pid = $null; Version = $null
        Database = $null; Encoding = $null; QueryOne = $null; Error = $null
    }
    if (-not (Test-TcpPort -Port $pg.Port)) {
        $result.Error = ('端口 {0} 未监听' -f $pg.Port)
        return $result
    }
    $result.Running = $true
    $result.Pid = Get-PortOwnerPid -Port $pg.Port
    try {
        $result.QueryOne = Invoke-PgQuery -Config $Config -Database $pg.Database -Sql 'SELECT 1'
        $result.Version = Invoke-PgQuery -Config $Config -Database $pg.Database -Sql 'SHOW server_version'
        $result.Database = Invoke-PgQuery -Config $Config -Database $pg.Database -Sql 'SELECT current_database()'
        $result.Encoding = Invoke-PgQuery -Config $Config -Database $pg.Database -Sql "SELECT pg_encoding_to_char(encoding) FROM pg_database WHERE datname='fitnessanalyzer'"
    } catch {
        $result.Error = $_.Exception.Message
    }
    return $result
}

# ----------------------------------------------------------------------------
# Keycloak 数据目录 junction（把 KC 的 <home>\data 指向 .local-cloud/keycloak-data）
# ----------------------------------------------------------------------------

<#
.SYNOPSIS
确保 <KeycloakHome>\data 是指向 .local-cloud/keycloak-data 的目录联接（幂等）。
#>
function Initialize-KeycloakDataDir {
    param([Parameter(Mandatory = $true)]$Config)
    $kc = $Config.Keycloak
    $link = Join-Path $kc.Home 'data'
    $target = $Config.KeycloakData

    if (-not (Test-Path -LiteralPath $kc.Home)) {
        throw ('Keycloak 未解压：{0}（见 docs/3.4-B_本地认证环境.md 的下载/解压步骤）' -f $kc.Home)
    }
    if (-not (Test-Path -LiteralPath $target)) {
        New-Item -ItemType Directory -Force -Path $target | Out-Null
    }
    if (Test-Path -LiteralPath $link) {
        $item = Get-Item -LiteralPath $link -Force
        if ($item.LinkType -eq 'Junction') {
            $currentTarget = @($item.Target)[0]
            $a = $null; $b = $null
            try { $a = (Resolve-Path -LiteralPath $currentTarget -ErrorAction Stop).Path } catch { $a = $currentTarget }
            try { $b = (Resolve-Path -LiteralPath $target -ErrorAction Stop).Path } catch { $b = $target }
            if ($a -ne $b) {
                throw ('{0} 已链接到 {1}，与期望 {2} 不一致；请运行 Reset-LocalCloud.ps1 清理' -f $link, $currentTarget, $target)
            }
            Write-LcOk ('Keycloak data 已链接到 {0}' -f $target)
            return
        }
        # 历史遗留的真实目录：内容迁移到 keycloak-data 后改为 junction
        Write-LcWarn ('{0} 是真实目录，迁移内容到 {1} 后建立 junction' -f $link, $target)
        Get-ChildItem -LiteralPath $link -Force | ForEach-Object {
            Move-Item -LiteralPath $_.FullName -Destination $target -Force
        }
        & cmd.exe /c rmdir $link | Out-Null
        if (Test-Path -LiteralPath $link) { throw ('移除目录失败：{0}' -f $link) }
    }
    New-Item -ItemType Junction -Path $link -Target $target | Out-Null
    Write-LcOk ('Keycloak data → {0}（junction）' -f $target)
}

<#
.SYNOPSIS
移除 Keycloak data junction（只删链接，不删数据），供 Reset 使用。
#>
function Remove-KeycloakDataJunction {
    param([Parameter(Mandatory = $true)]$Config)
    $link = Join-Path $Config.Keycloak.Home 'data'
    if (-not (Test-Path -LiteralPath $link)) { return }
    $item = Get-Item -LiteralPath $link -Force
    if ($item.LinkType -eq 'Junction') {
        & cmd.exe /c rmdir $link | Out-Null
        if (Test-Path -LiteralPath $link) { throw ('移除 junction 失败：{0}' -f $link) }
        Write-LcLog ('已移除 Keycloak data junction：{0}' -f $link)
    } else {
        Write-LcWarn ('{0} 不是 junction，Reset 跳过（内容需手动确认）' -f $link)
    }
}

<#
.SYNOPSIS
判断 Keycloak 的 dev-file 数据库是否已初始化。
#>
function Test-KeycloakInitialized {
    param([Parameter(Mandatory = $true)]$Config)
    $dataDir = $Config.KeycloakData
    if (-not (Test-Path -LiteralPath $dataDir)) { return $false }
    $db = Get-ChildItem -LiteralPath $dataDir -Recurse -Filter 'keycloakdb*.mv.db' -ErrorAction SilentlyContinue | Select-Object -First 1
    return ($null -ne $db)
}

# ----------------------------------------------------------------------------
# 状态文件（.local-cloud/STATE.md，供其他代理/联调读取）
# ----------------------------------------------------------------------------

<#
.SYNOPSIS
写入 .local-cloud/STATE.md：端口、URL、账号、脚本路径、健康状态。
#>
function Write-LocalCloudState {
    param(
        [Parameter(Mandatory = $true)]$Config,
        $KeycloakHealth = $null,
        $MailHogHealth = $null,
        $PostgresHealth = $null,
        [string]$Note = ''
    )
    $kc = $Config.Keycloak
    $mh = $Config.MailHog
    $pg = $Config.Postgres
    $now = Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'
    $statusOf = {
        param($h)
        if ($null -eq $h) { return 'unknown' }
        if ($h.Running -and -not $h.Error) { return 'UP' }
        if ($h.Running) { return ('DEGRADED: ' + $h.Error) }
        return ('DOWN: ' + $h.Error)
    }
    $kcStatus = & $statusOf $KeycloakHealth
    $mhStatus = & $statusOf $MailHogHealth
    $pgStatus = & $statusOf $PostgresHealth
    $nl = [Environment]::NewLine
    $users = ($Config.Users | ForEach-Object { ('| {0} | {1} |' -f $_.Email, $_.Password) }) -join $nl

    $text = @"
# FitnessAnalyzer 3.4-B 本地认证环境（.local-cloud）

> 由 scripts/dev/Status-LocalCloud.ps1 / Start-LocalCloud.ps1 生成或刷新。仅限本机测试，**禁止**用于生产或公网暴露。
> 更新于：$now

## 服务与端口

| 服务 | 地址/端口 | 状态 |
| --- | --- | --- |
| Keycloak 26.8.2（realm=$($kc.Realm)，start-dev） | http://127.0.0.1:8180 | $kcStatus |
| MailHog 1.0.1（SMTP） | 127.0.0.1:1025 | $mhStatus |
| MailHog 1.0.1（Web UI / API） | http://127.0.0.1:8025 | $mhStatus |
| PostgreSQL $($pg.Version)（db=$($pg.Database)） | 127.0.0.1:55432 | $pgStatus |

## OIDC 契约

- issuer：$($kc.Issuer)
- discovery：$($kc.DiscoveryUrl)
- client：$($kc.ClientId)（public，standard flow + PKCE S256，redirectUris 精确匹配 $($kc.CallbackUri) 与 $($kc.LogoutUri)）
- client scope：$($kc.ClientScope)（Audience mapper → $($kc.Audience)，已设为 client 默认 scope）
- access token 期望：iss=$($kc.Issuer)、aud 含 $($kc.Audience)、azp=$($kc.ClientId)
- direct access grants（password grant）仅本地测试开启，生产必须关闭

## 本地账号（仅测试）

| 账号 | 密码 |
| --- | --- |
| Keycloak 管理员 $($kc.AdminUser)（master realm） | $($kc.AdminPassword) |
$users

## PostgreSQL

- 连接串：$($pg.JdbcUrl)
- 用户/密码：$($pg.User) / $($pg.Password)（initdb 超级用户、库 owner；本机 pg_hba 为 trust，127.0.0.1 免密也放行）
- 数据目录：$($pg.DataDir)
- 二进制：zonky embedded-postgres-binaries 16.8.0（精简包，无 psql/createdb；脚本用 Java/JDBC helper 执行 DDL 与健康检查）
- JDBC 驱动：.local-cloud/bin/pgjdbc/postgresql-42.7.4.jar；helper：scripts/dev/LocalCloudSql.java

## 脚本

    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Start-LocalCloud.ps1
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Status-LocalCloud.ps1
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Stop-LocalCloud.ps1
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Reset-LocalCloud.ps1   # 清空 realm/数据库并重启

- 日志目录：.local-cloud/logs/（keycloak.log / keycloak.err.log / mailhog.log / mailhog.err.log / postgres.log / *.transcript.log）
- 详细文档：docs/3.4-B_本地认证环境.md

$Note
"@
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Config.StateFile, $text, $utf8)
}

# ----------------------------------------------------------------------------
# 停止全部服务（Stop / Reset 共用）
# ----------------------------------------------------------------------------

<#
.SYNOPSIS
幂等停止全部本地认证服务：Keycloak → MailHog → PostgreSQL。
#>
function Stop-AllLocalCloudServices {
    param([Parameter(Mandatory = $true)]$Config)
    $kc = $Config.Keycloak
    $mh = $Config.MailHog
    $pg = $Config.Postgres

    # 1) Keycloak：8180 的监听者就是 kc.bat 拉起的 java 进程
    $kcPid = Get-PortOwnerPid -Port $kc.Port
    if ($null -eq $kcPid) {
        Write-LcOk ('Keycloak 未运行（端口 {0} 空闲）' -f $kc.Port)
    } else {
        Stop-LcProcess -ProcessId $kcPid -Label 'Keycloak（java）'
        Wait-TcpPortClosed -Port $kc.Port -TimeoutSec 60 -Label 'Keycloak'
        Write-LcOk ('Keycloak 已停止（PID {0}）' -f $kcPid)
    }
    Stop-LcProcessFromPidFile -PidFile $kc.PidFile -Label 'Keycloak wrapper'

    # 2) MailHog：优先 PID 文件，其次端口监听者
    $mhPid = $null
    if (Test-Path -LiteralPath $mh.PidFile) {
        $rawPid = 0
        $rawText = (Get-Content -LiteralPath $mh.PidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
        if ([int]::TryParse(([string]$rawText).Trim(), [ref]$rawPid)) { $mhPid = $rawPid }
    }
    if ($null -eq $mhPid) { $mhPid = Get-PortOwnerPid -Port $mh.ApiPort }
    if ($null -eq $mhPid) {
        Write-LcOk ('MailHog 未运行（端口 {0} 空闲）' -f $mh.ApiPort)
    } else {
        Stop-LcProcess -ProcessId $mhPid -Label 'MailHog'
        Wait-TcpPortClosed -Port $mh.ApiPort -TimeoutSec 30 -Label 'MailHog API'
        Wait-TcpPortClosed -Port $mh.SmtpPort -TimeoutSec 30 -Label 'MailHog SMTP'
        Write-LcOk ('MailHog 已停止（PID {0}）' -f $mhPid)
    }
    Remove-Item -LiteralPath $mh.PidFile -Force -ErrorAction SilentlyContinue

    # 3) PostgreSQL：pg_ctl stop（fast，等待关闭）
    $pgCtl = Join-Path $pg.Home 'bin\pg_ctl.exe'
    $isRunning = $false
    if (Test-Path -LiteralPath (Join-Path $pg.DataDir 'PG_VERSION')) {
        & $pgCtl -D $pg.DataDir status 2>&1 | Out-Null
        $isRunning = ($LASTEXITCODE -eq 0)
    }
    if (-not $isRunning) {
        Write-LcOk ('PostgreSQL 未运行（端口 {0} 空闲）' -f $pg.Port)
    } else {
        $out = & $pgCtl -D $pg.DataDir stop -m fast -w -t 90 2>&1
        if ($LASTEXITCODE -ne 0) {
            throw ('pg_ctl stop 失败（exit={0}）：{1}（日志：{2}）' -f $LASTEXITCODE, (($out | Out-String).Trim()), $pg.Log)
        }
        Wait-TcpPortClosed -Port $pg.Port -TimeoutSec 60 -Label 'PostgreSQL'
        Write-LcOk 'PostgreSQL 已停止'
    }
    Remove-Item -LiteralPath $pg.PidFile -Force -ErrorAction SilentlyContinue
}

