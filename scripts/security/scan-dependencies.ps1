param([string]$OutFile = '')
$ErrorActionPreference = 'Stop'
$packages = @(
  @{ name='org.openjfx:javafx-controls'; version='21.0.9' },
  @{ name='org.openjfx:javafx-fxml'; version='21.0.9' },
  @{ name='org.openjfx:javafx-graphics'; version='21.0.9' },
  @{ name='org.openjfx:javafx-web'; version='21.0.9' },
  @{ name='org.xerial:sqlite-jdbc'; version='3.51.1.0' },
  @{ name='org.junit.jupiter:junit-jupiter'; version='5.10.2' },
  @{ name='com.google.zxing:core'; version='3.5.3' }
)
$queries = @($packages | ForEach-Object { @{ package=@{ name=$_.name; ecosystem='Maven' }; version=$_.version } })
$body = @{ queries=$queries } | ConvertTo-Json -Depth 8
$response = Invoke-RestMethod -Uri 'https://api.osv.dev/v1/querybatch' -Method Post -ContentType 'application/json' -Body $body -TimeoutSec 60
$rows = @()
for ($i = 0; $i -lt $packages.Count; $i++) {
  $vulns = @($response.results[$i].vulns | Where-Object { $_ } | ForEach-Object { $_.id })
  $rows += [pscustomobject]@{ package=$packages[$i].name; version=$packages[$i].version; vulnerabilities=($vulns -join ',') }
}
$rows | Format-Table -AutoSize
if ($OutFile) { $rows | ConvertTo-Json | Set-Content -Path $OutFile -Encoding UTF8 }
$bad = $rows | Where-Object { $_.vulnerabilities -ne '' }
if ($bad) { Write-Error ('Vulnerabilities found: ' + ($bad | ConvertTo-Json)); exit 2 }
Write-Output 'OSV_SCAN_DONE_NO_KNOWN_VULNERABILITIES'
