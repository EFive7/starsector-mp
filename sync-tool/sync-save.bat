@echo off
chcp 65001 >nul
setlocal DisableDelayedExpansion
title SS-MP v0.3 共享战役存档同步工具

set "BASE_DIR=%~dp0"
if "%BASE_DIR:~-1%"=="\" set "BASE_DIR=%BASE_DIR:~0,-1%"

set "JAR_PATH=%BASE_DIR%\tools\ss-save-sync.jar"
if not exist "%JAR_PATH%" set "JAR_PATH=%BASE_DIR%\ss-save-sync.jar"
if not exist "%JAR_PATH%" goto :err_no_jar

set "GAME_DIR="
if exist "%BASE_DIR%\..\..\starsector-core\starfarer_obf.jar" set "GAME_DIR=%BASE_DIR%\..\.."
if not defined GAME_DIR if exist "%BASE_DIR%\starsector-core\starfarer_obf.jar" set "GAME_DIR=%BASE_DIR%"
if not defined GAME_DIR if exist "%LOCALAPPDATA%\Starsector-MP\game-dir.txt" set /p "GAME_DIR="<"%LOCALAPPDATA%\Starsector-MP\game-dir.txt"
if defined GAME_DIR if "%GAME_DIR:~-1%"=="\" set "GAME_DIR=%GAME_DIR:~0,-1%"

set "JAVA_EXE=java"
if defined GAME_DIR if exist "%GAME_DIR%\jre\bin\java.exe" set "JAVA_EXE=%GAME_DIR%\jre\bin\java.exe"

set "SAVES_DIR="
if exist "%BASE_DIR%\..\..\saves" set "SAVES_DIR=%BASE_DIR%\..\..\saves"
if not defined SAVES_DIR if defined GAME_DIR if exist "%GAME_DIR%\saves" set "SAVES_DIR=%GAME_DIR%\saves"

set "CFG_PATH="
if exist "%BASE_DIR%\data\config\ss_mp_client.json" set "CFG_PATH=%BASE_DIR%\data\config\ss_mp_client.json"

if not "%~1"=="" goto :run_cli

if not defined SAVES_DIR set /p "SAVES_DIR=请输入 Starsector 的 saves 文件夹完整路径: "
if not defined SAVES_DIR goto :err_no_saves
set "SAVES_DIR=%SAVES_DIR:"=%"
if "%SAVES_DIR:~-1%"=="\" set "SAVES_DIR=%SAVES_DIR:~0,-1%"

echo ============================================================================
echo   SS-MP v0.3 共享战役存档同步工具
echo   Saves 目录: %SAVES_DIR%
if defined CFG_PATH echo   配置文件:   %CFG_PATH%
echo ============================================================================
echo   [1] 拉取服务端共享战役存档（写入 save_ssmp_coop，不动本地原档）
echo   [2] 强制重新拉取完整共享存档（--force）
echo   [3] 查询服务端当前共享存档信息
echo   [0] 退出
echo ============================================================================
set "CHOICE="
set /p "CHOICE=请选择操作 [1/2/3/0]: "
if defined CHOICE set "CHOICE=%CHOICE:"=%"

if "%CHOICE%"=="1" goto :do_download
if "%CHOICE%"=="2" goto :do_download_force
if "%CHOICE%"=="3" goto :do_info
exit /b 0

:run_cli
"%JAVA_EXE%" -cp "%JAR_PATH%" ssmp.sync.SaveSyncCli %*
exit /b %ERRORLEVEL%

:do_download
if defined CFG_PATH (
    "%JAVA_EXE%" -cp "%JAR_PATH%" ssmp.sync.SaveSyncCli download --saves-dir "%SAVES_DIR%" --config "%CFG_PATH%"
) else (
    "%JAVA_EXE%" -cp "%JAR_PATH%" ssmp.sync.SaveSyncCli download --saves-dir "%SAVES_DIR%"
)
set "SYNC_EXIT=%ERRORLEVEL%"
pause
exit /b %SYNC_EXIT%

:do_download_force
if defined CFG_PATH (
    "%JAVA_EXE%" -cp "%JAR_PATH%" ssmp.sync.SaveSyncCli download --force --saves-dir "%SAVES_DIR%" --config "%CFG_PATH%"
) else (
    "%JAVA_EXE%" -cp "%JAR_PATH%" ssmp.sync.SaveSyncCli download --force --saves-dir "%SAVES_DIR%"
)
set "SYNC_EXIT=%ERRORLEVEL%"
pause
exit /b %SYNC_EXIT%

:do_info
if defined CFG_PATH (
    "%JAVA_EXE%" -cp "%JAR_PATH%" ssmp.sync.SaveSyncCli info --config "%CFG_PATH%"
) else (
    "%JAVA_EXE%" -cp "%JAR_PATH%" ssmp.sync.SaveSyncCli info
)
set "SYNC_EXIT=%ERRORLEVEL%"
pause
exit /b %SYNC_EXIT%

:err_no_jar
echo [ERROR] 未找到 ss-save-sync.jar: %JAR_PATH%
pause
exit /b 1

:err_no_saves
echo [ERROR] 未提供 saves 文件夹路径。
pause
exit /b 1
