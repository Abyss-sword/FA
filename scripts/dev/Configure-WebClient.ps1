#requires -Version 5.1
<#
.SYNOPSIS
  Creates or updates the confidential OIDC client used by the local website BFF.

.DESCRIPTION
  Local-development helper only. It configures the client "fitnessanalyzer-web" in the
  local Keycloak realm, assigns the existing "fitnessanalyzer-cloud" client scope (so access
  tokens carry the Cloud Server audience), and writes the client secret to
  .local-cloud/website-server.env, which is git-ignored and read only by the BFF.

  The script is idempotent: running it again updates the same client, keeps the same secret
  unless Keycloak has none, and rewrites the local env file. The desktop client is never
  modified. Nothing is printed except the client id, redirect URIs, scope names and a masked
  secret suffix.

  LOCAL ONLY: the redirect URI is http://127.0.0.1:8090/auth/callback. Do not deploy this
  client or its secret to a public environment.

.PARAMETER KeycloakBaseUrl
  Keycloak base URL (default http://127.0.0.1:8180).

.PARAMETER Realm
  Realm name (default fitnessanalyzer).

.PARAMETER WebPort
  Website BFF port (default 8090). Only 127.0.0.1 is used.

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Configure-WebClient.ps1
#>
[CmdletBinding()]
param(
    [string]$KeycloakBaseUrl = 'http://127.0.0.1:8180',
    [string]$Realm = 'fitnessanalyzer',
    [int]$WebPort = 8090
)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\LocalCloud.Common.ps1"

$Config = Get-LocalCloudConfig
# Allow explicit overrides without mutating the shared config defaults.
$Config.Keycloak.BaseUrl = $KeycloakBaseUrl.TrimEnd('/')
$Config.Keycloak.Realm = $Realm

$clientId = 'fitnessanalyzer-web'
$redirectUri = ('http://127.0.0.1:{0}/auth/callback' -f $WebPort)
$webOrigin = ('http://127.0.0.1:{0}' -f $WebPort)
$postLogoutRedirectUri = ('http://127.0.0.1:{0}/' -f $WebPort)
$envFile = Join-Path $Config.Root 'website-server.env'
$requiredScopes = @('profile', 'email', $Config.Keycloak.ClientScope)

Write-Host ('[configure-web] Keycloak {0} realm={1}' -f $Config.Keycloak.BaseUrl, $Realm)

# 1) Preflight: the local environment must be running. Do not start/stop shared services here.
try {
    $discovery = Invoke-RestMethod -Uri ('{0}/realms/{1}/.well-known/openid-configuration' -f $Config.Keycloak.BaseUrl, $Realm) -TimeoutSec 10
} catch {
    throw ('Keycloak discovery 不可用（{0}）。请先运行 scripts/dev/Start-LocalCloud.ps1。' -f $Config.Keycloak.BaseUrl)
}
foreach ($field in @('issuer', 'authorization_endpoint', 'token_endpoint', 'jwks_uri', 'end_session_endpoint', 'revocation_endpoint')) {
    if ([string]::IsNullOrWhiteSpace($discovery.$field)) {
        throw ('Keycloak discovery 缺少字段：{0}' -f $field)
    }
}
if ($discovery.issuer -ne ('{0}/realms/{1}' -f $Config.Keycloak.BaseUrl, $Realm)) {
    throw ('Keycloak issuer 与预期不一致：{0}' -f $discovery.issuer)
}
Write-Host ('[configure-web] discovery OK issuer={0}' -f $discovery.issuer)

$token = Get-KeycloakAdminToken -Config $Config

# 2) Create or update the confidential web client. Never touches fitnessanalyzer-desktop.
$clients = @(Get-KcList -Config $Config -Token $token -Path ('/{0}/clients?clientId={1}' -f $Realm, $clientId))
$clientRep = [ordered]@{
    clientId                  = $clientId
    name                      = 'FitnessAnalyzer Website BFF (Local)'
    description               = 'Confidential server-side OIDC client for the local website BFF: Authorization Code + PKCE(S256), token stored only in server memory.'
    enabled                   = $true
    protocol                  = 'openid-connect'
    publicClient              = $false
    bearerOnly                = $false
    standardFlowEnabled       = $true
    implicitFlowEnabled       = $false
    directAccessGrantsEnabled = $false
    serviceAccountsEnabled    = $false
    consentRequired           = $false
    fullScopeAllowed          = $true
    rootUrl                   = $webOrigin
    baseUrl                   = '/'
    redirectUris              = @($redirectUri)
    webOrigins                = @($webOrigin)
    attributes                = [ordered]@{
        'pkce.code.challenge.method'                = 'S256'
        'post.logout.redirect.uris'                 = $postLogoutRedirectUri
        'oauth2.device.authorization.grant.enabled' = 'false'
        'oidc.ciba.grant.enabled'                   = 'false'
    }
}

if ($clients.Count -eq 0) {
    Write-Host ('[configure-web] 创建 client {0}' -f $clientId)
    $null = Invoke-KcAdmin -Config $Config -Token $token -Method 'POST' -Path ('/{0}/clients' -f $Realm) -Body $clientRep
} else {
    Write-Host ('[configure-web] 更新已存在的 client {0}' -f $clientId)
    $clientRep['id'] = $clients[0].id
    $null = Invoke-KcAdmin -Config $Config -Token $token -Method 'PUT' -Path ('/{0}/clients/{1}' -f $Realm, $clients[0].id) -Body $clientRep
}

$clients = @(Get-KcList -Config $Config -Token $token -Path ('/{0}/clients?clientId={1}' -f $Realm, $clientId))
if ($clients.Count -ne 1) { throw ('client {0} 创建/更新后读取失败' -f $clientId) }
$client = $clients[0]
$clientUuid = $client.id
if ($client.publicClient -ne $false) { throw ('client {0} 必须为 confidential（publicClient=false）' -f $clientId) }
if ($client.standardFlowEnabled -ne $true) { throw ('client {0} 必须启用 standard flow' -f $clientId) }
if ($client.directAccessGrantsEnabled -ne $false) { throw ('client {0} 必须禁用 direct access grants' -f $clientId) }
Write-Host ('[configure-web] client OK uuid={0} publicClient=false directAccessGrants=false' -f $clientUuid)

# 3) Assign the audience scope plus the standard profile/email scopes as default client scopes.
$allScopes = @(Get-KcList -Config $Config -Token $token -Path ('/{0}/client-scopes' -f $Realm))
$assigned = @(Get-KcList -Config $Config -Token $token -Path ('/{0}/clients/{1}/default-client-scopes' -f $Realm, $clientUuid))
foreach ($scopeName in $requiredScopes) {
    $scope = $allScopes | Where-Object { $_.name -eq $scopeName } | Select-Object -First 1
    if ($null -eq $scope) {
        if ($scopeName -eq $Config.Keycloak.ClientScope) {
            throw ('找不到 audience client scope {0}；请先运行 Start-LocalCloud.ps1 完成 realm 初始化。' -f $scopeName)
        }
        Write-Host ('[configure-web] 警告：realm 中没有 client scope {0}，跳过' -f $scopeName)
        continue
    }
    $already = $assigned | Where-Object { $_.id -eq $scope.id } | Select-Object -First 1
    if ($null -eq $already) {
        $null = Invoke-KcAdmin -Config $Config -Token $token -Method 'PUT' -Path ('/{0}/clients/{1}/default-client-scopes/{2}' -f $Realm, $clientUuid, $scope.id)
        Write-Host ('[configure-web] 默认 scope += {0}' -f $scopeName)
    } else {
        Write-Host ('[configure-web] 默认 scope 已包含 {0}' -f $scopeName)
    }
}

# 4) Read the Keycloak-managed secret. It is written only to .local-cloud/website-server.env.
$secretRep = Invoke-KcAdmin -Config $Config -Token $token -Method 'GET' -Path ('/{0}/clients/{1}/client-secret' -f $Realm, $clientUuid)
$secret = if ($null -ne $secretRep -and $null -ne $secretRep.value) { [string]$secretRep.value } else { '' }
if ([string]::IsNullOrWhiteSpace($secret)) {
    Write-Host '[configure-web] client 尚无 secret，生成一个'
    $secretRep = Invoke-KcAdmin -Config $Config -Token $token -Method 'POST' -Path ('/{0}/clients/{1}/client-secret' -f $Realm, $clientUuid)
    $secret = if ($null -ne $secretRep -and $null -ne $secretRep.value) { [string]$secretRep.value } else { '' }
}
if ([string]::IsNullOrWhiteSpace($secret) -or $secret.Length -lt 24) {
    throw ('client {0} 的 secret 为空或过短，无法写入本地配置' -f $clientId)
}

$newLine = [Environment]::NewLine
$envLines = @(
    '# FitnessAnalyzer website BFF local configuration.',
    '# GENERATED by scripts/dev/Configure-WebClient.ps1; contains a LOCAL ONLY client secret.',
    '# This file lives in .local-cloud/ (git-ignored) and must never be copied into the website,',
    '# repository, build artifacts, logs or a public deployment.',
    ('FA_WEB_PORT=' + $WebPort),
    ('FA_WEB_BIND=127.0.0.1'),
    ('FA_WEB_OIDC_ISSUER=' + $discovery.issuer),
    ('FA_WEB_OIDC_CLIENT_ID=' + $clientId),
    ('FA_WEB_OIDC_CLIENT_SECRET=' + $secret),
    ('FA_WEB_REDIRECT_URI=' + $redirectUri),
    ('FA_WEB_POST_LOGOUT_REDIRECT_URI=' + $postLogoutRedirectUri),
    ('FA_WEB_CLOUD_API_BASE=http://127.0.0.1:8081'),
    'FA_WEB_COOKIE_SECURE=0'
)
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($envFile, (($envLines -join $newLine) + $newLine), $utf8NoBom)
Write-Host ('[configure-web] 已写入本机配置 {0}（secret 长度 {1}，仅 .local-cloud）' -f $envFile, $secret.Length)

# 5) Final summary (never print the secret).
Write-Host ''
Write-Host '=== fitnessanalyzer-web (confidential OIDC client) ==='
Write-Host ('client_id          : {0}' -f $clientId)
Write-Host ('issuer             : {0}' -f $discovery.issuer)
Write-Host ('redirect_uri       : {0}' -f $redirectUri)
Write-Host ('post_logout_uri    : {0}' -f $postLogoutRedirectUri)
Write-Host ('web_origin         : {0}' -f $webOrigin)
Write-Host ('default scopes     : {0}' -f ($requiredScopes -join ', '))
Write-Host ('secret (masked)    : ****{0}' -f $secret.Substring($secret.Length - 4))
Write-Host ('secret file        : {0} (git-ignored)' -f $envFile)
Write-Host 'desktop client     : untouched'
Write-Host ''
Write-Host 'Next: powershell -NoProfile -ExecutionPolicy Bypass -File website-server/run.ps1'
