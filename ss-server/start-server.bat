@echo off
chcp 65001 >nul
setlocal DisableDelayedExpansion
title Starsector Authoritative Server (ss-server)

set "SRV_DIR=%~dp0"
if "%SRV_DIR:~-1%"=="\" set "SRV_DIR=%SRV_DIR:~0,-1%"

if not "%~1"=="" set "STARSECTOR_DIR=%~1"
if not defined STARSECTOR_DIR if exist "%SRV_DIR%\starsector-core\starfarer_obf.jar" set "STARSECTOR_DIR=%SRV_DIR%"
if not defined STARSECTOR_DIR if exist "%SRV_DIR%\..\starsector-core\starfarer_obf.jar" set "STARSECTOR_DIR=%SRV_DIR%\.."
if not defined STARSECTOR_DIR if exist "%LOCALAPPDATA%\Starsector-MP\game-dir.txt" set /p "STARSECTOR_DIR="<"%LOCALAPPDATA%\Starsector-MP\game-dir.txt"
if not defined STARSECTOR_DIR goto :err_usage

set "STARSECTOR_DIR=%STARSECTOR_DIR:"=%"
if "%STARSECTOR_DIR:~-1%"=="\" set "STARSECTOR_DIR=%STARSECTOR_DIR:~0,-1%"

set "JAVA_EXE=%STARSECTOR_DIR%\jre\bin\java.exe"
set "CORE_DIR=%STARSECTOR_DIR%\starsector-core"

if not exist "%JAVA_EXE%" goto :err_no_java
if not exist "%CORE_DIR%\starfarer_obf.jar" goto :err_no_core

set "DATA_DIR=%SRV_DIR%"
powershell -NoProfile -Command "$g=[IO.Path]::GetFullPath($env:STARSECTOR_DIR).TrimEnd([char]92); $s=[IO.Path]::GetFullPath($env:SRV_DIR); if ($s.Equals($g,[StringComparison]::OrdinalIgnoreCase) -or $s.StartsWith($g+[char]92,[StringComparison]::OrdinalIgnoreCase)) {exit 2} else {exit 0}"
if errorlevel 3 exit /b 1
if errorlevel 2 set "DATA_DIR=%LOCALAPPDATA%\Starsector-MP\server"
if not errorlevel 2 if errorlevel 1 exit /b 1
if not exist "%DATA_DIR%\logs" mkdir "%DATA_DIR%\logs"
if not exist "%DATA_DIR%\mods" mkdir "%DATA_DIR%\mods"
if not exist "%DATA_DIR%\saves" mkdir "%DATA_DIR%\saves"
if not exist "%DATA_DIR%\screenshots" mkdir "%DATA_DIR%\screenshots"

set "CP=%SRV_DIR%\ss-server.jar;%SRV_DIR%\lwjgl-headless.jar;%CORE_DIR%\janino.jar;%CORE_DIR%\commons-compiler.jar;%CORE_DIR%\commons-compiler-jdk.jar;%CORE_DIR%\starfarer.api.jar;%CORE_DIR%\starfarer_obf.jar;%CORE_DIR%\jogg-0.0.7.jar;%CORE_DIR%\jorbis-0.0.15.jar;%CORE_DIR%\json.jar;%CORE_DIR%\jinput.jar;%CORE_DIR%\log4j-1.2.9.jar;%CORE_DIR%\lwjgl_util.jar;%CORE_DIR%\fs.sound_obf.jar;%CORE_DIR%\fs.common_obf.jar;%CORE_DIR%\xstream-1.4.10.jar;%CORE_DIR%\txw2-3.0.2.jar;%CORE_DIR%\jaxb-api-2.4.0-b180830.0359.jar;%CORE_DIR%\webp-imageio-0.1.6.jar"

set "WORK_CORE=%DATA_DIR%\runtime\starsector-core"
powershell -NoProfile -ExecutionPolicy Bypass -File "%SRV_DIR%\prepare-core.ps1" -GameDir "%STARSECTOR_DIR%" -WorkingCore "%WORK_CORE%"
if errorlevel 1 exit /b 1
pushd "%WORK_CORE%"
if errorlevel 1 exit /b 1
"%JAVA_EXE%" ^
  -noverify ^
  -XX:+UnlockDiagnosticVMOptions ^
  -XX:-BytecodeVerificationLocal ^
  -XX:-BytecodeVerificationRemote ^
  -Xmx2048m -Xms512m ^
  -Djava.library.path=native\windows ^
  -Djava.util.Arrays.useLegacyMergeSort=true ^
  --enable-preview ^
  --add-opens=java.base/sun.nio.ch=ALL-UNNAMED ^
  --add-opens=java.base/java.nio=ALL-UNNAMED ^
  --add-opens=java.base/java.util=ALL-UNNAMED ^
  --add-opens=java.base/java.util.concurrent=ALL-UNNAMED ^
  --add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED ^
  --add-opens=java.base/jdk.internal.ref=ALL-UNNAMED ^
  --add-opens=java.base/java.lang.reflect=ALL-UNNAMED ^
  --add-opens=java.base/java.lang.ref=ALL-UNNAMED ^
  --add-opens=java.base/java.text=ALL-UNNAMED ^
  --add-opens=java.desktop/java.awt.font=ALL-UNNAMED ^
  --add-opens=java.desktop/java.awt=ALL-UNNAMED ^
  --add-exports=java.base/jdk.internal.ref=ALL-UNNAMED ^
  --add-exports=java.base/jdk.internal.misc=ALL-UNNAMED ^
  --add-exports=java.base/sun.nio.ch=ALL-UNNAMED ^
  -Dss.server.config="%SRV_DIR%\server.properties" ^
  -Dcom.fs.starfarer.settings.paths.logs="%DATA_DIR%\logs" ^
  -Dcom.fs.starfarer.settings.paths.saves="%DATA_DIR%\saves" ^
  -Dcom.fs.starfarer.settings.paths.screenshots="%DATA_DIR%\screenshots" ^
  -Dcom.fs.starfarer.settings.paths.mods="%DATA_DIR%\mods" ^
  -cp "%CP%" ^
  ssmp.server.SsServerMain
set "SERVER_EXIT=%ERRORLEVEL%"
popd

echo.
echo [ss-server] Process exited with code %SERVER_EXIT%.
pause
exit /b %SERVER_EXIT%

:err_usage
echo Usage: start-server.bat "path to Starsector"
pause
exit /b 1

:err_no_java
echo [ERROR] Java not found at: %JAVA_EXE%
pause
exit /b 1

:err_no_core
echo [ERROR] Starsector core jars not found at: %CORE_DIR%
pause
exit /b 1
