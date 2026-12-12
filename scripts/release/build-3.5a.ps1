param(
    [switch]$BuildAppImage
)
$ErrorActionPreference = "Stop"
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $repo
$out = Join-Path $repo "dist\release-3.5-a"
New-Item -ItemType Directory -Force $out | Out-Null
$jar = Join-Path $repo "target\FitnessAnalyzer-3.5.0.jar"
if (-not (Test-Path $jar)) { throw "missing artifact: $jar (run mvn clean package first)" }
Copy-Item -Force $jar $out
$source = Join-Path $out "FitnessAnalyzer-3.5.0-source.zip"
& git archive --format=zip --output $source HEAD
if ($LASTEXITCODE -ne 0) { throw "git archive failed" }
$jarHash = (Get-FileHash (Join-Path $out "FitnessAnalyzer-3.5.0.jar") -Algorithm SHA256).Hash.ToLower()
$srcHash = (Get-FileHash $source -Algorithm SHA256).Hash.ToLower()
$commit = (& git rev-parse HEAD).Trim()
$buildTime = (Get-Date).ToString("yyyy-MM-ddTHH:mm:sszzz")
$previous = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$javaLine = (& java.exe -version 2>&1 | Select-Object -First 1)
$ErrorActionPreference = $previous
$info = @(
    "product=FitnessAnalyzer",
    "version=3.5.0",
    "stage=3.5-A",
    "commit=$commit",
    "buildTime=$buildTime",
    "javaVersion=$javaLine",
    "jar=FitnessAnalyzer-3.5.0.jar",
    "jarSha256=$jarHash",
    "source=FitnessAnalyzer-3.5.0-source.zip",
    "sourceSha256=$srcHash",
    "notes=Encrypted cloud backup foundation; jar is not code-signed; requires Java 22 + JavaFX 21 when run from jar."
)
$info | Set-Content -LiteralPath (Join-Path $out "BUILD_INFO.txt") -Encoding UTF8
@(
    ($jarHash + "  FitnessAnalyzer-3.5.0.jar"),
    ($srcHash + "  FitnessAnalyzer-3.5.0-source.zip")
) | Set-Content -LiteralPath (Join-Path $out "SHA256SUMS.txt") -Encoding ASCII
if ($BuildAppImage) {
    & mvn.cmd -B -s "D:\Java\_m2settings.xml" "-DskipTests" "-Pexe" package
    if ($LASTEXITCODE -ne 0) { throw "jpackage app-image build failed" }
    $image = Join-Path $repo "dist\FitnessAnalyzer"
    if (-not (Test-Path $image)) { throw "app-image not produced: $image" }
    $zip = Join-Path $out "FitnessAnalyzer-3.5.0-portable-win-x64.zip"
    if (Test-Path $zip) { Remove-Item $zip -Force }
    Compress-Archive -Path $image -DestinationPath $zip -CompressionLevel Optimal
}
Get-ChildItem $out | Select-Object Name, Length | Format-Table -AutoSize | Out-String
