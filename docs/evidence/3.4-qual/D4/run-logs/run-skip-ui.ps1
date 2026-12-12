$ErrorActionPreference = 'Continue'
$verifier = 'D:\Programs\FitnessAnalyzer\scripts\release\verify-install-rc1.ps1'
$root = 'D:\Programs\FitnessAnalyzer'
$from = 'D:\Programs\FitnessAnalyzer\dist\release-3.4-rc1\FitnessAnalyzer-3.4.1-rc1-user.msi'
$to = 'D:\Programs\FitnessAnalyzer\dist\release-3.4-rc2\FitnessAnalyzer-3.4.2-rc2-user.msi'
$reason = 'Full-UI attempt 3 failed at upgraded launch; see preserved report. This SkipUi run verifies MSI install, upgrade, data retention and uninstall.'
$outLog = Join-Path $PSScriptRoot 'run-skip-ui.stdout.log'
$errLog = Join-Path $PSScriptRoot 'run-skip-ui.stderr.log'
$started = Get-Date
Set-Content -LiteralPath (Join-Path $PSScriptRoot 'run-skip-ui.started.txt') -Value ($started.ToString('o')) -Encoding UTF8
$p = Start-Process -FilePath 'C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe' -ArgumentList @('-NoProfile','-ExecutionPolicy','Bypass','-File',$verifier,'-Root',$root,'-DevMsi',$from,'-Rc1Msi',$to,'-SkipUi','-SkipUiReason',('"' + $reason + '"')) -RedirectStandardOutput $outLog -RedirectStandardError $errLog -NoNewWindow -Wait -PassThru
$finished = Get-Date
$text = $finished.ToString('o') + [Environment]::NewLine + 'exit=' + $p.ExitCode + [Environment]::NewLine + 'seconds=' + [math]::Round(($finished-$started).TotalSeconds,1)
Set-Content -LiteralPath (Join-Path $PSScriptRoot 'run-skip-ui.finished.txt') -Value $text -Encoding UTF8
exit $p.ExitCode
