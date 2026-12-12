@echo off
setlocal
cd /d "%~dp0"
where pwsh >nul 2>nul
if %ERRORLEVEL%==0 goto :pwsh
where powershell >nul 2>nul
if %ERRORLEVEL%==0 goto :ps
echo [run-probe] neither pwsh nor powershell found
exit /b 2
:pwsh
pwsh -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-probe.ps1" %*
exit /b %ERRORLEVEL%
:ps
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-probe.ps1" %*
exit /b %ERRORLEVEL%
