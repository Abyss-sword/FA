param(
  [string]$PfxPath,
  [string]$PfxPassword,
  [switch]$CreateDevCert
)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
$out=Join-Path $root 'target\signed'
New-Item -ItemType Directory -Force $out | Out-Null
$cert=$null
if ($CreateDevCert) {
  $cert=New-SelfSignedCertificate -Type CodeSigningCert -Subject 'CN=FitnessAnalyzer Dev Signing' -KeyUsage DigitalSignature -CertStoreLocation 'Cert:\CurrentUser\My' -NotAfter (Get-Date).AddYears(2)
  $pwd=ConvertTo-SecureString -String 'dev-only-password' -Force -AsPlainText
  $PfxPath=Join-Path $out 'dev-signing.pfx'
  Export-PfxCertificate -Cert $cert -FilePath $PfxPath -Password $pwd | Out-Null
  $PfxPassword='dev-only-password'
}
if (-not $PfxPath -or -not (Test-Path $PfxPath)) { throw 'PfxPath required (or -CreateDevCert)' }
$secure=ConvertTo-SecureString -String $PfxPassword -Force -AsPlainText
$thumb=(Import-PfxCertificate -FilePath $PfxPath -CertStoreLocation 'Cert:\CurrentUser\My' -Password $secure).Thumbprint
$supervisor=Join-Path $root 'agent-sidecar\production\fa-pi-supervisor.exe'
$jar=Join-Path $root 'target\FitnessAnalyzer-3.0.jar'
if (Test-Path $supervisor) {
  $signed=Join-Path $out 'fa-pi-supervisor.exe'
  Copy-Item $supervisor $signed -Force
  $sig=Set-AuthenticodeSignature -FilePath $signed -Certificate (Get-Item "Cert:\CurrentUser\My\$thumb") -HashAlgorithm SHA256
  Write-Output ('EXE_SIGN=' + $sig.Status + ' ' + $sig.StatusMessage)
  $verify=Get-AuthenticodeSignature $signed
  Write-Output ('EXE_VERIFY=' + $verify.Status + ' signer=' + $verify.SignerCertificate.Subject)
} else { Write-Output 'EXE_MISSING=build-production.ps1 first' }
if (Test-Path $jar) {
  $aliasLine = & keytool '-J-Duser.language=en' '-J-Duser.country=US' -list -v -keystore $PfxPath -storepass $PfxPassword -storetype PKCS12 2>&1 | Select-String -Pattern '^Alias name:'
  if (-not $aliasLine) { throw 'Cannot determine PKCS12 alias for jarsigner' }
  $alias = ($aliasLine -replace '^Alias name:\s*','').Trim()
  $signedJar=Join-Path $out 'FitnessAnalyzer-3.0-signed.jar'
  Copy-Item $jar $signedJar -Force
  & jarsigner -keystore $PfxPath -storepass $PfxPassword -storetype PKCS12 -sigalg SHA256withRSA -digestalg SHA-256 $signedJar $alias | Select-Object -Last 5
  & jarsigner -verify $signedJar | Select-Object -Last 8
} else { Write-Output 'JAR_MISSING=build first' }
$msi=Join-Path $root 'dist\FitnessAnalyzer-3.0.msi'
if (Test-Path $msi) {
  $signedMsi=Join-Path $out 'FitnessAnalyzer-3.0-signed.msi'
  Copy-Item $msi $signedMsi -Force
  $sig=Set-AuthenticodeSignature -FilePath $signedMsi -Certificate (Get-Item "Cert:\CurrentUser\My\$thumb") -HashAlgorithm SHA256
  Write-Output ('MSI_SIGN=' + $sig.Status + ' ' + $sig.StatusMessage)
  $verify=Get-AuthenticodeSignature $signedMsi
  Write-Output ('MSI_VERIFY=' + $verify.Status + ' signer=' + $verify.SignerCertificate.Subject)
} else { Write-Output 'MSI_MISSING=build-msi.ps1 first' }
Write-Output ('SIGNED_DIR=' + $out)
