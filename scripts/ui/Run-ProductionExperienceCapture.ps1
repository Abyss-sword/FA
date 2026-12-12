param([string]$Scale='100%',[string]$Out='docs/evidence/3.4-d/native-100')
$ErrorActionPreference='Stop'
# JavaFX glass.win.uiScale expects a number (1.25), not a percentage string.
if ($Scale.Trim().EndsWith('%')) {
    $scaleValue = ([double]$Scale.Trim().TrimEnd('%') / 100.0).ToString([Globalization.CultureInfo]::InvariantCulture)
} else {
    $scaleValue = $Scale
}
if ($scaleValue -notmatch '^[0-9]+([.][0-9]+)?$') { throw ('Invalid -Scale: ' + $Scale) }
$repo=Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $repo
$jdk='D:\Java\jdk-22'
$modules=Join-Path $repo 'lib/javafx-sdk-21/lib'
$sqlite=(Get-ChildItem lib -Filter 'sqlite-jdbc-*.jar' | Select-Object -First 1).FullName
$classes=Join-Path $repo 'target/native-experience-capture'
New-Item -ItemType Directory -Force $classes | Out-Null
& "$jdk/bin/javac.exe" -encoding UTF-8 --module-path $modules --add-modules javafx.controls,javafx.swing -cp "target/classes;$sqlite" -d $classes scripts/ui/ProductionExperienceCapture.java
if($LASTEXITCODE -ne 0){throw 'Capture compilation failed'}
& "$jdk/bin/java.exe" --module-path $modules --add-modules javafx.controls,javafx.swing,javafx.web "-Dfile.encoding=UTF-8" "-Dglass.win.uiScale=$scaleValue" "-Dglass.win.forceIntegerRenderScale=false" "-Dprism.order=sw" -cp "$classes;target/classes;$sqlite" ProductionExperienceCapture $Out
if($LASTEXITCODE -ne 0){throw 'Native capture failed'}
