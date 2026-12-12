@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

REM 使用环境变量（如果已设置），否则使用默认值
if "%INPUT_DIR%"=="" set INPUT_DIR=target\jpackage-input
if "%APP_NAME%"=="" set APP_NAME=FitnessAnalyzer
if "%MAIN_JAR%"=="" set MAIN_JAR=FitnessAnalyzer-3.0.jar
if "%MAIN_CLASS%"=="" set MAIN_CLASS=app.MainApp
if "%DEST_DIR%"=="" set DEST_DIR=dist
if "%MODULE_PATH%"=="" set MODULE_PATH=lib\javafx-sdk-21\lib
if "%APP_VERSION%"=="" set APP_VERSION=3.0
if "%ICON_PATH%"=="" set ICON_PATH=src\resources\icons\app.png
set ICON_ARG=
if exist "%ICON_PATH%" set "ICON_ARG=--icon "%ICON_PATH%""

REM 必须设置 JAVA_HOME，jpackage 才能自动生成 runtime（含 runtime\bin\java.exe）
if "%JAVA_HOME%"=="" (
    echo 错误: 未设置 JAVA_HOME。jpackage 需要 JDK 路径才能生成运行时。
    echo 请设置 JAVA_HOME 指向 JDK 安装目录（例如 C:\Program Files\Java\jdk-22）
    exit /b 1
)
if not exist "%JAVA_HOME%\bin\java.exe" (
    echo 错误: JAVA_HOME 下未找到 bin\java.exe: %JAVA_HOME%
    exit /b 1
)
echo JAVA_HOME: %JAVA_HOME%

echo 正在使用 jpackage 构建应用程序镜像...
echo 输入目录: %INPUT_DIR%
echo 主 JAR: %MAIN_JAR%
echo 目标目录: %DEST_DIR%
echo 模块路径: %MODULE_PATH%
echo.

REM 检查 JAR 文件是否存在
if not exist "%INPUT_DIR%" mkdir "%INPUT_DIR%"
if not exist "%INPUT_DIR%\%MAIN_JAR%" if exist "target\%MAIN_JAR%" copy /y "target\%MAIN_JAR%" "%INPUT_DIR%\%MAIN_JAR%" >nul
if not exist "%INPUT_DIR%\%MAIN_JAR%" (
    echo 错误: 找不到 JAR 文件: %INPUT_DIR%\%MAIN_JAR%
    echo 请先运行: mvn package
    exit /b 1
)

jpackage ^
  --type app-image ^
  --input "%INPUT_DIR%" ^
  --name "%APP_NAME%" ^
  --main-jar "%MAIN_JAR%" ^
  --main-class "%MAIN_CLASS%" ^
  --dest "%DEST_DIR%" ^
  --module-path "%MODULE_PATH%" ^
  --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base,java.sql ^
  --java-options "-Dfile.encoding=UTF-8" ^
  --java-options "--add-modules=java.sql" ^
  --java-options "--add-opens=javafx.base/com.sun.javafx.runtime=ALL-UNNAMED" ^
  --java-options "--add-opens=javafx.controls/com.sun.javafx.scene.control=ALL-UNNAMED" ^
  --java-options "--add-opens=javafx.graphics/com.sun.javafx.application=ALL-UNNAMED" ^
  %ICON_ARG% ^
  --app-version "%APP_VERSION%" ^
  --vendor "FitnessAnalyzer Team" ^
  --copyright "Copyright (c) 2024 FitnessAnalyzer Team" ^
  --verbose

if %ERRORLEVEL% NEQ 0 (
    echo.
    echo jpackage 构建失败，错误代码: %ERRORLEVEL%
    exit /b %ERRORLEVEL%
)

REM JavaFX SDK 的本地库在 ..\bin（不是 lib 模块目录），jpackage 不会自动收进 runtime\bin。
REM 缺 prism_sw.dll / glass.dll 时，任何机器都会报 “no suitable pipeline found”，随后弹 “Failed to launch JVM”。
set "JFX_NATIVE=%MODULE_PATH%\..\bin"
if not exist "%JFX_NATIVE%\prism_sw.dll" (
    echo.
    echo 错误: 找不到 JavaFX 本地库: "%JFX_NATIVE%"
    exit /b 1
)
set "IMAGE_RUNTIME_BIN=%DEST_DIR%\%APP_NAME%\runtime\bin"
if not exist "%IMAGE_RUNTIME_BIN%" (
    echo.
    echo 错误: 应用镜像运行时目录不存在: "%IMAGE_RUNTIME_BIN%"
    exit /b 1
)
copy /y "%JFX_NATIVE%\*.dll" "%IMAGE_RUNTIME_BIN%\" >nul
if not exist "%IMAGE_RUNTIME_BIN%\prism_sw.dll" (
    echo.
    echo 错误: JavaFX 本地库复制失败: "%IMAGE_RUNTIME_BIN%"
    exit /b 1
)
echo 已复制 JavaFX 本地库到 %IMAGE_RUNTIME_BIN%

echo.
echo jpackage 构建成功完成！
endlocal

