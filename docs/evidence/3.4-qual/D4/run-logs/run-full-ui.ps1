$ErrorActionPreference = 'Continue'
$verifier = 'D:\Programs\FitnessAnalyzer\scripts\release\verify-install-rc1.ps1'
$root = 'D:\Programs\FitnessAnalyzer'
$from = 'D:\Programs\FitnessAnalyzer\dist\release-3.4-rc1\FitnessAnalyzer-3.4.1-rc1-user.msi'
$to = 'D:\Programs\FitnessAnalyzer\dist\release-3.4-rc2\FitnessAnalyzer-3.4.2-rc2-user.msi'
$outLog = Join-Path $PSScriptRoot 'run-full-ui.stdout.log'
$errLog = Join-Path $PSScriptRoot 'run-full-ui.stderr.log'
$started = Get-Date
Set-Content -LiteralPath (Join-Path $PSScriptRoot 'run-full-ui.started.txt') -Value ($started.ToString('o')) -Encoding UTF8
$p = Start-Process -FilePath 'C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe' -ArgumentList @('-NoProfile','-ExecutionPolicy','Bypass','-File',$verifier,'-Root',$root,'-DevMsi',$from,'-Rc1Msi',$to) -RedirectStandardOutput $outLog -RedirectStandardError $errLog -NoNewWindow -Wait -PassThru
$finished = Get-Date
Set-Content -LiteralPath (Join-Path $PSScriptRoot 'run-full-ui.finished.txt') -Value (($finished.ToString('o')) + "`nexit=$($p.ExitCode)`nseconds=$([math]::Round(($finished-$started).TotalSeconds,1))") -Encoding UTF8
exit $p.ExitCode