@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

REM 版本唯一来源：自动选择 target 下最新的 FitnessAnalyzer-*.jar
set "JAR="
for /f "delims=" %%f in ('dir /b /o-d "target\FitnessAnalyzer-*.jar" 2^>nul') do if not defined JAR set "JAR=target\%%f"
set JFX_LIB=lib\javafx-sdk-21\lib

if not exist "%JAR%" (
    echo 未找到 Fat JAR: %JAR%
    echo 请先执行: mvn clean package -Pfat-jar
    pause
    exit /b 1
)

if not exist "%JFX_LIB%\javafx.controls.jar" (
    echo 未找到 JavaFX: %JFX_LIB%
    echo 请确保已解压 JavaFX SDK 到 lib\javafx-sdk-21\
    pause
    exit /b 1
)

if "%JAVA_HOME%"=="" (
    set "JAVA_EXE=java"
) else (
    set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
    if not exist "%JAVA_EXE%" (
        echo [错误] JAVA_HOME 指向的 java 不存在: %JAVA_EXE%
        echo 请将 JAVA_HOME 设置为正确的 JDK 安装目录（需包含 bin\java.exe）
        pause
        exit /b 1
    )
)

echo 正在启动 FitnessAnalyzer...
"%JAVA_EXE%" --module-path "%JFX_LIB%" ^
     --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base ^
     -Dfile.encoding=UTF-8 ^
     -jar "%JAR%"

if %ERRORLEVEL% NEQ 0 (
    echo.
    echo [启动失败] JVM 退出码: %ERRORLEVEL%
    echo - 若提示找不到 java：请安装 JDK 并设置 JAVA_HOME，或将 JDK\bin 加入 PATH
    echo - 若提示模块/类错误：请用同一 JDK 重新打包: mvn clean package -Pfat-jar
    pause
    exit /b %ERRORLEVEL%
)

endlocal
pause
