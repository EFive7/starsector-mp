@echo off
chcp 65001 >nul
setlocal DisableDelayedExpansion
title SS-MP One-Click Test Launcher (Server + P1 + P2)

set "ROOT_DIR=%~dp0"
if "%ROOT_DIR:~-1%"=="\" set "ROOT_DIR=%ROOT_DIR:~0,-1%"
for %%I in ("%ROOT_DIR%") do set "ROOT_DIR=%%~fI"

set "STARSECTOR_DIR="
set "V03_SAVE="
set "DEFAULT_V03_SAVE=save_v03_10ships"
set "FORCE_3V3="
set "SHOW_SELECT="
set "PREP_ONLY="

:parse_args
if "%~1"=="" goto :args_done
if /i "%~1"=="--prep-only" goto :arg_prep
if /i "%~1"=="--v03" goto :arg_v03
if /i "%~1"=="--3v3" goto :arg_3v3
if /i "%~1"=="--select" goto :arg_select
if not defined STARSECTOR_DIR set "STARSECTOR_DIR=%~1"
shift
goto :parse_args

:arg_prep
set "PREP_ONLY=1"
shift
goto :parse_args

:arg_v03
if "%~2"=="" goto :err_usage
set "V03_SAVE=%~2"
shift
shift
goto :parse_args

:arg_3v3
set "FORCE_3V3=1"
set "V03_SAVE="
shift
goto :parse_args

:arg_select
set "SHOW_SELECT=1"
shift
goto :parse_args

:args_done
if not defined STARSECTOR_DIR if exist "%LOCALAPPDATA%\Starsector-MP\game-dir.txt" set /p "STARSECTOR_DIR="<"%LOCALAPPDATA%\Starsector-MP\game-dir.txt"
if not defined STARSECTOR_DIR goto :auto_detect_dir
set "STARSECTOR_DIR=%STARSECTOR_DIR:"=%"
if "%STARSECTOR_DIR:~-1%"=="\" set "STARSECTOR_DIR=%STARSECTOR_DIR:~0,-1%"
if exist "%STARSECTOR_DIR%\starsector-core\starfarer_obf.jar" goto :dir_ready
set "STARSECTOR_DIR="

:auto_detect_dir
if exist "%ROOT_DIR%\..\Starsector\starsector-core\starfarer_obf.jar" for %%I in ("%ROOT_DIR%\..\Starsector") do set "STARSECTOR_DIR=%%~fI"
if not defined STARSECTOR_DIR if exist "%ROOT_DIR%\Starsector\starsector-core\starfarer_obf.jar" for %%I in ("%ROOT_DIR%\Starsector") do set "STARSECTOR_DIR=%%~fI"
if not defined STARSECTOR_DIR goto :err_usage
set "STARSECTOR_DIR=%STARSECTOR_DIR:"=%"
if "%STARSECTOR_DIR:~-1%"=="\" set "STARSECTOR_DIR=%STARSECTOR_DIR:~0,-1%"
if not exist "%STARSECTOR_DIR%\starsector-core\starfarer_obf.jar" goto :err_usage

:dir_ready

set "JAVA_EXE=%STARSECTOR_DIR%\jre\bin\java.exe"
set "JAVAW_EXE=%STARSECTOR_DIR%\jre\bin\javaw.exe"
set "CORE_DIR=%STARSECTOR_DIR%\starsector-core"
set "DIST_SRV=%ROOT_DIR%\dist\ss-server"
set "DIST_CLI=%ROOT_DIR%\dist\ss-mp-client"
set "RUN_DIR=%ROOT_DIR%\runtime"

if not exist "%JAVA_EXE%" goto :err_no_java
if not exist "%DIST_SRV%\ss-server.jar" goto :err_no_srv
if not exist "%DIST_CLI%\jars\ss-mp-client.jar" goto :err_no_cli

if not exist "%RUN_DIR%" mkdir "%RUN_DIR%"

if defined FORCE_3V3 (
    set "V03_SAVE="
    goto :skip_save_menu
)
if defined V03_SAVE goto :skip_save_menu
if defined SHOW_SELECT goto :open_save_menu

call :has_valid_save "%RUN_DIR%\server\saves\%DEFAULT_V03_SAVE%"
if not errorlevel 1 set "V03_SAVE=%DEFAULT_V03_SAVE%"
if defined V03_SAVE goto :default_save_found
call :has_valid_save "%STARSECTOR_DIR%\saves\%DEFAULT_V03_SAVE%"
if not errorlevel 1 set "V03_SAVE=%DEFAULT_V03_SAVE%"
if defined V03_SAVE goto :default_save_found
call :has_valid_save "%RUN_DIR%\client-p1\saves\%DEFAULT_V03_SAVE%"
if not errorlevel 1 set "V03_SAVE=%DEFAULT_V03_SAVE%"
if defined V03_SAVE goto :default_save_found

if defined PREP_ONLY goto :skip_save_menu
goto :open_save_menu

:default_save_found
echo [INFO] Default test save selected: %V03_SAVE% ^(use --select to switch, --3v3 for skirmish^)
goto :skip_save_menu

:open_save_menu
set "SSMP_SEL_OUT=%RUN_DIR%\.selected_v03.tmp"
set "SSMP_RUN_DIR=%RUN_DIR%"
set "SSMP_GAME_DIR=%STARSECTOR_DIR%"
set "SSMP_DEFAULT_SAVE=%DEFAULT_V03_SAVE%"
if exist "%RUN_DIR%\.selected_v03.tmp" del /q "%RUN_DIR%\.selected_v03.tmp"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$seen=[System.Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase); $list=@(); $roots=@(@{p=(Join-Path $env:SSMP_RUN_DIR 'server\saves');tag='server'},@{p=(Join-Path $env:SSMP_GAME_DIR 'saves');tag='游戏目录'},@{p=(Join-Path $env:SSMP_RUN_DIR 'client-p1\saves');tag='client-p1'}); foreach($r in $roots){ if(Test-Path -LiteralPath $r.p){ foreach($d in Get-ChildItem -LiteralPath $r.p -Directory){ $n=$d.Name; if($n -eq 'save_ssmp_coop' -or $n.EndsWith('.tmp') -or $n.EndsWith('.bak') -or $n -eq 'common'){ continue }; $desc=Join-Path $d.FullName 'descriptor.xml'; $c1=Join-Path $d.FullName 'campaign.xml'; $c2=Join-Path $d.FullName 'campaign.xml.gz'; if((Test-Path -LiteralPath $desc) -and ((Test-Path -LiteralPath $c1) -or (Test-Path -LiteralPath $c2))){ if($seen.Add($n)){ $ts=if(Test-Path -LiteralPath $c1){(Get-Item -LiteralPath $c1).LastWriteTime}else{(Get-Item -LiteralPath $c2).LastWriteTime}; $list += [pscustomobject]@{Name=$n;Tag=$r.tag;Time=$ts} } } } } }; $list=$list | Sort-Object @{Expression={$_.Name -ieq $env:SSMP_DEFAULT_SAVE}; Descending=$true}, @{Expression={$_.Time}; Descending=$true}; $chosen=''; if($list.Count -gt 0){ Write-Host ''; Write-Host '=== 检测到可用 v0.3 战役存档 ===' -ForegroundColor Cyan; for($i=0;$i -lt $list.Count;$i++){ $mark=if($list[$i].Name -ieq $env:SSMP_DEFAULT_SAVE){' [默认测试档]'}else{''}; Write-Host ('  [{0}] {1}{2} ({3}, {4})' -f ($i+1), $list[$i].Name, $mark, $list[$i].Tag, $list[$i].Time.ToString('yyyy-MM-dd HH:mm')) }; Write-Host '  [0] 纯 3v3 遭遇战测试（跳过战役存档）'; while($true){ $raw=(Read-Host '请选择联机模式 [直接回车默认 1]').Trim(); if([string]::IsNullOrEmpty($raw)){ $chosen=$list[0].Name; break }; if($raw -eq '0'){ $chosen=''; break }; $idx=0; if([int]::TryParse($raw,[ref]$idx) -and $idx -ge 1 -and $idx -le $list.Count){ $chosen=$list[$idx-1].Name; break }; Write-Host '输入无效，请重新输入序号。' -ForegroundColor Yellow } } else { Write-Host '[INFO] 未检测到战役存档，将直接启动纯 3v3 遭遇战测试模式。' -ForegroundColor Yellow }; [IO.File]::WriteAllText($env:SSMP_SEL_OUT, $chosen, [Text.UTF8Encoding]::new($false))"
if errorlevel 1 exit /b 1
set "V03_SAVE="
if exist "%RUN_DIR%\.selected_v03.tmp" set /p "V03_SAVE="<"%RUN_DIR%\.selected_v03.tmp"
if exist "%RUN_DIR%\.selected_v03.tmp" del /q "%RUN_DIR%\.selected_v03.tmp"
:skip_save_menu

echo ============================================================================
echo   Starsector MP One-Click Test Launcher (ss-server + P1 + P2)
echo   Starsector Dir: %STARSECTOR_DIR%
echo   Runtime Dir:    %RUN_DIR%
if defined V03_SAVE echo   Campaign v0.3:  %V03_SAVE%
echo ============================================================================
echo.

echo [1/4] Preparing isolated runtime folders for Server, P1, and P2...

if not exist "%RUN_DIR%\server\logs"        mkdir "%RUN_DIR%\server\logs"
if not exist "%RUN_DIR%\server\mods"        mkdir "%RUN_DIR%\server\mods"
if not exist "%RUN_DIR%\server\saves"       mkdir "%RUN_DIR%\server\saves"
if not exist "%RUN_DIR%\server\screenshots" mkdir "%RUN_DIR%\server\screenshots"

if not exist "%RUN_DIR%\client-p1\logs"        mkdir "%RUN_DIR%\client-p1\logs"
if not exist "%RUN_DIR%\client-p1\mods"        mkdir "%RUN_DIR%\client-p1\mods"
if not exist "%RUN_DIR%\client-p1\saves"       mkdir "%RUN_DIR%\client-p1\saves"
if not exist "%RUN_DIR%\client-p1\screenshots" mkdir "%RUN_DIR%\client-p1\screenshots"

if not exist "%RUN_DIR%\client-p2\logs"        mkdir "%RUN_DIR%\client-p2\logs"
if not exist "%RUN_DIR%\client-p2\mods"        mkdir "%RUN_DIR%\client-p2\mods"
if not exist "%RUN_DIR%\client-p2\saves"       mkdir "%RUN_DIR%\client-p2\saves"
if not exist "%RUN_DIR%\client-p2\screenshots" mkdir "%RUN_DIR%\client-p2\screenshots"

robocopy "%DIST_CLI%" "%RUN_DIR%\client-p1\mods\ss-mp-client" /E /R:2 /W:1 /XF ss_mp_client.json /NFL /NDL /NJH /NJS /NC /NS >nul
if errorlevel 8 goto :err_p1_copy
robocopy "%DIST_CLI%" "%RUN_DIR%\client-p2\mods\ss-mp-client" /E /R:2 /W:1 /XF ss_mp_client.json /NFL /NDL /NJH /NJS /NC /NS >nul
if errorlevel 8 goto :err_p2_copy

powershell -NoProfile -ExecutionPolicy Bypass -File "%ROOT_DIR%\tools\prepare-test-profiles.ps1" -RunDir "%RUN_DIR%" -ServerConfig "%DIST_SRV%\server.properties"
if errorlevel 1 exit /b 1

set "SERVER_CFG=%DIST_SRV%\server.properties"
if not defined V03_SAVE goto :skip_v03_prep
if exist "%RUN_DIR%\server\saves\%V03_SAVE%\campaign.xml" goto :v03_save_ready
if exist "%RUN_DIR%\server\saves\%V03_SAVE%\campaign.xml.gz" goto :v03_save_ready
if exist "%STARSECTOR_DIR%\saves\%V03_SAVE%\descriptor.xml" (
    robocopy "%STARSECTOR_DIR%\saves\%V03_SAVE%" "%RUN_DIR%\server\saves\%V03_SAVE%" /E /R:2 /W:1 /NFL /NDL /NJH /NJS /NC /NS >nul
) else if exist "%RUN_DIR%\client-p1\saves\%V03_SAVE%\descriptor.xml" (
    robocopy "%RUN_DIR%\client-p1\saves\%V03_SAVE%" "%RUN_DIR%\server\saves\%V03_SAVE%" /E /R:2 /W:1 /NFL /NDL /NJH /NJS /NC /NS >nul
)
:v03_save_ready
if not exist "%RUN_DIR%\server\saves\%V03_SAVE%\campaign.xml" if not exist "%RUN_DIR%\server\saves\%V03_SAVE%\campaign.xml.gz" goto :err_no_v03_save
set "SERVER_CFG=%RUN_DIR%\server\server.properties"
powershell -NoProfile -Command "$src=Join-Path $env:DIST_SRV 'server.properties'; $dst=$env:SERVER_CFG; $save=$env:V03_SAVE; $lines=Get-Content -LiteralPath $src; $map=[ordered]@{}; foreach($ln in $lines){ if($ln -match '^\s*([^=#\s]+)\s*=(.*)$'){ $map[$matches[1]]=$matches[2] } }; $map['campaign-save']=$save; $map['campaign-shared-wallet']='false'; $map['campaign-max-battle-workers']='2'; $map['campaign-worker-memory-mb']='768'; $out=foreach($k in $map.Keys){ $k+'='+$map[$k] }; [IO.File]::WriteAllLines($dst,[string[]]$out,[Text.UTF8Encoding]::new($false))"
if errorlevel 1 exit /b 1
echo [1/4] Prepared v0.3 dedicated headless save: %V03_SAVE%
:skip_v03_prep

set "COMMON_JVM=-noverify -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationLocal -XX:-BytecodeVerificationRemote -Djava.library.path=native\windows -Djava.util.Arrays.useLegacyMergeSort=true --enable-preview --add-opens=java.base/sun.nio.ch=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.util.concurrent=ALL-UNNAMED --add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED --add-opens=java.base/jdk.internal.ref=ALL-UNNAMED --add-opens=java.base/java.lang.reflect=ALL-UNNAMED --add-opens=java.base/java.lang.ref=ALL-UNNAMED --add-opens=java.base/java.text=ALL-UNNAMED --add-opens=java.desktop/java.awt.font=ALL-UNNAMED --add-opens=java.desktop/java.awt=ALL-UNNAMED --add-exports=java.base/jdk.internal.ref=ALL-UNNAMED --add-exports=java.base/jdk.internal.misc=ALL-UNNAMED --add-exports=java.base/sun.nio.ch=ALL-UNNAMED"

set "VANILLA_CP=janino.jar;commons-compiler.jar;commons-compiler-jdk.jar;starfarer.api.jar;starfarer_obf.jar;jogg-0.0.7.jar;jorbis-0.0.15.jar;json.jar;lwjgl.jar;jinput.jar;log4j-1.2.9.jar;lwjgl_util.jar;fs.sound_obf.jar;fs.common_obf.jar;xstream-1.4.10.jar;txw2-3.0.2.jar;jaxb-api-2.4.0-b180830.0359.jar;webp-imageio-0.1.6.jar"
set "SERVER_CP=%DIST_SRV%\ss-server.jar;%DIST_SRV%\lwjgl-headless.jar;janino.jar;commons-compiler.jar;commons-compiler-jdk.jar;starfarer.api.jar;starfarer_obf.jar;jogg-0.0.7.jar;jorbis-0.0.15.jar;json.jar;jinput.jar;log4j-1.2.9.jar;lwjgl_util.jar;fs.sound_obf.jar;fs.common_obf.jar;xstream-1.4.10.jar;txw2-3.0.2.jar;jaxb-api-2.4.0-b180830.0359.jar;webp-imageio-0.1.6.jar"

> "%RUN_DIR%\server\_run_server.bat" echo @echo off
>> "%RUN_DIR%\server\_run_server.bat" echo chcp 65001 ^>nul
>> "%RUN_DIR%\server\_run_server.bat" echo title SS-Server ^(TCP 25565^)
>> "%RUN_DIR%\server\_run_server.bat" echo powershell -NoProfile -ExecutionPolicy Bypass -File "%DIST_SRV%\prepare-core.ps1" -GameDir "%STARSECTOR_DIR%" -WorkingCore "%RUN_DIR%\server\starsector-core"
>> "%RUN_DIR%\server\_run_server.bat" echo if errorlevel 1 exit /b 1
>> "%RUN_DIR%\server\_run_server.bat" echo cd /d "%RUN_DIR%\server\starsector-core"
>> "%RUN_DIR%\server\_run_server.bat" echo "%JAVA_EXE%" %COMMON_JVM% -Xms512m -Xmx2048m -Dss.server.config="%SERVER_CFG%" -Dcom.fs.starfarer.settings.paths.logs="%RUN_DIR%\server\logs" -Dcom.fs.starfarer.settings.paths.saves="%RUN_DIR%\server\saves" -Dcom.fs.starfarer.settings.paths.screenshots="%RUN_DIR%\server\screenshots" -Dcom.fs.starfarer.settings.paths.mods="%RUN_DIR%\server\mods" -cp "%SERVER_CP%" ssmp.server.SsServerMain
>> "%RUN_DIR%\server\_run_server.bat" echo pause

> "%RUN_DIR%\client-p1\_run_p1.bat" echo @echo off
>> "%RUN_DIR%\client-p1\_run_p1.bat" echo chcp 65001 ^>nul
>> "%RUN_DIR%\client-p1\_run_p1.bat" echo title Starsector Client - P1
>> "%RUN_DIR%\client-p1\_run_p1.bat" echo powershell -NoProfile -ExecutionPolicy Bypass -File "%DIST_SRV%\prepare-core.ps1" -GameDir "%STARSECTOR_DIR%" -WorkingCore "%RUN_DIR%\client-p1\starsector-core"
>> "%RUN_DIR%\client-p1\_run_p1.bat" echo if errorlevel 1 exit /b 1
>> "%RUN_DIR%\client-p1\_run_p1.bat" echo if exist "%DIST_CLI%\tools\ss-save-sync.jar" if exist "%DIST_CLI%\tools\launch-coop-hidden.ps1" if exist "%JAVAW_EXE%" powershell -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "%DIST_CLI%\tools\launch-coop-hidden.ps1" -Mode test-watch -WatchRole friend -JavaW "%JAVAW_EXE%" -Jar "%DIST_CLI%\tools\ss-save-sync.jar" -SavesDir "%RUN_DIR%\client-p1\saves" -Config "%RUN_DIR%\client-p1\mods\ss-mp-client\data\config\ss_mp_client.json"
>> "%RUN_DIR%\client-p1\_run_p1.bat" echo cd /d "%RUN_DIR%\client-p1\starsector-core"
>> "%RUN_DIR%\client-p1\_run_p1.bat" echo "%JAVA_EXE%" %COMMON_JVM% -Xms1024m -Xmx2048m -Xss4m -Dcom.fs.starfarer.settings.paths.saves="%RUN_DIR%\client-p1\saves" -Dcom.fs.starfarer.settings.paths.screenshots="%RUN_DIR%\client-p1\screenshots" -Dcom.fs.starfarer.settings.paths.mods="%RUN_DIR%\client-p1\mods" -Dcom.fs.starfarer.settings.paths.logs="%RUN_DIR%\client-p1\logs" -cp "%VANILLA_CP%" com.fs.starfarer.StarfarerLauncher

> "%RUN_DIR%\client-p2\_run_p2.bat" echo @echo off
>> "%RUN_DIR%\client-p2\_run_p2.bat" echo chcp 65001 ^>nul
>> "%RUN_DIR%\client-p2\_run_p2.bat" echo title Starsector Client - P2
>> "%RUN_DIR%\client-p2\_run_p2.bat" echo powershell -NoProfile -ExecutionPolicy Bypass -File "%DIST_SRV%\prepare-core.ps1" -GameDir "%STARSECTOR_DIR%" -WorkingCore "%RUN_DIR%\client-p2\starsector-core"
>> "%RUN_DIR%\client-p2\_run_p2.bat" echo if errorlevel 1 exit /b 1
>> "%RUN_DIR%\client-p2\_run_p2.bat" echo if exist "%DIST_CLI%\tools\ss-save-sync.jar" if exist "%DIST_CLI%\tools\launch-coop-hidden.ps1" if exist "%JAVAW_EXE%" powershell -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "%DIST_CLI%\tools\launch-coop-hidden.ps1" -Mode test-watch -WatchRole friend -JavaW "%JAVAW_EXE%" -Jar "%DIST_CLI%\tools\ss-save-sync.jar" -SavesDir "%RUN_DIR%\client-p2\saves" -Config "%RUN_DIR%\client-p2\mods\ss-mp-client\data\config\ss_mp_client.json"
>> "%RUN_DIR%\client-p2\_run_p2.bat" echo cd /d "%RUN_DIR%\client-p2\starsector-core"
>> "%RUN_DIR%\client-p2\_run_p2.bat" echo "%JAVA_EXE%" %COMMON_JVM% -Xms1024m -Xmx2048m -Xss4m -Dcom.fs.starfarer.settings.paths.saves="%RUN_DIR%\client-p2\saves" -Dcom.fs.starfarer.settings.paths.screenshots="%RUN_DIR%\client-p2\screenshots" -Dcom.fs.starfarer.settings.paths.mods="%RUN_DIR%\client-p2\mods" -Dcom.fs.starfarer.settings.paths.logs="%RUN_DIR%\client-p2\logs" -cp "%VANILLA_CP%" com.fs.starfarer.StarfarerLauncher

if defined PREP_ONLY goto :prep_only

echo [2/4] Starting Headless Authoritative Server...
start "SS-Server" "%RUN_DIR%\server\_run_server.bat"

timeout /t 2 /nobreak >nul

echo [3/4] Starting Starsector Client P1...
start "Starsector Client - P1" "%RUN_DIR%\client-p1\_run_p1.bat"

timeout /t 2 /nobreak >nul

echo [4/4] Starting Starsector Client P2...
start "Starsector Client - P2" "%RUN_DIR%\client-p2\_run_p2.bat"

echo.
echo ============================================================================
echo   All 3 instances launched!
echo   1. In both Starsector Launchers, pick Windowed mode and click Play.
echo   2. Campaign v0.3 (--v03 save): Pull save_ssmp_coop and load; press F7 to align, F6 for chat, F8 for MP panel.
echo   3. Mission 3v3: Wait for SS-Server READY!, then open the three-ship multiplayer mission under Missions.
echo   4. Hotkeys: Tab ^(Tactical^) ^| U ^(Server AI^) ^| F1-F8 ^(Switch^) ^| F9 ^(Reset^) ^| F10 ^(Server/Leave^)
echo ============================================================================
echo.
pause
exit /b 0

:prep_only
echo [PREP-ONLY] Runtime environment and helper scripts are ready.
exit /b 0

:err_usage
echo Usage: launch-mp-test.bat ["path to Starsector"] [--v03 saveFolderName ^| --select ^| --3v3] [--prep-only]
pause
exit /b 1

:err_no_v03_save
echo [ERROR] v0.3 campaign save not found: %V03_SAVE%
pause
exit /b 1

:err_no_java
echo [ERROR] Java runtime not found: %JAVA_EXE%
pause
exit /b 1

:err_no_srv
echo [ERROR] Server jar not found: %DIST_SRV%\ss-server.jar
pause
exit /b 1

:err_no_cli
echo [ERROR] Client mod jar not found: %DIST_CLI%\jars\ss-mp-client.jar
pause
exit /b 1

:err_p1_copy
echo [ERROR] Could not update the client-p1 mod. Close that client and try again.
pause
exit /b 1

:err_p2_copy
echo [ERROR] Could not update the client-p2 mod. Close that client and try again.
pause
exit /b 1

:has_valid_save
if not exist "%~1\descriptor.xml" exit /b 1
if exist "%~1\campaign.xml" exit /b 0
if exist "%~1\campaign.xml.gz" exit /b 0
exit /b 1
