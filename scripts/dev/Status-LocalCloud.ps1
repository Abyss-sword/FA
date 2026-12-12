#requires -Version 5.1
<#
.SYNOPSIS
查看 FitnessAnalyzer 3.4-B 本地认证环境状态，并校验 OIDC/数据库契约。

.DESCRIPTION
- 输出 Keycloak / MailHog / PostgreSQL 的端口、PID、健康状态与关键指标；
- 用 Admin REST 校验 realm、public client（PKCE S256、精确 redirectUris）、audience scope；
- 用测试账号 A 走 password grant，校验 access token 的 iss/aud/azp（仅本地测试）；
- 刷新 .local-cloud/STATE.md（供其他代理/联调读取）；
- 全部健康返回 0，任一失败返回 1（适合脚本/CI 轮询）。

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Status-LocalCloud.ps1
#>
param(
    [switch]$NoState
)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\LocalCloud.Common.ps1"

$Config = Get-LocalCloudConfig
Initialize-LocalCloudDirectories -Config $Config

$transcriptPath = Join-Path $Config.LogDir ('status-{0}.transcript.log' -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
try { Start-Transcript -Path $transcriptPath -Force | Out-Null } catch { }

$script:CheckResults = @()

function Add-ContractCheck {
    param(
        [Parameter(Mandatory = $true)][string]$Name,
        [Parameter(Mandatory = $true)][bool]$Ok,
        [string]$Detail = ''
    )
    $script:CheckResults += [pscustomobject]@{ Name = $Name; Ok = $Ok; Detail = $Detail }
    if ($Ok) {
        Write-Host ('  [PASS] {0}  {1}' -f $Name, $Detail) -ForegroundColor Green
    } else {
        Write-Host ('  [FAIL] {0}  {1}' -f $Name, $Detail) -ForegroundColor Red
    }
}

function ConvertFrom-Base64UrlString {
    param([Parameter(Mandatory = $true)][string]$Value)
    $s = $Value.Replace('-', '+').Replace('_', '/')
    switch ($s.Length % 4) {
        2 { $s = $s + '==' }
        3 { $s = $s + '=' }
    }
    return [System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String($s))
}

function Get-JwtPayload {
    param([Parameter(Mandatory = $true)][string]$Jwt)
    $parts = $Jwt.Split('.')
    if ($parts.Length -lt 2) { throw 'JWT 格式不正确' }
    return (ConvertFrom-Base64UrlString -Value $parts[1] | ConvertFrom-Json)
}

$failed = $false
try {
    Write-LcStep '本地认证环境状态（3.4-B）'
    Write-LcLog ('仓库：{0}' -f $Config.RepoRoot)

    $kcHealth = Test-KeycloakHealth -Config $Config
    $mhHealth = Test-MailHogHealth -Config $Config
    $pgHealth = Test-PostgresHealth -Config $Config

    $rows = @(
        [pscustomobject]@{ Service = 'Keycloak'; Endpoint = ('http://127.0.0.1:{0}' -f $Config.Keycloak.Port); Pid = $kcHealth.Pid; Status = $(if ($kcHealth.Running -and -not $kcHealth.Error) { 'UP' } elseif ($kcHealth.Running) { 'DEGRADED' } else { 'DOWN' }); Detail = $(if ($kcHealth.Error) { $kcHealth.Error } else { 'issuer=' + $kcHealth.Issuer + ' jwks=' + $kcHealth.JwksKeys + ' adminToken=' + $kcHealth.AdminToken }) }
        [pscustomobject]@{ Service = 'MailHog'; Endpoint = ('http://127.0.0.1:{0}' -f $Config.MailHog.ApiPort); Pid = $mhHealth.Pid; Status = $(if ($mhHealth.Running -and -not $mhHealth.Error) { 'UP' } elseif ($mhHealth.Running) { 'DEGRADED' } else { 'DOWN' }); Detail = $(if ($mhHealth.Error) { $mhHealth.Error } else { 'smtp=1025 messages=' + $mhHealth.MessageCount }) }
        [pscustomobject]@{ Service = 'PostgreSQL'; Endpoint = ('127.0.0.1:{0}' -f $Config.Postgres.Port); Pid = $pgHealth.Pid; Status = $(if ($pgHealth.Running -and -not $pgHealth.Error) { 'UP' } elseif ($pgHealth.Running) { 'DEGRADED' } else { 'DOWN' }); Detail = $(if ($pgHealth.Error) { $pgHealth.Error } else { 'version=' + $pgHealth.Version + ' db=' + $pgHealth.Database + ' encoding=' + $pgHealth.Encoding }) }
    )
    $rows | Format-Table -AutoSize | Out-String | Write-Host

    if ($kcHealth.Error) { Write-LcError ('Keycloak：{0}' -f $kcHealth.Error); $failed = $true }
    if ($mhHealth.Error) { Write-LcError ('MailHog：{0}' -f $mhHealth.Error); $failed = $true }
    if ($pgHealth.Error) { Write-LcError ('PostgreSQL：{0}' -f $pgHealth.Error); $failed = $true }

    # ---------------- Keycloak 契约校验 ----------------
    Write-LcStep 'Keycloak / OIDC 契约校验'
    if ($kcHealth.Running -and -not $kcHealth.Error) {
        $kc = $Config.Keycloak
        $token = Get-KeycloakAdminToken -Config $Config
        Add-ContractCheck -Name '管理员 token' -Ok ($null -ne $token) -Detail ('admin=' + $kc.AdminUser)

        $realmRep = Invoke-KcAdmin -Config $Config -Token $token -Method 'GET' -Path ('/' + $kc.Realm)
        Add-ContractCheck -Name 'realm registrationAllowed' -Ok ([bool]$realmRep.registrationAllowed) -Detail ([string]$realmRep.registrationAllowed)
        Add-ContractCheck -Name 'realm verifyEmail' -Ok ([bool]$realmRep.verifyEmail) -Detail ([string]$realmRep.verifyEmail)
        Add-ContractCheck -Name 'realm loginWithEmailAllowed' -Ok ([bool]$realmRep.loginWithEmailAllowed) -Detail ([string]$realmRep.loginWithEmailAllowed)
        Add-ContractCheck -Name 'realm resetPasswordAllowed' -Ok ([bool]$realmRep.resetPasswordAllowed) -Detail ([string]$realmRep.resetPasswordAllowed)
        Add-ContractCheck -Name 'realm duplicateEmailsAllowed=false' -Ok (-not [bool]$realmRep.duplicateEmailsAllowed) -Detail ([string]$realmRep.duplicateEmailsAllowed)
        Add-ContractCheck -Name 'realm sslRequired=NONE' -Ok ($realmRep.sslRequired -eq 'NONE') -Detail ([string]$realmRep.sslRequired)
        $smtp = $realmRep.smtpServer
        $smtpOk = ($smtp.host -eq '127.0.0.1') -and ($smtp.port -eq '1025') -and ($smtp.from -eq 'noreply@fitnessanalyzer.local') -and ($smtp.starttls -eq 'false') -and ($smtp.ssl -eq 'false') -and ($smtp.auth -eq 'false')
        Add-ContractCheck -Name 'realm SMTP → MailHog' -Ok $smtpOk -Detail ('host=' + $smtp.host + ' port=' + $smtp.port + ' from=' + $smtp.from + ' starttls=' + $smtp.starttls + ' ssl=' + $smtp.ssl + ' auth=' + $smtp.auth)

        $clients = Get-KcList -Config $Config -Token $token -Path ('/{0}/clients?clientId={1}' -f $kc.Realm, $kc.ClientId)
        $client = $clients | Select-Object -First 1
        Add-ContractCheck -Name 'client 存在' -Ok ($null -ne $client) -Detail $kc.ClientId
        if ($null -ne $client) {
            Add-ContractCheck -Name 'client publicClient' -Ok ([bool]$client.publicClient) -Detail ([string]$client.publicClient)
            Add-ContractCheck -Name 'client standardFlowEnabled' -Ok ([bool]$client.standardFlowEnabled) -Detail ([string]$client.standardFlowEnabled)
            Add-ContractCheck -Name 'client implicitFlowEnabled=false' -Ok (-not [bool]$client.implicitFlowEnabled) -Detail ([string]$client.implicitFlowEnabled)
            Add-ContractCheck -Name 'client directAccessGrantsEnabled（仅测试）' -Ok ([bool]$client.directAccessGrantsEnabled) -Detail ([string]$client.directAccessGrantsEnabled)
            $redirects = @($client.redirectUris)
            $redirectOk = ($redirects -contains $kc.CallbackUri) -and ($redirects -contains $kc.LogoutUri) -and ($redirects.Count -eq 2)
            Add-ContractCheck -Name 'client redirectUris 精确 2 条' -Ok $redirectOk -Detail ($redirects -join ' | ')
            $origins = @($client.webOrigins)
            Add-ContractCheck -Name 'client webOrigins' -Ok (($origins.Count -eq 1) -and ($origins[0] -eq $kc.WebOrigin)) -Detail ($origins -join ' | ')
            Add-ContractCheck -Name 'client PKCE S256' -Ok ($client.attributes.'pkce.code.challenge.method' -eq 'S256') -Detail ([string]$client.attributes.'pkce.code.challenge.method')
            Add-ContractCheck -Name 'client post logout redirect' -Ok ($client.attributes.'post.logout.redirect.uris' -eq $kc.LogoutUri) -Detail ([string]$client.attributes.'post.logout.redirect.uris')

            $scopes = Get-KcList -Config $Config -Token $token -Path ('/{0}/client-scopes' -f $kc.Realm)
            $scope = $scopes | Where-Object { $_.name -eq $kc.ClientScope } | Select-Object -First 1
            Add-ContractCheck -Name 'client scope 存在' -Ok ($null -ne $scope) -Detail $kc.ClientScope
            if ($null -ne $scope) {
                $mappers = Get-KcList -Config $Config -Token $token -Path ('/{0}/client-scopes/{1}/protocol-mappers/models' -f $kc.Realm, $scope.id)
                $mapper = $mappers | Where-Object { ($_.protocolMapper -eq 'oidc-audience-mapper') -and ($_.config.'included.custom.audience' -eq $kc.Audience) } | Select-Object -First 1
                Add-ContractCheck -Name 'Audience mapper' -Ok ($null -ne $mapper) -Detail ('audience=' + $kc.Audience)
                $defaults = Get-KcList -Config $Config -Token $token -Path ('/{0}/clients/{1}/default-client-scopes' -f $kc.Realm, $client.id)
                $assigned = $defaults | Where-Object { $_.id -eq $scope.id } | Select-Object -First 1
                Add-ContractCheck -Name 'client 默认包含 audience scope' -Ok ($null -ne $assigned) -Detail $kc.ClientScope
            }
        }

        # discovery / jwks 细节
        $doc = Invoke-RestMethod -Uri $kc.DiscoveryUrl -Method Get -TimeoutSec 10
        Add-ContractCheck -Name 'discovery issuer 精确匹配' -Ok ($doc.issuer -eq $kc.Issuer) -Detail $doc.issuer
        $jwks = Invoke-RestMethod -Uri $doc.jwks_uri -Method Get -TimeoutSec 10
        Add-ContractCheck -Name 'JWKS 可用' -Ok (@($jwks.keys).Count -gt 0) -Detail ('keys=' + @($jwks.keys).Count + ' kid0=' + @($jwks.keys)[0].kid)

        # 测试账号 A：password grant（仅本地测试）→ 校验 iss/aud/azp
        $userA = $Config.Users[0]
        $tokenResp = $null
        try {
            $tokenBody = @{
                grant_type = 'password'
                client_id  = $kc.ClientId
                username   = $userA.Email
                password   = $userA.Password
                scope      = 'openid profile email'
            }
            $tokenResp = Invoke-RestMethod -Method Post -Uri $kc.TokenUrl -ContentType 'application/x-www-form-urlencoded' -Body $tokenBody -TimeoutSec 20
        } catch {
            $detail = Get-HttpErrorDetail -ErrorRecord $_
            Add-ContractCheck -Name '测试账号 A password grant' -Ok $false -Detail ('HTTP ' + $detail.Status + ' ' + $detail.Body)
        }
        if ($null -ne $tokenResp) {
            Add-ContractCheck -Name '测试账号 A password grant' -Ok ($null -ne $tokenResp.access_token) -Detail ('token_len=' + ([string]$tokenResp.access_token).Length + ' expires_in=' + $tokenResp.expires_in)
            $claims = Get-JwtPayload -Jwt $tokenResp.access_token
            Add-ContractCheck -Name 'access token iss' -Ok ($claims.iss -eq $kc.Issuer) -Detail $claims.iss
            $auds = @($claims.aud)
            Add-ContractCheck -Name 'access token aud 含云 API' -Ok ($auds -contains $kc.Audience) -Detail ($auds -join ', ')
            Add-ContractCheck -Name 'access token azp=desktop client' -Ok ($claims.azp -eq $kc.ClientId) -Detail ([string]$claims.azp)
            Add-ContractCheck -Name 'access token email_verified' -Ok ([bool]$claims.email_verified) -Detail ([string]$claims.email_verified)
        }
    } else {
        Add-ContractCheck -Name 'Keycloak 契约校验' -Ok $false -Detail 'Keycloak 未就绪'
    }

    # ---------------- 汇总 ----------------
    Write-LcStep '汇总'
    $failedChecks = @($script:CheckResults | Where-Object { -not $_.Ok })
    if ($failedChecks.Count -eq 0) {
        Write-LcOk ('全部契约检查通过（{0} 项）' -f $script:CheckResults.Count)
    } else {
        Write-LcError ('{0}/{1} 项契约检查失败' -f $failedChecks.Count, $script:CheckResults.Count)
        $failed = $true
    }

    if (-not $NoState) {
        $note = ('> 最近一次状态检查：{0}；契约检查 {1}/{2} 通过。' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), ($script:CheckResults.Count - $failedChecks.Count), $script:CheckResults.Count)
        Write-LocalCloudState -Config $Config -KeycloakHealth $kcHealth -MailHogHealth $mhHealth -PostgresHealth $pgHealth -Note $note
        Write-LcOk ('状态文件已更新：{0}' -f $Config.StateFile)
    }
} catch {
    Write-LcError $_.Exception.Message
    $failed = $true
} finally {
    try { Stop-Transcript | Out-Null } catch { }
}

if ($failed) { exit 1 } else { exit 0 }
