@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

set JAR=target\FitnessAnalyzer-3.0.jar
set JFX_LIB=lib\javafx-sdk-21\lib
set APP_NAME=FitnessAnalyzer
set DEST_DIR=dist

echo ========================================
echo   FitnessAnalyzer - 生成 EXE 安装目录
echo ========================================
echo.

if not exist "%JAR%" (
    echo [错误] 未找到 Fat JAR: %JAR%
    echo 请先执行: mvn clean package -Pfat-jar
    pause
    exit /b 1
)

if not exist "%JFX_LIB%\javafx.controls.jar" (
    echo [错误] 未找到 JavaFX: %JFX_LIB%
    echo 请确保已解压 JavaFX SDK 到 lib\javafx-sdk-21\
    pause
    exit /b 1
)

if "%JAVA_HOME%"=="" (
    echo [错误] 请设置 JAVA_HOME 环境变量指向 JDK 安装目录
    pause
    exit /b 1
)

set JPACKAGE_INPUT=target\jpackage-input
if not exist "%JPACKAGE_INPUT%" mkdir "%JPACKAGE_INPUT%"
echo 准备打包输入（仅主 JAR，避免 exe 启动 JVM 失败）...
copy /y "%JAR%" "%JPACKAGE_INPUT%\FitnessAnalyzer-3.0.jar" >nul

echo 正在使用 jpackage 生成应用目录（内含 exe）...
echo.

jpackage ^
  --type app-image ^
  --input "%JPACKAGE_INPUT%" ^
  --name "%APP_NAME%" ^
  --main-jar FitnessAnalyzer-3.0.jar ^
  --main-class app.MainApp ^
  --dest "%DEST_DIR%" ^
  --module-path "%JFX_LIB%" ^
  --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base,java.sql ^
  --java-options "-Dfile.encoding=UTF-8" ^
  --java-options "--add-opens=javafx.base/com.sun.javafx.runtime=ALL-UNNAMED" ^
  --java-options "--add-opens=javafx.controls/com.sun.javafx.scene.control=ALL-UNNAMED" ^
  --java-options "--add-opens=javafx.graphics/com.sun.javafx.application=ALL-UNNAMED" ^
  --app-version 3.0 ^
  --vendor "FitnessAnalyzer Team" ^
  --copyright "Copyright (c) 2024 FitnessAnalyzer Team"

if %ERRORLEVEL% NEQ 0 (
    echo.
    echo [失败] jpackage 返回错误: %ERRORLEVEL%
    pause
    exit /b %ERRORLEVEL%
)

REM JavaFX SDK 原生库在 ..\bin，jpackage 不会自动拷进 runtime\bin；缺了会 "Failed to launch JVM"。
set "JFX_NATIVE=%JFX_LIB%\..\bin"
if not exist "%JFX_NATIVE%\prism_sw.dll" (
    echo [错误] 找不到 JavaFX 原生库: "%JFX_NATIVE%"
    pause
    exit /b 1
)
copy /y "%JFX_NATIVE%\*.dll" "%DEST_DIR%\%APP_NAME%\runtime\bin\" >nul
if not exist "%DEST_DIR%\%APP_NAME%\runtime\bin\prism_sw.dll" (
    echo [错误] JavaFX 原生库复制失败
    pause
    exit /b 1
)
echo 已复制 JavaFX 原生库到 %DEST_DIR%\%APP_NAME%\runtime\bin

echo.
echo ========================================
echo   构建完成
echo ========================================
echo.
echo 可直接双击运行的 exe 位置：
echo   %DEST_DIR%\%APP_NAME%\%APP_NAME%.exe
echo.
echo 整个目录 "%DEST_DIR%\%APP_NAME%" 可复制到其他电脑使用（无需单独安装 Java）。
echo.
pause
endlocal
