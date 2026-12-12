param(
  [string]$OutDir = (Join-Path $env:APPDATA 'FitnessAnalyzer\api'),
  [string]$BindAddress = '127.0.0.1',
  [string]$HostName = 'localhost',
  [switch]$Force
)
$ErrorActionPreference = 'Stop'
if (-not $env:JAVA_HOME) { throw 'JAVA_HOME 未设置，无法找到 keytool' }
$keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
if (-not (Test-Path $keytool)) { throw "找不到 keytool: $keytool" }
New-Item -ItemType Directory -Force $OutDir | Out-Null
$keystore = Join-Path $OutDir 'api.p12'
$cert = Join-Path $OutDir 'api.cer'
$passwordFile = Join-Path $OutDir 'keystore.password.txt'
if ((Test-Path $keystore) -and -not $Force) { throw "已存在 $keystore；确认轮换请加 -Force" }
$bytes = New-Object byte[] 24
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$password = [Convert]::ToBase64String($bytes).Replace('/','_').Replace('+','-').Replace('=','')
& $keytool -genkeypair -alias api -keyalg RSA -keysize 2048 -validity 730 -dname "CN=$HostName" -storetype PKCS12 -keystore $keystore -storepass $password -keypass $password -ext "SAN=IP:$BindAddress,DNS:$HostName"
if ($LASTEXITCODE -ne 0) { throw 'keytool 生成证书失败' }
& $keytool -exportcert -alias api -keystore $keystore -storepass $password -file $cert
if ($LASTEXITCODE -ne 0) { throw 'keytool 导出证书失败' }
Set-Content -Path $passwordFile -Value $password -Encoding ASCII
Write-Output "KEYSTORE=$keystore"
Write-Output "CERTIFICATE=$cert"
Write-Output "PASSWORD_FILE=$passwordFile"
Write-Output "设置环境变量（不要把口令提交到仓库）："
Write-Output "  FA_API_KEYSTORE=$keystore"
Write-Output '  FA_API_KEYSTORE_PASSWORD=<读取 PASSWORD_FILE>'
Write-Output "  FA_API_BIND=$BindAddress   # 仅回环默认；局域网需另配 FA_API_ALLOWED_CIDRS"
Write-Output "手机信任证书：把 $cert 安装到 Android/iOS 用户证书后，再用同一 Wi-Fi 访问 https://$BindAddress:<port>"
