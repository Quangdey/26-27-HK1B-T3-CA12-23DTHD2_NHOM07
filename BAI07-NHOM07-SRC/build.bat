@echo off
chcp 65001 >nul
setlocal EnableDelayedExpansion
echo === Bien dich BT01 - Nhom 07 (Java SE 11+) ===
if not exist build\classes mkdir build\classes
if not exist dist mkdir dist

> build\sources.txt (
    for /r "src" %%f in (*.java) do (
        set "p=%%f"
        set "p=!p:\=/!"
        echo "!p!"
    )
)

javac --release 11 -encoding UTF-8 -d build\classes @build\sources.txt
if errorlevel 1 (
    echo [LOI] Bien dich that bai!
    exit /b 1
)

jar cfm dist\BAI07-NHOM07.jar manifest.mf -C build\classes .
if errorlevel 1 (
    echo [LOI] Dong goi JAR that bai!
    exit /b 1
)

echo [THANH CONG] Da tao dist\BAI07-NHOM07.jar
endlocal
