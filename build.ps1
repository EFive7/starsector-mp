param(
    [string]$StarsectorDir = $env:STARSECTOR_DIR,
    [switch]$Package
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$gameDirFile = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'Starsector-MP\game-dir.txt'
if (!$StarsectorDir -and (Test-Path -LiteralPath $gameDirFile -PathType Leaf)) {
    $StarsectorDir = [IO.File]::ReadAllText($gameDirFile).Trim()
}
if (!$StarsectorDir) { throw 'Pass -StarsectorDir or set STARSECTOR_DIR to the game installation directory.' }
$StarsectorDir = $StarsectorDir.TrimEnd('\')
$core = Join-Path $StarsectorDir "starsector-core"

Push-Location -LiteralPath $root
try {

Write-Host "=== [1/6] Generating Headless LWJGL Shims ===" -ForegroundColor Cyan
python "$root\tools\gen_headless_lwjgl.py" "$core\lwjgl.jar"
if ($LASTEXITCODE -ne 0) { throw "Headless source generation failed" }

Write-Host "=== [2/6] Compiling ss-server + common ===" -ForegroundColor Cyan
$srvClasses = "$root\build\server-classes"
if (Test-Path -LiteralPath $srvClasses) { Remove-Item -LiteralPath $srvClasses -Recurse -Force }
New-Item -ItemType Directory -Force -Path $srvClasses | Out-Null

$srvCompileCp = "$core\starfarer.api.jar;$core\starfarer_obf.jar;$core\fs.common_obf.jar;$core\fs.sound_obf.jar;$core\lwjgl.jar;$core\lwjgl_util.jar;$core\json.jar;$core\log4j-1.2.9.jar"
$srvSources = @()
$srvSources += Get-ChildItem -LiteralPath "$root\common\src" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
$srvSources += Get-ChildItem -LiteralPath "$root\ss-server\src-lwjgl" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
$srvSources += Get-ChildItem -LiteralPath "$root\ss-server\src" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
function Write-SourceList([string]$Path, [string[]]$Sources) {
    $prefix = $root.TrimEnd('\') + '\'
    $quoted = foreach ($source in $Sources) {
        $rel = if ($source.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)) { $source.Substring($prefix.Length) } else { $source }
        '"' + $rel.Replace('\', '/') + '"'
    }
    [IO.File]::WriteAllLines($Path, [string[]]$quoted, [Text.UTF8Encoding]::new($false))
}
Write-SourceList "$root\build\server-sources.txt" $srvSources

& javac --release 17 -encoding UTF-8 -cp $srvCompileCp -d $srvClasses "@build\server-sources.txt"
if ($LASTEXITCODE -ne 0) { throw "ss-server compilation failed" }

Write-Host "=== [3/6] Packaging dist\ss-server ===" -ForegroundColor Cyan
$distSrv = "$root\dist\ss-server"
New-Item -ItemType Directory -Force -Path $distSrv | Out-Null
Remove-Item -LiteralPath "$distSrv\ss-save-sync.jar", "$distSrv\sync-save.bat", "$distSrv\launch-coop-hidden.ps1" -Force -ErrorAction SilentlyContinue
python "$root\tools\build_headless_lwjgl_jar.py" "$core\lwjgl.jar"
if ($LASTEXITCODE -ne 0) { throw "Headless packaging failed" }
& jar cf "$distSrv\ss-server.jar" -C $srvClasses com -C $srvClasses ssmp
if ($LASTEXITCODE -ne 0) { throw "Server packaging failed" }
Copy-Item -LiteralPath "$root\ss-server\prepare-core.ps1" -Destination $distSrv -Force
Copy-Item -LiteralPath "$root\ss-server\start-server.bat" -Destination "$distSrv\start-server.bat" -Force
Copy-Item -LiteralPath "$root\ss-server\start-server.sh" -Destination "$distSrv\start-server.sh" -Force
Copy-Item -LiteralPath "$root\ss-server\server-gui.ps1" -Destination "$distSrv\server-gui.ps1" -Force
Copy-Item -LiteralPath "$root\ss-server\SS-MP开服助手.bat" -Destination "$distSrv\SS-MP开服助手.bat" -Force
if (!(Test-Path -LiteralPath "$distSrv\server.properties")) {
    Copy-Item -LiteralPath "$root\ss-server\server.properties" -Destination $distSrv
}

Write-Host "=== [4/6] Compiling client-mod + common ===" -ForegroundColor Cyan
$cliClasses = "$root\build\client-classes"
if (Test-Path -LiteralPath $cliClasses) { Remove-Item -LiteralPath $cliClasses -Recurse -Force }
New-Item -ItemType Directory -Force -Path $cliClasses | Out-Null

$cliCompileCp = "$core\starfarer.api.jar;$core\lwjgl.jar;$core\lwjgl_util.jar;$core\json.jar;$core\log4j-1.2.9.jar"
$cliSources = @()
$cliSources += Get-ChildItem -LiteralPath "$root\common\src" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
$cliSources += Get-ChildItem -LiteralPath "$root\client-mod\src" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
Write-SourceList "$root\build\client-sources.txt" $cliSources

& javac --release 17 -encoding UTF-8 -cp $cliCompileCp -d $cliClasses "@build\client-sources.txt"
if ($LASTEXITCODE -ne 0) { throw "client-mod compilation failed" }

Write-Host "=== [5/6] Packaging dist\ss-mp-client ===" -ForegroundColor Cyan
$distCli = "$root\dist\ss-mp-client"
if (Test-Path -LiteralPath $distCli) { Remove-Item -LiteralPath $distCli -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$distCli\jars", "$distCli\tools", "$distCli\data\config", "$distCli\data\missions\mp_test_battle" | Out-Null

& jar cf "$distCli\jars\ss-mp-client.jar" -C $cliClasses .
if ($LASTEXITCODE -ne 0) { throw "Client packaging failed" }

Write-Host "=== [6/6] Compiling sync-tool (ss-save-sync.jar) ===" -ForegroundColor Cyan
$syncClasses = "$root\build\sync-classes"
if (Test-Path -LiteralPath $syncClasses) { Remove-Item -LiteralPath $syncClasses -Recurse -Force }
New-Item -ItemType Directory -Force -Path $syncClasses | Out-Null
$syncSources = @()
$syncSources += Get-ChildItem -LiteralPath "$root\common\src\ssmp\protocol" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
$syncSources += Get-ChildItem -LiteralPath "$root\sync-tool\src" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
Write-SourceList "$root\build\sync-sources.txt" $syncSources
& javac --release 17 -encoding UTF-8 -d $syncClasses "@build\sync-sources.txt"
if ($LASTEXITCODE -ne 0) { throw "sync-tool compilation failed" }
& jar cf "$distCli\tools\ss-save-sync.jar" -C $syncClasses .
if ($LASTEXITCODE -ne 0) { throw "sync-tool packaging failed" }
Copy-Item -LiteralPath "$root\sync-tool\sync-save.bat" -Destination "$distCli\sync-save.bat" -Force
Copy-Item -LiteralPath "$root\sync-tool\start-coop-client.bat" -Destination "$distCli\start-coop-client.bat" -Force
Copy-Item -LiteralPath "$root\sync-tool\launch-coop-hidden.ps1" -Destination "$distCli\tools\launch-coop-hidden.ps1" -Force

Copy-Item -LiteralPath "$root\client-mod\mod_info.json" -Destination "$distCli\mod_info.json" -Force
Copy-Item -LiteralPath "$root\client-mod\data\config\ss_mp_client.json" -Destination "$distCli\data\config\ss_mp_client.json" -Force
Copy-Item -LiteralPath "$root\client-mod\data\config\settings.json" -Destination "$distCli\data\config\settings.json" -Force
Copy-Item -LiteralPath "$root\client-mod\data\missions\mission_list.csv" -Destination "$distCli\data\missions\mission_list.csv" -Force
Get-ChildItem -LiteralPath "$root\client-mod\data\missions\mp_test_battle" -File | ForEach-Object {
    Copy-Item -LiteralPath $_.FullName -Destination (Join-Path "$distCli\data\missions\mp_test_battle" $_.Name) -Force
}
Copy-Item -LiteralPath "$core\data\missions\ambush\icon.jpg" -Destination "$distCli\data\missions\mp_test_battle\icon.jpg" -Force

if ($Package) {
    Compress-Archive -Force -LiteralPath "$distCli" -DestinationPath "$root\dist\ss-mp-client.zip"
    Compress-Archive -Force -LiteralPath "$distSrv\ss-server.jar", "$distSrv\lwjgl-headless.jar", "$distSrv\start-server.bat", "$distSrv\start-server.sh", "$distSrv\prepare-core.ps1", "$distSrv\server-gui.ps1", "$distSrv\SS-MP开服助手.bat", "$root\ss-server\server.properties" -DestinationPath "$root\dist\ss-server.zip"
}

Write-Host "BUILD COMPLETE!" -ForegroundColor Green
} finally {
    Pop-Location
}
