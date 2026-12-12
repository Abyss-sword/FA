@echo off
setlocal EnableExtensions
cd /d "%~dp0"
title FitnessAnalyzer Launcher

REM 版本唯一来源：自动选择 target 下最新的 FitnessAnalyzer-*.jar，避免硬编码版本
set "JAR="
for /f "delims=" %%f in ('dir /b /o-d "target\FitnessAnalyzer-*.jar" 2^>nul') do if not defined JAR set "JAR=target\%%f"
set "JFX_LIB=lib\javafx-sdk-21\lib"
set "APP_CLASS=app.MainApp"
set "CONSOLE_MODE="

if /i "%~1"=="--console" set "CONSOLE_MODE=1"

echo ============================================
echo   FitnessAnalyzer Launcher
echo   Project: %CD%
echo ============================================
echo.

REM 1) JavaFX check
if not exist "%JFX_LIB%\javafx.controls.jar" (
    echo [ERROR] JavaFX not found: %JFX_LIB%
    echo         Extract JavaFX SDK to lib\javafx-sdk-21\
    echo.
    pause
    exit /b 1
)

REM 2) Build the Fat JAR when missing
if not exist "%JAR%" (
    echo [INFO] Build artifact not found: %JAR%
    where mvn >nul 2>nul
    if errorlevel 1 (
        echo [ERROR] Maven not found. Run: mvn -B -DskipTests package
        echo.
        pause
        exit /b 1
    )
    echo [INFO] Building with Maven, tests skipped...
    call mvn -B -DskipTests package
    if errorlevel 1 (
        echo.
        echo [ERROR] Build failed. See Maven output above.
        pause
        exit /b 1
    )
    if not exist "%JAR%" (
        echo [ERROR] Build finished but %JAR% is still missing.
        pause
        exit /b 1
    )
    echo [INFO] Build OK.
    echo.
)

REM 3) Locate Java
set "JAVA_CMD="
if defined FA_JAVA_HOME if exist "%FA_JAVA_HOME%\bin\javaw.exe" set "JAVA_CMD=%FA_JAVA_HOME%\bin\javaw.exe"
if not defined JAVA_CMD if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javaw.exe" set "JAVA_CMD=%JAVA_HOME%\bin\javaw.exe"
if not defined JAVA_CMD if exist "%~dp0..\jdk-22\bin\javaw.exe" set "JAVA_CMD=%~dp0..\jdk-22\bin\javaw.exe"
if not defined JAVA_CMD if exist "%~dp0..\jdk-2\bin\javaw.exe" set "JAVA_CMD=%~dp0..\jdk-2\bin\javaw.exe"
if not defined JAVA_CMD (
    where javaw.exe >nul 2>nul
    if not errorlevel 1 set "JAVA_CMD=javaw.exe"
)

if not defined JAVA_CMD (
    echo [ERROR] Java not found. Install JDK 22 and set JAVA_HOME,
    echo         or set FA_JAVA_HOME, or add JDK\bin to PATH.
    echo.
    pause
    exit /b 1
)

REM 4) JVM options
set "JVM_OPTS=-Dfile.encoding=UTF-8"

REM 4.1) Use a project-local writable temp dir for SQLite native extraction.
set "FA_TMP_DIR=%CD%\.runtime-tmp"
if not exist "%FA_TMP_DIR%" mkdir "%FA_TMP_DIR%" >nul 2>nul
set "JVM_OPTS=%JVM_OPTS% -Djava.io.tmpdir=%FA_TMP_DIR%"
set "TEMP=%FA_TMP_DIR%"
set "TMP=%FA_TMP_DIR%"
if defined FA_DATA_DIR set "JVM_OPTS=%JVM_OPTS% -Dfitnessanalyzer.dataDir=%FA_DATA_DIR%"
if defined FA_JAVA_OPTS set "JVM_OPTS=%JVM_OPTS% %FA_JAVA_OPTS%"

echo [INFO] Java: %JAVA_CMD%
echo [INFO] Starting FitnessAnalyzer...
echo.

REM 5) Launch
if defined CONSOLE_MODE (
    "%JAVA_CMD:javaw.exe=java.exe%" --module-path "%JFX_LIB%" --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base %JVM_OPTS% -cp "%JAR%" %APP_CLASS% %*
    if errorlevel 1 (
        echo.
        echo [ERROR] Application exited with an error.
        pause
        exit /b 1
    )
    exit /b 0
)

start "" "%JAVA_CMD%" --module-path "%JFX_LIB%" --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base %JVM_OPTS% -cp "%JAR%" %APP_CLASS% %*
echo [OK] Application started. Check the taskbar if no window is visible.
endlocal
exit /b 0

