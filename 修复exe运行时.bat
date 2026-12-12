@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

set CFG=dist\FitnessAnalyzer\app\FitnessAnalyzer.cfg
set RUNTIME_BIN=dist\FitnessAnalyzer\runtime\bin\java.exe

echo 修复 exe 启动 JVM 失败...
echo.

if not exist "dist\FitnessAnalyzer\FitnessAnalyzer.exe" (
    echo [错误] 未找到 exe，请先运行 build-exe.bat 生成
    pause
    exit /b 1
)

REM 修复 .cfg：只保留一个 app.classpath，避免 jpackage 误加多个 JAR 导致 JVM 启动失败
if exist "%CFG%" (
    echo 正在修复配置文件: %CFG%
    (
        echo [Application]
        echo app.classpath=$APPDIR\FitnessAnalyzer-2.0.jar
        echo app.mainclass=app.MainApp
    ) > "%CFG%"
    echo 已更新 FitnessAnalyzer.cfg
) else (
    echo 未找到配置文件: %CFG%
)

REM 若 runtime 缺少 java.exe，从 JAVA_HOME 复制
if not exist "%RUNTIME_BIN%" (
    if defined JAVA_HOME (
        if exist "%JAVA_HOME%\bin\java.exe" (
            echo 正在从 JAVA_HOME 复制 java.exe 到 runtime...
            if not exist "dist\FitnessAnalyzer\runtime\bin" mkdir "dist\FitnessAnalyzer\runtime\bin"
            copy /y "%JAVA_HOME%\bin\java.exe" "%RUNTIME_BIN%" >nul
            echo 已复制 java.exe
        ) else (
            echo [警告] JAVA_HOME 下未找到 bin\java.exe，请重新运行 build-exe.bat 生成完整运行时
        )
    ) else (
        echo [警告] 未设置 JAVA_HOME，无法自动修复 runtime。请重新运行 build-exe.bat。
    )
) else (
    echo runtime\bin\java.exe 已存在
)

echo.
echo 修复完成。请再次双击运行: dist\FitnessAnalyzer\FitnessAnalyzer.exe
pause
endlocal
