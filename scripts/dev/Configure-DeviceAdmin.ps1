#requires -Version 5.1
<#
.SYNOPSIS
  Idempotently provisions the Keycloak confidential service-account client used by
  cloud-server to terminate real device sessions when a device is revoked.

.DESCRIPTION
  LOCAL DEVELOPMENT ONLY. The script talks to the self-hosted Keycloak instance
  (.local-cloud) and never deploys anything publicly.

  It ensures that:
    * realm 'fitnessanalyzer' exists;
    * confidential client 'fitnessanalyzer-device-admin' exists with service accounts
      enabled and standard/direct grants disabled;
    * the service account holds realm-management roles manage-users, view-users and
      query-users (enough to DELETE /users/{sub}/sessions/{sid});
    * the client secret is reported so cloud-server can be started with
      FA_DEVICE_ADMIN_CLIENT_SECRET.

  Re-running is safe: it does not rotate the secret unless -RotateSecret is passed,
  and role mappings are only added when missing.

.PARAMETER EnvFile
  Optional path to write the FA_DEVICE_ADMIN_* variables to. A '.ps1' extension writes
  a PowerShell file that cloud-server/run.ps1 can dot-source (local.env.ps1); other
  extensions write KEY=VALUE lines.

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Configure-DeviceAdmin.ps1

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Configure-DeviceAdmin.ps1 `
      -EnvFile cloud-server/local.env.ps1 -RotateSecret
#>
[CmdletBinding()]
param(
    [string]$KeycloakBaseUrl = "http://127.0.0.1:8180",
    [string]$Realm = "fitnessanalyzer",
    [string]$ClientId = "fitnessanalyzer-device-admin",
    [string]$AdminUsername = "admin",
    [string]$AdminPassword = "adm_local_2026",
    [string]$ClientSecret = "",
    [switch]$RotateSecret,
    [string]$EnvFile = ""
)

$ErrorActionPreference = "Stop"
$script:Token = $null
$KeycloakBaseUrl = $KeycloakBaseUrl.TrimEnd("/")

function New-RandomSecret {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return [Convert]::ToBase64String($bytes).Replace("+", "-").Replace("/", "_").TrimEnd("=")
}

function Get-AdminToken {
    $body = @{
        grant_type = "password"
        client_id  = "admin-cli"
        username   = $AdminUsername
        password   = $AdminPassword
    }
    $response = Invoke-RestMethod -Method Post `
        -Uri "$KeycloakBaseUrl/realms/master/protocol/openid-connect/token" `
        -ContentType "application/x-www-form-urlencoded" -Body $body
    if (-not $response.access_token) { throw "Keycloak admin token endpoint returned no access_token" }
    return $response.access_token
}

function Get-ServiceAccountToken {
    $body = @{
        grant_type    = "client_credentials"
        client_id     = $ClientId
        client_secret = $script:ActualSecret
    }
    $response = Invoke-RestMethod -Method Post `
        -Uri "$KeycloakBaseUrl/realms/$Realm/protocol/openid-connect/token" `
        -ContentType "application/x-www-form-urlencoded" -Body $body
    if (-not $response.access_token) { throw "Service-account token endpoint returned no access_token" }
    return $response.access_token
}

function Invoke-Kc {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Path,
        $Body = $null
    )
    if (-not $script:Token) { $script:Token = Get-AdminToken }
    $headers = @{ Authorization = "Bearer $($script:Token)"; Accept = "application/json" }
    $params = @{
        Method      = $Method
        Uri         = "$KeycloakBaseUrl$Path"
        Headers     = $headers
        ErrorAction = "Stop"
    }
    if ($null -ne $Body) {
        $params["ContentType"] = "application/json"
        $params["Body"] = ($Body | ConvertTo-Json -Depth 10 -Compress)
    }
    try {
        $result = Invoke-RestMethod @params
        # PowerShell 5.1 keeps a JSON array as one pipeline object when returned from a
        # function; enumerate explicitly so callers can use @(...) and Where-Object.
        if ($result -is [System.Array]) {
            return $result | ForEach-Object { $_ }
        }
        return $result
    } catch {
        $status = "unknown"
        if ($_.Exception.Response -and $_.Exception.Response.StatusCode) {
            $status = [int]$_.Exception.Response.StatusCode
        }
        $detail = ""
        try {
            $reader = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream())
            $detail = $reader.ReadToEnd()
            $reader.Dispose()
        } catch { }
        throw "Keycloak admin $Method $Path failed (HTTP $status): $detail"
    }
}

Write-Host "Configuring Keycloak device-admin client on $KeycloakBaseUrl (realm=$Realm, client=$ClientId)"
$script:Token = Get-AdminToken

$realmInfo = Invoke-Kc -Method Get -Path "/admin/realms/$Realm"
if (-not $realmInfo -or -not $realmInfo.realm) { throw "Realm '$Realm' not found on $KeycloakBaseUrl" }

$clients = @(Invoke-Kc -Method Get -Path "/admin/realms/$Realm/clients?clientId=$([uri]::EscapeDataString($ClientId))")
$client = $clients | Where-Object { $_.clientId -eq $ClientId } | Select-Object -First 1
$created = $false

if ($null -eq $client) {
    if ([string]::IsNullOrWhiteSpace($ClientSecret)) { $ClientSecret = New-RandomSecret }
    $representation = @{
        clientId                    = $ClientId
        name                        = "FitnessAnalyzer Device Session Admin"
        description                 = "Local dev service account: terminates revoked device IdP sessions"
        enabled                     = $true
        protocol                    = "openid-connect"
        publicClient                = $false
        serviceAccountsEnabled      = $true
        standardFlowEnabled         = $false
        implicitFlowEnabled         = $false
        directAccessGrantsEnabled   = $false
        clientAuthenticatorType     = "client-secret"
        secret                      = $ClientSecret
        attributes                  = @{ "access.token.lifespan" = "300" }
    }
    Invoke-Kc -Method Post -Path "/admin/realms/$Realm/clients" -Body $representation | Out-Null
    $created = $true
    $clients = @(Invoke-Kc -Method Get -Path "/admin/realms/$Realm/clients?clientId=$([uri]::EscapeDataString($ClientId))")
    $client = $clients | Where-Object { $_.clientId -eq $ClientId } | Select-Object -First 1
    if ($null -eq $client) { throw "Client '$ClientId' was created but cannot be read back" }
} else {
    $needsUpdate = $false
    if ($client.publicClient -ne $false) { $needsUpdate = $true }
    if ($client.serviceAccountsEnabled -ne $true) { $needsUpdate = $true }
    if ($client.standardFlowEnabled -ne $false) { $needsUpdate = $true }
    if ($client.implicitFlowEnabled -ne $false) { $needsUpdate = $true }
    if ($client.directAccessGrantsEnabled -ne $false) { $needsUpdate = $true }
    if ($needsUpdate) {
        $client.publicClient = $false
        $client.serviceAccountsEnabled = $true
        $client.standardFlowEnabled = $false
        $client.implicitFlowEnabled = $false
        $client.directAccessGrantsEnabled = $false
        if ($client.PSObject.Properties.Name -notcontains "clientAuthenticatorType") {
            $client | Add-Member -NotePropertyName clientAuthenticatorType -NotePropertyValue "client-secret"
        } else {
            $client.clientAuthenticatorType = "client-secret"
        }
        Invoke-Kc -Method Put -Path "/admin/realms/$Realm/clients/$($client.id)" -Body $client | Out-Null
    }
}

$clientUuid = $client.id
if (-not $clientUuid) { throw "Client '$ClientId' has no id" }

if ($created -and -not [string]::IsNullOrWhiteSpace($ClientSecret)) {
    $script:ActualSecret = $ClientSecret
} else {
    $credential = $null
    try { $credential = Invoke-Kc -Method Get -Path "/admin/realms/$Realm/clients/$clientUuid/client-secret" } catch { }
    if ($null -eq $credential -or [string]::IsNullOrWhiteSpace($credential.value)) {
        $credential = Invoke-Kc -Method Post -Path "/admin/realms/$Realm/clients/$clientUuid/client-secret" -Body @{ type = "secret" }
    }
    $script:ActualSecret = $credential.value
    if ($RotateSecret) {
        $credential = Invoke-Kc -Method Post -Path "/admin/realms/$Realm/clients/$clientUuid/client-secret" -Body @{ type = "secret" }
        $script:ActualSecret = $credential.value
    }
}
if ([string]::IsNullOrWhiteSpace($script:ActualSecret)) { throw "Unable to obtain the client secret for '$ClientId'" }

# Keycloak 26.8.2+ enforces an audience check on the Admin REST API: a token
# must carry the built-in 'kc-admin-api' client scope (added as a default scope).
$clientScopes = @(Invoke-Kc -Method Get -Path "/admin/realms/$Realm/client-scopes")
$adminApiScope = $clientScopes | Where-Object { $_.name -eq "kc-admin-api" } | Select-Object -First 1
if ($null -eq $adminApiScope) {
    throw "Built-in client scope 'kc-admin-api' not found in realm '$Realm' (Keycloak 26.8.2+ is required)"
}
$clientRepresentation = Invoke-Kc -Method Get -Path "/admin/realms/$Realm/clients/$clientUuid"
if (-not ($clientRepresentation.defaultClientScopes | Where-Object { $_ -eq "kc-admin-api" })) {
    Invoke-Kc -Method Put -Path "/admin/realms/$Realm/clients/$clientUuid/default-client-scopes/$($adminApiScope.id)" | Out-Null
    Write-Host "Added kc-admin-api default client scope to '$ClientId'"
}

$serviceAccount = $null
for ($attempt = 0; $attempt -lt 5 -and $null -eq $serviceAccount; $attempt++) {
    try { $serviceAccount = Invoke-Kc -Method Get -Path "/admin/realms/$Realm/clients/$clientUuid/service-account-user" } catch { Start-Sleep -Milliseconds 400 }
}
if ($null -eq $serviceAccount) { throw "Service account user missing for '$ClientId' (is serviceAccountsEnabled=true?)" }

$realmManagement = @(Invoke-Kc -Method Get -Path "/admin/realms/$Realm/clients?clientId=realm-management") |
    Where-Object { $_.clientId -eq "realm-management" } | Select-Object -First 1
if ($null -eq $realmManagement) { throw "realm-management client not found in realm '$Realm'" }

$wantedNames = @("manage-users", "view-users", "query-users")
$allRoles = @(Invoke-Kc -Method Get -Path "/admin/realms/$Realm/clients/$($realmManagement.id)/roles")
$current = @(Invoke-Kc -Method Get -Path "/admin/realms/$Realm/users/$($serviceAccount.id)/role-mappings/clients/$($realmManagement.id)")
$roleJson = {
    param($roles)
    return "[" + (($roles | ForEach-Object { '{"id":"' + $_.id + '","name":"' + $_.name + '"}' }) -join ",") + "]"
}
$mappingUri = "$KeycloakBaseUrl/admin/realms/$Realm/users/$($serviceAccount.id)/role-mappings/clients/$($realmManagement.id)"
$roleHeaders = @{ Authorization = "Bearer $($script:Token)"; Accept = "application/json" }
$missing = @()
foreach ($name in $wantedNames) {
    if (-not ($current | Where-Object { $_.name -eq $name })) {
        $role = $allRoles | Where-Object { $_.name -eq $name } | Select-Object -First 1
        if ($null -eq $role) { throw "realm-management role '$name' not found" }
        $missing += $role
    }
}
if ($missing.Count -gt 0) {
    Invoke-RestMethod -Method Post -Uri $mappingUri -Headers $roleHeaders `
        -ContentType "application/json" -Body (& $roleJson $missing) | Out-Null
}
# Least privilege: this dedicated client should only hold the roles it needs. Remove
# any accidental/composite extras so a re-run converges to exactly the wanted set.
$extra = @($current | Where-Object { $wantedNames -notcontains $_.name })
if ($extra.Count -gt 0) {
    try {
        Invoke-RestMethod -Method Delete -Uri $mappingUri -Headers $roleHeaders `
            -ContentType "application/json" -Body (& $roleJson $extra) | Out-Null
        Write-Host "Removed unexpected realm-management roles: $($extra.name -join ',')"
    } catch {
        Write-Warning "Could not remove extra realm-management roles (composite parents may keep them): $($_.Exception.Message)"
    }
}

# Prove the service account can actually read users (prerequisite for session logout).
$serviceToken = Get-ServiceAccountToken
$probeHeaders = @{ Authorization = "Bearer $serviceToken"; Accept = "application/json" }
$probe = Invoke-RestMethod -Method Get -Uri "$KeycloakBaseUrl/admin/realms/$Realm/users?max=1" -Headers $probeHeaders

Write-Host ""
Write-Host "Device-admin client is ready (id=$clientUuid, created=$created, roles=$($wantedNames -join ','))"
Write-Host "Route cloud-server revocation through this client with:"
Write-Host "  `$env:FA_DEVICE_ADMIN_BASE_URL = '$KeycloakBaseUrl'"
Write-Host "  `$env:FA_DEVICE_ADMIN_REALM = '$Realm'"
Write-Host "  `$env:FA_DEVICE_ADMIN_CLIENT_ID = '$ClientId'"
Write-Host "  `$env:FA_DEVICE_ADMIN_CLIENT_SECRET = '$($script:ActualSecret)'"

if (-not [string]::IsNullOrWhiteSpace($EnvFile)) {
    $resolved = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($EnvFile)
    $parent = Split-Path -Parent $resolved
    if ($parent -and -not (Test-Path -LiteralPath $parent)) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
    if ([System.IO.Path]::GetExtension($resolved) -ieq ".ps1") {
        $lines = @(
            "# Generated by scripts/dev/Configure-DeviceAdmin.ps1 - LOCAL DEVELOPMENT ONLY.",
            "`$env:FA_DEVICE_ADMIN_BASE_URL = '$KeycloakBaseUrl'",
            "`$env:FA_DEVICE_ADMIN_REALM = '$Realm'",
            "`$env:FA_DEVICE_ADMIN_CLIENT_ID = '$ClientId'",
            "`$env:FA_DEVICE_ADMIN_CLIENT_SECRET = '$($script:ActualSecret)'"
        )
    } else {
        $lines = @(
            "FA_DEVICE_ADMIN_BASE_URL=$KeycloakBaseUrl",
            "FA_DEVICE_ADMIN_REALM=$Realm",
            "FA_DEVICE_ADMIN_CLIENT_ID=$ClientId",
            "FA_DEVICE_ADMIN_CLIENT_SECRET=$($script:ActualSecret)"
        )
    }
    Set-Content -LiteralPath $resolved -Value $lines -Encoding ASCII
    Write-Host "Wrote configuration to $resolved"
}