param(
    [string]$Mode,
    [string]$WatchRole = "friend",
    [string]$JavaW,
    [string]$Jar,
    [string]$GameExe = "",
    [string]$GameDir = "",
    [string]$SavesDir,
    [string]$Config = ""
)

$ErrorActionPreference = "Stop"

function Resolve-JavaW([string]$Candidate) {
    if ($Candidate -and (Test-Path -LiteralPath $Candidate -PathType Leaf)) {
        return $Candidate
    }
    $cmd = Get-Command javaw -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cmd -and $cmd.Source -and (Test-Path -LiteralPath $cmd.Source -PathType Leaf)) {
        return $cmd.Source
    }
    return ""
}

function Quote-WinArg([string]$v) {
    if ([string]::IsNullOrEmpty($v)) { return '""' }
    if ($v -notmatch '[\s"]') { return $v }
    $escaped = [regex]::Replace($v, '(\\*)"', '$1$1\"')
    $escaped = [regex]::Replace($escaped, '(\\+)$', '$1$1')
    return '"' + $escaped + '"'
}

$resolvedJavaW = Resolve-JavaW $JavaW
$hasSyncTools = ($Jar -and (Test-Path -LiteralPath $Jar -PathType Leaf) -and $resolvedJavaW -and $SavesDir)

if ($Mode -eq "client") {
    if (!$GameExe -or !(Test-Path -LiteralPath $GameExe -PathType Leaf)) { exit 1 }
    $p = Start-Process -FilePath $GameExe -WorkingDirectory $GameDir -PassThru
    if (!$hasSyncTools) { exit 0 }
    $argList = @("-cp", (Quote-WinArg $Jar), "ssmp.sync.SaveSyncCli", "watch-friend", "--startup-pull", "--parent-pid", "$($p.Id)", "--saves-dir", (Quote-WinArg $SavesDir))
    if ($Config -and (Test-Path -LiteralPath $Config -PathType Leaf)) {
        $argList += @("--config", (Quote-WinArg $Config))
    }
    Start-Process -FilePath $resolvedJavaW -ArgumentList $argList -WindowStyle Hidden | Out-Null
    exit 0
}

if (!$hasSyncTools) { exit 0 }

$cur = Get-CimInstance Win32_Process -Filter ("ProcessId=" + $PID)
$ppid = $cur.ParentProcessId
$argList = @("-cp", (Quote-WinArg $Jar), "ssmp.sync.SaveSyncCli", "watch-friend", "--startup-pull", "--parent-pid", "$ppid", "--saves-dir", (Quote-WinArg $SavesDir))
if ($Config -and (Test-Path -LiteralPath $Config -PathType Leaf)) {
    $argList += @("--config", (Quote-WinArg $Config))
}
Start-Process -FilePath $resolvedJavaW -ArgumentList $argList -WindowStyle Hidden | Out-Null
exit 0
