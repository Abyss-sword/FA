# Optional local overrides for cloud-server/run.ps1 (copy to local.env.ps1; gitignored).
# These values are LOCAL DEVELOPMENT ONLY; never commit real secrets.
$env:FA_CLOUD_PORT = "8081"
$env:FA_CLOUD_DB_URL = "jdbc:postgresql://127.0.0.1:55432/fitnessanalyzer"
$env:FA_CLOUD_DB_USER = "fa"
$env:FA_CLOUD_DB_PASSWORD = "fa_dev_password"
$env:FA_OIDC_ISSUER_URI = "http://127.0.0.1:8180/realms/fitnessanalyzer"
$env:FA_OIDC_AUDIENCE = "fitnessanalyzer-cloud-api"
# Optional explicit JWKS override (defaults to <issuer>/protocol/openid-connect/certs):
# $env:FA_OIDC_JWK_SET_URI = "http://127.0.0.1:8180/realms/fitnessanalyzer/protocol/openid-connect/certs"
