@echo off
chcp 65001 >nul
setlocal DisableDelayedExpansion

set "BASE_DIR=%~dp0"
if "%BASE_DIR:~-1%"=="\" set "BASE_DIR=%BASE_DIR:~0,-1%"

set "JAR_PATH=%BASE_DIR%\tools\ss-save-sync.jar"
if not exist "%JAR_PATH%" set "JAR_PATH=%BASE_DIR%\ss-save-sync.jar"
if not exist "%JAR_PATH%" goto :err_no_jar

set "HELPER_PS=%BASE_DIR%\tools\launch-coop-hidden.ps1"
if not exist "%HELPER_PS%" goto :err_no_ps

set "GAME_DIR="
if exist "%BASE_DIR%\..\..\starsector-core\starfarer_obf.jar" set "GAME_DIR=%BASE_DIR%\..\.."
if not defined GAME_DIR if exist "%BASE_DIR%\starsector-core\starfarer_obf.jar" set "GAME_DIR=%BASE_DIR%"
if not defined GAME_DIR if exist "%LOCALAPPDATA%\Starsector-MP\game-dir.txt" set /p "GAME_DIR="<"%LOCALAPPDATA%\Starsector-MP\game-dir.txt"
if not defined GAME_DIR goto :err_no_game_dir

if "%GAME_DIR:~-1%"=="\" set "GAME_DIR=%GAME_DIR:~0,-1%"
for %%I in ("%GAME_DIR%") do set "GAME_DIR=%%~fI"
if "%GAME_DIR:~-1%"=="\" set "GAME_DIR=%GAME_DIR:~0,-1%"
set "JAVAW_EXE=%GAME_DIR%\jre\bin\javaw.exe"
if not exist "%JAVAW_EXE%" set "JAVAW_EXE=javaw"
set "SAVES_DIR=%GAME_DIR%\saves"
set "CFG_PATH=%BASE_DIR%\data\config\ss_mp_client.json"
set "GAME_EXE=%GAME_DIR%\starsector.exe"
if not exist "%GAME_EXE%" goto :err_no_game_exe

powershell -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "%HELPER_PS%" -Mode client -JavaW "%JAVAW_EXE%" -Jar "%JAR_PATH%" -GameExe "%GAME_EXE%" -GameDir "%GAME_DIR%" -SavesDir "%SAVES_DIR%" -Config "%CFG_PATH%"
exit /b %ERRORLEVEL%

:err_no_jar
echo [ERROR] 未找到 ss-save-sync.jar: %JAR_PATH%
pause
exit /b 1

:err_no_ps
echo [ERROR] 未找到 launch-coop-hidden.ps1: %HELPER_PS%
pause
exit /b 1

:err_no_game_dir
echo [ERROR] 未能自动定位 Starsector 游戏目录，请将本 Mod 放入 Starsector\mods\ss-mp-client 后启动。
pause
exit /b 1

:err_no_game_exe
echo [ERROR] 未找到 starsector.exe: %GAME_EXE%
pause
exit /b 1
