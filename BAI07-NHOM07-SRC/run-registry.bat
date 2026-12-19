@echo off
chcp 65001 >nul
if not exist dist\BAI07-NHOM07.jar (
    call build.bat
)
java -Dfile.encoding=UTF-8 -jar dist\BAI07-NHOM07.jar --registry %*
