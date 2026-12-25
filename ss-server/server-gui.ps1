param(
    [string]$PreviewOut = ""
)

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

$csharpRunner = @'
using System;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Threading;

public sealed class SsmpServerRunner {
    private Process _proc;
    private StreamWriter _stdin;
    private readonly ConcurrentQueue<string> _lines = new ConcurrentQueue<string>();
    private readonly object _lock = new object();
    private volatile int _exitCode = 0;

    public bool IsRunning {
        get {
            lock (_lock) {
                return _proc != null && !_proc.HasExited;
            }
        }
    }

    public int ExitCode {
        get { return _exitCode; }
    }

    public bool StartProcess(string fileName, string arguments, string workingDir) {
        lock (_lock) {
            if (_proc != null && !_proc.HasExited) return false;
            _exitCode = 0;
            ProcessStartInfo psi = new ProcessStartInfo();
            psi.FileName = fileName;
            psi.Arguments = arguments;
            psi.WorkingDirectory = workingDir;
            psi.UseShellExecute = false;
            psi.CreateNoWindow = true;
            psi.RedirectStandardOutput = true;
            psi.RedirectStandardError = true;
            psi.RedirectStandardInput = true;
            psi.StandardOutputEncoding = Encoding.UTF8;
            psi.StandardErrorEncoding = Encoding.UTF8;
            _proc = new Process();
            _proc.StartInfo = psi;
            _proc.EnableRaisingEvents = true;
            _proc.Exited += (s, e) => {
                try { _exitCode = _proc.ExitCode; } catch {}
            };
            _proc.Start();
            _stdin = new StreamWriter(_proc.StandardInput.BaseStream, new UTF8Encoding(false));
            _stdin.AutoFlush = true;
            StartReader(_proc.StandardOutput, "");
            StartReader(_proc.StandardError, "[ERR] ");
            return true;
        }
    }

    private void StartReader(StreamReader reader, string prefix) {
        Thread t = new Thread(() => {
            try {
                string line;
                while ((line = reader.ReadLine()) != null) {
                    _lines.Enqueue(prefix + line);
                }
            } catch {}
        });
        t.IsBackground = true;
        t.Start();
    }

    public string[] DrainLines() {
        var list = new System.Collections.Generic.List<string>();
        string item;
        while (_lines.TryDequeue(out item)) {
            list.Add(item);
        }
        return list.ToArray();
    }

    public bool SendLine(string text) {
        lock (_lock) {
            if (_proc == null || _proc.HasExited || _stdin == null) return false;
            try {
                _stdin.WriteLine(text);
                _stdin.Flush();
                return true;
            } catch {
                return false;
            }
        }
    }

    public void Kill() {
        lock (_lock) {
            if (_proc == null) return;
            try {
                if (!_proc.HasExited) _proc.Kill();
            } catch {}
            _stdin = null;
        }
    }
}
'@

if (-not ("SsmpServerRunner" -as [type])) {
    Add-Type -TypeDefinition $csharpRunner -Language CSharp
}

[System.Windows.Forms.Application]::EnableVisualStyles()

$script:SrvDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$script:SrvDir = $script:SrvDir.TrimEnd('\')
$script:GameDirRecord = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'Starsector-MP\game-dir.txt'
$script:PropFile = Join-Path $script:SrvDir 'server.properties'
$script:Runner = New-Object SsmpServerRunner
$script:Phase = 'IDLE'
$script:CachedFingerprint = ''
$script:StopDeadline = [DateTime]::MinValue
$script:ClosePendingAfterStop = $false
$script:MaxLogLines = 650

$cBg        = [System.Drawing.Color]::FromArgb(8, 16, 28)
$cPanel     = [System.Drawing.Color]::FromArgb(14, 26, 44)
$cPanelAlt  = [System.Drawing.Color]::FromArgb(11, 22, 38)
$cBorder    = [System.Drawing.Color]::FromArgb(35, 86, 128)
$cInput     = [System.Drawing.Color]::FromArgb(6, 15, 26)
$cLogBg     = [System.Drawing.Color]::FromArgb(5, 11, 20)
$cCyan      = [System.Drawing.Color]::FromArgb(56, 217, 255)
$cMint      = [System.Drawing.Color]::FromArgb(75, 227, 160)
$cAmber     = [System.Drawing.Color]::FromArgb(245, 176, 65)
$cRed       = [System.Drawing.Color]::FromArgb(255, 107, 107)
$cText      = [System.Drawing.Color]::FromArgb(228, 242, 255)
$cMuted     = [System.Drawing.Color]::FromArgb(142, 178, 212)

$fontMain   = New-Object System.Drawing.Font("Microsoft YaHei UI", 9.5)
$fontBold   = New-Object System.Drawing.Font("Microsoft YaHei UI", 9.5, [System.Drawing.FontStyle]::Bold)
$fontTitle  = New-Object System.Drawing.Font("Microsoft YaHei UI", 13.0, [System.Drawing.FontStyle]::Bold)
$fontSmall  = New-Object System.Drawing.Font("Microsoft YaHei UI", 8.5)
$fontMono   = New-Object System.Drawing.Font("Consolas", 9.5)

function New-HudPanel([int]$x, [int]$y, [int]$w, [int]$h, [System.Drawing.Color]$borderColor) {
    $p = New-Object System.Windows.Forms.Panel
    $p.Location = New-Object System.Drawing.Point($x, $y)
    $p.Size = New-Object System.Drawing.Size($w, $h)
    $p.BackColor = $cPanel
    $p.Tag = $borderColor
    $p.Add_Paint({
        param($sender, $e)
        $col = [System.Drawing.Color]$sender.Tag
        $pen = New-Object System.Drawing.Pen($col, 1)
        try {
            $e.Graphics.DrawRectangle($pen, 0, 0, $sender.Width - 1, $sender.Height - 1)
        } finally {
            $pen.Dispose()
        }
    })
    return $p
}

function New-HudLabel([string]$text, [int]$x, [int]$y, [int]$w, [int]$h, [System.Drawing.Color]$color, [System.Drawing.Font]$font) {
    $lbl = New-Object System.Windows.Forms.Label
    $lbl.Text = $text
    $lbl.Location = New-Object System.Drawing.Point($x, $y)
    $lbl.Size = New-Object System.Drawing.Size($w, $h)
    $lbl.ForeColor = $color
    $lbl.Font = $font
    $lbl.BackColor = [System.Drawing.Color]::Transparent
    return $lbl
}

function New-HudButton([string]$text, [int]$x, [int]$y, [int]$w, [int]$h, [System.Drawing.Color]$back, [System.Drawing.Color]$fore, [System.Drawing.Color]$border) {
    $btn = New-Object System.Windows.Forms.Button
    $btn.Text = $text
    $btn.Location = New-Object System.Drawing.Point($x, $y)
    $btn.Size = New-Object System.Drawing.Size($w, $h)
    $btn.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
    $btn.FlatAppearance.BorderSize = 1
    $btn.FlatAppearance.BorderColor = $border
    $btn.BackColor = $back
    $btn.ForeColor = $fore
    $btn.Font = $fontBold
    $btn.Cursor = [System.Windows.Forms.Cursors]::Hand
    return $btn
}

function New-HudTextBox([string]$text, [int]$x, [int]$y, [int]$w, [int]$h, [bool]$readOnly = $false) {
    $tb = New-Object System.Windows.Forms.TextBox
    $tb.Text = $text
    $tb.Location = New-Object System.Drawing.Point($x, $y)
    $tb.Size = New-Object System.Drawing.Size($w, $h)
    $tb.BackColor = $cInput
    $tb.ForeColor = $cText
    $tb.BorderStyle = [System.Windows.Forms.BorderStyle]::FixedSingle
    $tb.Font = $fontMain
    $tb.ReadOnly = $readOnly
    return $tb
}

function Test-StarsectorDir([string]$dir) {
    if ([string]::IsNullOrWhiteSpace($dir)) { return $false }
    $clean = $dir.Trim().Trim('"').TrimEnd('\')
    if (-not (Test-Path -LiteralPath $clean -PathType Container)) { return $false }
    $coreJar = Join-Path $clean 'starsector-core\starfarer_obf.jar'
    $javaExe = Join-Path $clean 'jre\bin\java.exe'
    return (Test-Path -LiteralPath $coreJar -PathType Leaf) -and (Test-Path -LiteralPath $javaExe -PathType Leaf)
}

function Resolve-InitialGameDir {
    $candidates = @()
    if (Test-Path -LiteralPath $script:GameDirRecord -PathType Leaf) {
        $saved = ([IO.File]::ReadAllText($script:GameDirRecord, [Text.Encoding]::UTF8)).Trim()
        if ($saved) { $candidates += $saved }
    }
    $candidates += $script:SrvDir
    $parent = Split-Path -Parent $script:SrvDir
    if ($parent) { $candidates += $parent }
    foreach ($c in $candidates) {
        if (Test-StarsectorDir $c) {
            return $c.TrimEnd('\')
        }
    }
    return ""
}

function Save-GameDirRecord([string]$gameDir) {
    if (Test-StarsectorDir $gameDir) {
        $dir = Split-Path -Parent $script:GameDirRecord
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        [IO.File]::WriteAllText($script:GameDirRecord, $gameDir.TrimEnd('\'), [Text.UTF8Encoding]::new($false))
    }
}

function Resolve-DataDir([string]$gameDir) {
    $srvFull = [IO.Path]::GetFullPath($script:SrvDir).TrimEnd('\')
    if (Test-StarsectorDir $gameDir) {
        $gameFull = [IO.Path]::GetFullPath($gameDir).TrimEnd('\')
        if ($srvFull.Equals($gameFull, [StringComparison]::OrdinalIgnoreCase) -or
            $srvFull.StartsWith($gameFull + '\', [StringComparison]::OrdinalIgnoreCase)) {
            return @{
                DataDir = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'Starsector-MP\server'
                IsInsideGame = $true
            }
        }
    }
    return @{
        DataDir = $srvFull
        IsInsideGame = $false
    }
}

function Read-LocalFingerprint([string]$gameDir) {
    $homeDir = [Environment]::GetFolderPath('UserProfile')
    $mpDir = Join-Path $homeDir '.starsector-mp'
    $p12 = Join-Path $mpDir 'identity.p12'
    $passFile = Join-Path $mpDir 'identity.pass'
    if (-not (Test-Path -LiteralPath $p12 -PathType Leaf) -or -not (Test-Path -LiteralPath $passFile -PathType Leaf)) {
        return ""
    }
    $pass = ([IO.File]::ReadAllText($passFile, [Text.Encoding]::UTF8)).Trim()
    try {
        $flags = [System.Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet
        $col = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2Collection
        $col.Import($p12, $pass, $flags)
        if ($col.Count -gt 0) {
            $sha = [System.Security.Cryptography.SHA256]::Create()
            try {
                $hash = $sha.ComputeHash($col[0].RawData)
                return ([BitConverter]::ToString($hash)).Replace('-', '').ToLowerInvariant()
            } finally {
                $sha.Dispose()
            }
        }
    } catch {}
    if (Test-StarsectorDir $gameDir) {
        $keytool = Join-Path $gameDir 'jre\bin\keytool.exe'
        if (Test-Path -LiteralPath $keytool -PathType Leaf) {
            try {
                $psi = New-Object System.Diagnostics.ProcessStartInfo
                $psi.FileName = $keytool
                $psi.Arguments = "-list -v -alias server -keystore `"$p12`" -storetype PKCS12 -storepass `"$pass`""
                $psi.UseShellExecute = $false
                $psi.CreateNoWindow = $true
                $psi.RedirectStandardOutput = $true
                $psi.StandardOutputEncoding = [Text.Encoding]::UTF8
                $p = [System.Diagnostics.Process]::Start($psi)
                $outText = $p.StandardOutput.ReadToEnd()
                $p.WaitForExit(3000) | Out-Null
                if ($outText -match 'SHA-?256:\s*([0-9A-Fa-f:]+)') {
                    return $Matches[1].Replace(':', '').ToLowerInvariant()
                }
            } catch {}
        }
    }
    return ""
}

function Get-LocalIpCandidates {
    $list = New-Object System.Collections.Generic.List[object]
    $seen = New-Object System.Collections.Generic.HashSet[string]
    try {
        $nics = [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()
        foreach ($nic in $nics) {
            if ($nic.OperationalStatus -ne [System.Net.NetworkInformation.OperationalStatus]::Up) { continue }
            if ($nic.NetworkInterfaceType -eq [System.Net.NetworkInformation.NetworkInterfaceType]::Loopback) { continue }
            $props = $nic.GetIPProperties()
            foreach ($ua in $props.UnicastAddresses) {
                if ($ua.Address.AddressFamily -ne [System.Net.Sockets.AddressFamily]::InterNetwork) { continue }
                $ip = $ua.Address.ToString()
                if ($ip.StartsWith("127.") -or $ip.StartsWith("169.254.") -or $ip.StartsWith("198.18.") -or $ip.StartsWith("198.19.")) { continue }
                if (-not $seen.Add($ip)) { continue }
                $nameLow = $nic.Name.ToLowerInvariant()
                $isVirtualSwitch = $nameLow.Contains("vethernet") -or $nameLow.Contains("wsl") -or $nameLow.Contains("hyper-v") -or $nameLow.Contains("vmware") -or $nameLow.Contains("virtualbox")
                $tag = "局域网"
                $prio = 2
                if ($ip.StartsWith("100.")) { $tag = "Tailscale/虚拟网"; $prio = 0 }
                elseif ($ip.StartsWith("26.")) { $tag = "Radmin VPN"; $prio = 0 }
                elseif ($isVirtualSwitch) { $tag = "虚拟网卡"; $prio = 4 }
                elseif ($ip.StartsWith("192.168.")) { $tag = "局域网"; $prio = 1 }
                elseif ($ip.StartsWith("10.") -or $ip.StartsWith("172.")) { $tag = "内网/虚拟网"; $prio = 2 }
                $list.Add([PSCustomObject]@{ Ip = $ip; Prio = $prio; Display = "$ip  [$tag - $($nic.Name)]" })
            }
        }
    } catch {}
    $sorted = New-Object System.Collections.Generic.List[object]
    foreach ($it in ($list | Sort-Object Prio, Ip)) {
        $sorted.Add($it)
    }
    if ($seen.Add("127.0.0.1")) {
        $sorted.Add([PSCustomObject]@{ Ip = "127.0.0.1"; Prio = 9; Display = "127.0.0.1  [仅本机测试]" })
    }
    return $sorted
}

function Read-ServerProperties {
    $orderedKeys = New-Object System.Collections.Generic.List[string]
    $props = @{}
    $defaults = [ordered]@{
        'server-ip' = '0.0.0.0'
        'server-port' = '25565'
        'max-players' = '8'
        'tick-rate' = '60'
        'snapshot-rate' = '30'
        'auto-reset-seconds' = '8.0'
        'allow-ai-control-unpiloted' = 'true'
        'access-token' = ''
        'campaign-save' = ''
        'campaign-tick-rate' = '20'
        'campaign-autosave-minutes' = '10'
        'campaign-host-name' = 'SS-Server'
        'campaign-shared-wallet' = 'false'
        'campaign-starting-credits' = '50000'
        'campaign-max-battle-workers' = '2'
        'campaign-worker-memory-mb' = '768'
        'campaign-unlock-all-gates' = 'false'
        'campaign-allow-attack-neutral' = 'true'
    }
    foreach ($k in $defaults.Keys) {
        $orderedKeys.Add($k)
        $props[$k] = $defaults[$k]
    }
    if (Test-Path -LiteralPath $script:PropFile -PathType Leaf) {
        $lines = [IO.File]::ReadAllLines($script:PropFile, [Text.Encoding]::UTF8)
        foreach ($raw in $lines) {
            $trim = $raw.Trim()
            if ([string]::IsNullOrEmpty($trim) -or $trim.StartsWith('#') -or $trim.StartsWith('!')) { continue }
            $idx = $trim.IndexOf('=')
            if ($idx -le 0) { continue }
            $k = $trim.Substring(0, $idx).Trim()
            $v = $trim.Substring($idx + 1).Trim()
            if (-not $props.ContainsKey($k)) { $orderedKeys.Add($k) }
            $props[$k] = $v
        }
    }
    return @{ Keys = $orderedKeys; Map = $props }
}

function Write-ServerProperties($propState) {
    $lines = New-Object System.Collections.Generic.List[string]
    foreach ($k in $propState.Keys) {
        $val = if ($propState.Map.ContainsKey($k)) { [string]$propState.Map[$k] } else { "" }
        $lines.Add("$k=$val")
    }
    [IO.File]::WriteAllLines($script:PropFile, $lines.ToArray(), [Text.UTF8Encoding]::new($false))
}

function Get-CampaignSaveList([string]$savesDir) {
    $items = New-Object System.Collections.Generic.List[object]
    if ([string]::IsNullOrWhiteSpace($savesDir) -or -not (Test-Path -LiteralPath $savesDir -PathType Container)) {
        return $items
    }
    $dirs = Get-ChildItem -LiteralPath $savesDir -Directory -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending
    foreach ($d in $dirs) {
        $campXml = Join-Path $d.FullName 'campaign.xml'
        if (Test-Path -LiteralPath $campXml -PathType Leaf) {
            $items.Add([PSCustomObject]@{
                Name = $d.Name
                Modified = $d.LastWriteTime.ToString("yyyy-MM-dd HH:mm")
                FullPath = $d.FullName
            })
        }
    }
    return $items
}

function Quote-Arg([string]$s) {
    return '"' + $s.Replace('"', '\"') + '"'
}

$form = New-Object System.Windows.Forms.Form
$form.Text = "Starsector-MP (SS-MP) v0.3.2 开服助手"
$form.ClientSize = New-Object System.Drawing.Size(1024, 728)
$form.AutoScaleMode = [System.Windows.Forms.AutoScaleMode]::None
$form.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::FixedSingle
$form.MaximizeBox = $false
$form.StartPosition = [System.Windows.Forms.FormStartPosition]::CenterScreen
$form.BackColor = $cBg
$form.ForeColor = $cText
$form.Font = $fontMain

$pnlHeader = New-HudPanel 14 12 996 50 $cCyan
$pnlHeader.BackColor = $cPanelAlt
$form.Controls.Add($pnlHeader)

$lblTitle = New-HudLabel "SS-MP v0.3.2 专用服务端开服助手" 16 11 400 28 $cCyan $fontTitle
$pnlHeader.Controls.Add($lblTitle)

$lblSubTitle = New-HudLabel "零命令行配置 · 自动识别存档 · 一键生成队友连接码" 370 16 420 22 $cMuted $fontMain
$pnlHeader.Controls.Add($lblSubTitle)

$lblStatusBadge = New-Object System.Windows.Forms.Label
$lblStatusBadge.Location = New-Object System.Drawing.Point(820, 11)
$lblStatusBadge.Size = New-Object System.Drawing.Size(160, 28)
$lblStatusBadge.Text = "● 服务端未运行"
$lblStatusBadge.TextAlign = [System.Drawing.ContentAlignment]::MiddleCenter
$lblStatusBadge.Font = $fontBold
$lblStatusBadge.BackColor = [System.Drawing.Color]::FromArgb(26, 38, 56)
$lblStatusBadge.ForeColor = $cMuted
$pnlHeader.Controls.Add($lblStatusBadge)

$pnlPaths = New-HudPanel 14 70 996 106 $cBorder
$form.Controls.Add($pnlPaths)

$pnlPaths.Controls.Add((New-HudLabel "1. 游戏安装目录：" 14 14 130 24 $cCyan $fontBold))
$txtGameDir = New-HudTextBox "" 146 12 610 25 $false
$pnlPaths.Controls.Add($txtGameDir)
$btnBrowseGame = New-HudButton "浏览选择..." 766 11 105 27 ([System.Drawing.Color]::FromArgb(20, 56, 86)) $cText $cCyan
$pnlPaths.Controls.Add($btnBrowseGame)
$btnCheckGame = New-HudButton "校验路径" 880 11 100 27 ([System.Drawing.Color]::FromArgb(20, 44, 68)) $cMuted $cBorder
$pnlPaths.Controls.Add($btnCheckGame)

$pnlPaths.Controls.Add((New-HudLabel "2. 联机战役存档：" 14 49 130 24 $cCyan $fontBold))
$cmbSave = New-Object System.Windows.Forms.ComboBox
$cmbSave.Location = New-Object System.Drawing.Point(146, 47)
$cmbSave.Size = New-Object System.Drawing.Size(430, 26)
$cmbSave.DropDownStyle = [System.Windows.Forms.ComboBoxStyle]::DropDownList
$cmbSave.BackColor = $cInput
$cmbSave.ForeColor = $cText
$cmbSave.Font = $fontMain
$pnlPaths.Controls.Add($cmbSave)

$btnRefreshSaves = New-HudButton "刷新列表" 586 46 88 27 ([System.Drawing.Color]::FromArgb(20, 44, 68)) $cText $cBorder
$pnlPaths.Controls.Add($btnRefreshSaves)
$btnImportSave = New-HudButton "从本机游戏导入存档..." 682 46 178 27 ([System.Drawing.Color]::FromArgb(16, 68, 52)) $cMint $cMint
$pnlPaths.Controls.Add($btnImportSave)
$btnOpenSavesDir = New-HudButton "打开存档目录" 868 46 112 27 ([System.Drawing.Color]::FromArgb(20, 44, 68)) $cText $cBorder
$pnlPaths.Controls.Add($btnOpenSavesDir)

$lblDataDirHint = New-HudLabel "" 16 80 964 20 $cMuted $fontSmall
$pnlPaths.Controls.Add($lblDataDirHint)

$pnlConfig = New-HudPanel 14 184 504 222 $cBorder
$form.Controls.Add($pnlConfig)
$pnlConfig.Controls.Add((New-HudLabel "3. 开服参数配置（自动保存至 server.properties）" 14 10 470 22 $cCyan $fontBold))

$pnlConfig.Controls.Add((New-HudLabel "TCP 端口:" 16 44 74 22 $cText $fontMain))
$numPort = New-Object System.Windows.Forms.NumericUpDown
$numPort.Location = New-Object System.Drawing.Point(92, 41)
$numPort.Size = New-Object System.Drawing.Size(80, 25)
$numPort.Minimum = 1
$numPort.Maximum = 65535
$numPort.Value = 25565
$numPort.BackColor = $cInput
$numPort.ForeColor = $cText
$pnlConfig.Controls.Add($numPort)

$pnlConfig.Controls.Add((New-HudLabel "人数上限:" 184 44 74 22 $cText $fontMain))
$numMaxPlayers = New-Object System.Windows.Forms.NumericUpDown
$numMaxPlayers.Location = New-Object System.Drawing.Point(260, 41)
$numMaxPlayers.Size = New-Object System.Drawing.Size(64, 25)
$numMaxPlayers.Minimum = 1
$numMaxPlayers.Maximum = 127
$numMaxPlayers.Value = 8
$numMaxPlayers.BackColor = $cInput
$numMaxPlayers.ForeColor = $cText
$pnlConfig.Controls.Add($numMaxPlayers)

$pnlConfig.Controls.Add((New-HudLabel "房间口令:" 334 44 70 22 $cText $fontMain))
$txtToken = New-HudTextBox "" 404 41 84 25 $false
$pnlConfig.Controls.Add($txtToken)

$pnlConfig.Controls.Add((New-HudLabel "初始星币:" 16 79 74 22 $cText $fontMain))
$numCredits = New-Object System.Windows.Forms.NumericUpDown
$numCredits.Location = New-Object System.Drawing.Point(92, 76)
$numCredits.Size = New-Object System.Drawing.Size(96, 25)
$numCredits.Minimum = 0
$numCredits.Maximum = 100000000
$numCredits.Increment = 5000
$numCredits.Value = 50000
$numCredits.BackColor = $cInput
$numCredits.ForeColor = $cText
$pnlConfig.Controls.Add($numCredits)

$pnlConfig.Controls.Add((New-HudLabel "自动存盘(分):" 198 79 98 22 $cText $fontMain))
$numAutosave = New-Object System.Windows.Forms.NumericUpDown
$numAutosave.Location = New-Object System.Drawing.Point(298, 76)
$numAutosave.Size = New-Object System.Drawing.Size(62, 25)
$numAutosave.Minimum = 0
$numAutosave.Maximum = 1440
$numAutosave.Value = 10
$numAutosave.BackColor = $cInput
$numAutosave.ForeColor = $cText
$pnlConfig.Controls.Add($numAutosave)

$pnlConfig.Controls.Add((New-HudLabel "并发战场数:" 16 114 86 22 $cText $fontMain))
$numWorkers = New-Object System.Windows.Forms.NumericUpDown
$numWorkers.Location = New-Object System.Drawing.Point(104, 111)
$numWorkers.Size = New-Object System.Drawing.Size(60, 25)
$numWorkers.Minimum = 0
$numWorkers.Maximum = 8
$numWorkers.Value = 2
$numWorkers.BackColor = $cInput
$numWorkers.ForeColor = $cText
$pnlConfig.Controls.Add($numWorkers)

$pnlConfig.Controls.Add((New-HudLabel "单战场内存(MB):" 176 114 114 22 $cText $fontMain))
$numWorkerMem = New-Object System.Windows.Forms.NumericUpDown
$numWorkerMem.Location = New-Object System.Drawing.Point(292, 111)
$numWorkerMem.Size = New-Object System.Drawing.Size(68, 25)
$numWorkerMem.Minimum = 384
$numWorkerMem.Maximum = 2048
$numWorkerMem.Increment = 128
$numWorkerMem.Value = 768
$numWorkerMem.BackColor = $cInput
$numWorkerMem.ForeColor = $cText
$pnlConfig.Controls.Add($numWorkerMem)

$btnSaveCfg = New-HudButton "保存当前配置" 374 76 114 58 ([System.Drawing.Color]::FromArgb(20, 56, 86)) $cCyan $cCyan
$pnlConfig.Controls.Add($btnSaveCfg)

$chkSharedWallet = New-Object System.Windows.Forms.CheckBox
$chkSharedWallet.Text = "团队共享资金池 (勾选后共用星币)"
$chkSharedWallet.Location = New-Object System.Drawing.Point(16, 149)
$chkSharedWallet.Size = New-Object System.Drawing.Size(242, 24)
$chkSharedWallet.ForeColor = $cText
$pnlConfig.Controls.Add($chkSharedWallet)

$chkUnlockGates = New-Object System.Windows.Forms.CheckBox
$chkUnlockGates.Text = "全图星门默认解锁"
$chkUnlockGates.Location = New-Object System.Drawing.Point(272, 149)
$chkUnlockGates.Size = New-Object System.Drawing.Size(180, 24)
$chkUnlockGates.ForeColor = $cText
$pnlConfig.Controls.Add($chkUnlockGates)

$chkAttackNeutral = New-Object System.Windows.Forms.CheckBox
$chkAttackNeutral.Text = "允许强攻中立/友好 NPC 舰队 (开服后亦可随时切换)"
$chkAttackNeutral.Location = New-Object System.Drawing.Point(16, 180)
$chkAttackNeutral.Size = New-Object System.Drawing.Size(460, 24)
$chkAttackNeutral.ForeColor = $cAmber
$chkAttackNeutral.Checked = $true
$pnlConfig.Controls.Add($chkAttackNeutral)

$pnlShare = New-HudPanel 528 184 482 222 $cMint
$form.Controls.Add($pnlShare)
$pnlShare.Controls.Add((New-HudLabel "4. 发给队友的连接信息（队友在 F10 点粘贴即可）" 14 10 454 22 $cMint $fontBold))

$pnlShare.Controls.Add((New-HudLabel "对外地址:" 14 43 74 22 $cText $fontMain))
$cmbPublicHost = New-Object System.Windows.Forms.ComboBox
$cmbPublicHost.Location = New-Object System.Drawing.Point(90, 40)
$cmbPublicHost.Size = New-Object System.Drawing.Size(376, 26)
$cmbPublicHost.DropDownStyle = [System.Windows.Forms.ComboBoxStyle]::DropDown
$cmbPublicHost.BackColor = $cInput
$cmbPublicHost.ForeColor = $cText
$cmbPublicHost.Font = $fontMain
$pnlShare.Controls.Add($cmbPublicHost)

$pnlShare.Controls.Add((New-HudLabel "可选虚拟局域网 IP (Tailscale/蒲公英)，或手输穿透域名/公网 IP" 90 68 386 18 $cMuted $fontSmall))

$pnlShare.Controls.Add((New-HudLabel "TLS 指纹:" 14 93 74 22 $cText $fontMain))
$txtSha256 = New-HudTextBox "" 90 91 376 24 $true
$txtSha256.Font = $fontMono
$txtSha256.ForeColor = $cAmber
$pnlShare.Controls.Add($txtSha256)

$pnlShare.Controls.Add((New-HudLabel "连接串预览:" 14 126 84 22 $cText $fontMain))
$txtShareString = New-HudTextBox "" 100 124 366 24 $true
$txtShareString.Font = $fontMono
$txtShareString.ForeColor = $cMint
$pnlShare.Controls.Add($txtShareString)

$btnCopyShare = New-HudButton "一键复制 IP:端口#指纹（发给队友 F10 粘贴）" 14 162 332 42 ([System.Drawing.Color]::FromArgb(17, 94, 70)) $cMint $cMint
$pnlShare.Controls.Add($btnCopyShare)

$btnCopyShaOnly = New-HudButton "仅复制指纹" 356 162 110 42 ([System.Drawing.Color]::FromArgb(20, 44, 68)) $cText $cBorder
$pnlShare.Controls.Add($btnCopyShaOnly)

$pnlCtrl = New-HudPanel 14 414 996 92 $cBorder
$form.Controls.Add($pnlCtrl)

$btnStart = New-HudButton "▶ 一键启动服务端" 14 10 176 38 ([System.Drawing.Color]::FromArgb(16, 102, 68)) ([System.Drawing.Color]::White) $cMint
$pnlCtrl.Controls.Add($btnStart)

$btnStop = New-HudButton "■ 安全存盘并停服" 200 10 166 38 ([System.Drawing.Color]::FromArgb(118, 66, 14)) ([System.Drawing.Color]::White) $cAmber
$btnStop.Enabled = $false
$pnlCtrl.Controls.Add($btnStop)

$btnKill = New-HudButton "强制终止" 376 10 92 38 ([System.Drawing.Color]::FromArgb(105, 28, 34)) $cRed $cRed
$btnKill.Enabled = $false
$pnlCtrl.Controls.Add($btnKill)

$lblRunTip = New-HudLabel "请先确认「游戏安装目录」与「联机战役存档」，再点击左侧启动服务端（仅需放行或穿透单个 TCP 端口）。" 480 10 504 38 $cMuted $fontMain
$lblRunTip.TextAlign = [System.Drawing.ContentAlignment]::MiddleLeft
$pnlCtrl.Controls.Add($lblRunTip)

$pnlCtrl.Controls.Add((New-HudLabel "运行中快捷管理：" 14 57 124 22 $cCyan $fontBold))
$btnQuickSave    = New-HudButton "立即存盘" 140 54 96 28 ([System.Drawing.Color]::FromArgb(18, 46, 72)) $cText $cBorder
$btnQuickPlayers = New-HudButton "在线玩家" 244 54 96 28 ([System.Drawing.Color]::FromArgb(18, 46, 72)) $cText $cBorder
$btnQuickBattles = New-HudButton "活跃战局" 348 54 96 28 ([System.Drawing.Color]::FromArgb(18, 46, 72)) $cText $cBorder
$btnQuickBounty  = New-HudButton "刷新悬赏" 452 54 96 28 ([System.Drawing.Color]::FromArgb(18, 46, 72)) $cText $cBorder
$btnQuickGates   = New-HudButton "解锁全星门" 556 54 106 28 ([System.Drawing.Color]::FromArgb(18, 46, 72)) $cText $cBorder
$btnQuickAtkOn   = New-HudButton "强攻中立:开" 670 54 106 28 ([System.Drawing.Color]::FromArgb(56, 44, 16)) $cAmber $cAmber
$btnQuickAtkOff  = New-HudButton "强攻中立:关" 784 54 106 28 ([System.Drawing.Color]::FromArgb(44, 30, 30)) $cMuted $cBorder
$btnClearLog     = New-HudButton "清空日志" 898 54 84 28 ([System.Drawing.Color]::FromArgb(20, 32, 48)) $cMuted $cBorder

$quickRunButtons = @($btnQuickSave, $btnQuickPlayers, $btnQuickBattles, $btnQuickBounty, $btnQuickGates, $btnQuickAtkOn, $btnQuickAtkOff)
foreach ($qb in $quickRunButtons) {
    $qb.Enabled = $false
    $pnlCtrl.Controls.Add($qb)
}
$pnlCtrl.Controls.Add($btnClearLog)

$pnlLog = New-HudPanel 14 514 996 202 $cBorder
$form.Controls.Add($pnlLog)

$txtLog = New-Object System.Windows.Forms.TextBox
$txtLog.Location = New-Object System.Drawing.Point(10, 10)
$txtLog.Size = New-Object System.Drawing.Size(976, 146)
$txtLog.Multiline = $true
$txtLog.ScrollBars = [System.Windows.Forms.ScrollBars]::Vertical
$txtLog.ReadOnly = $true
$txtLog.BackColor = $cLogBg
$txtLog.ForeColor = [System.Drawing.Color]::FromArgb(196, 232, 255)
$txtLog.BorderStyle = [System.Windows.Forms.BorderStyle]::FixedSingle
$txtLog.Font = $fontMono
$pnlLog.Controls.Add($txtLog)

$pnlLog.Controls.Add((New-HudLabel "控制台命令:" 12 167 90 22 $cCyan $fontBold))
$txtCmd = New-HudTextBox "" 104 164 764 25 $false
$txtCmd.Font = $fontMono
$pnlLog.Controls.Add($txtCmd)
$btnSendCmd = New-HudButton "发送命令" 878 163 108 27 ([System.Drawing.Color]::FromArgb(20, 56, 86)) $cCyan $cCyan
$btnSendCmd.Enabled = $false
$pnlLog.Controls.Add($btnSendCmd)

function Append-Log([string]$line) {
    if ($null -eq $line) { return }
    $lines = $txtLog.Lines
    if ($lines.Length -gt $script:MaxLogLines) {
        $keep = $lines[($lines.Length - 420)..($lines.Length - 1)]
        $txtLog.Lines = $keep
    }
    $txtLog.AppendText($line + [Environment]::NewLine)
}

function Set-PhaseUi([string]$newPhase) {
    $script:Phase = $newPhase
    $isIdle = ($newPhase -eq 'IDLE')
    $isReady = ($newPhase -eq 'READY')
    $btnStart.Enabled = $isIdle
    $btnStop.Enabled = ($newPhase -eq 'RUNNING' -or $newPhase -eq 'READY')
    $btnKill.Enabled = (-not $isIdle)
    $btnSendCmd.Enabled = ($newPhase -eq 'RUNNING' -or $newPhase -eq 'READY' -or $newPhase -eq 'STOPPING')
    $txtGameDir.ReadOnly = (-not $isIdle)
    $btnBrowseGame.Enabled = $isIdle
    $btnImportSave.Enabled = $isIdle
    $cmbSave.Enabled = $isIdle
    foreach ($qb in $quickRunButtons) { $qb.Enabled = $isReady }

    switch ($newPhase) {
        'IDLE' {
            $lblStatusBadge.Text = "● 服务端未运行"
            $lblStatusBadge.BackColor = [System.Drawing.Color]::FromArgb(26, 38, 56)
            $lblStatusBadge.ForeColor = $cMuted
            $lblRunTip.Text = "请先确认「游戏安装目录」与「联机战役存档」，再点击左侧启动服务端（仅需放行单个 TCP 端口）。"
            $lblRunTip.ForeColor = $cMuted
        }
        'PREPARING' {
            $lblStatusBadge.Text = "● 准备游戏核心..."
            $lblStatusBadge.BackColor = [System.Drawing.Color]::FromArgb(20, 52, 82)
            $lblStatusBadge.ForeColor = $cCyan
            $lblRunTip.Text = "正在从游戏目录同步 starsector-core 到隔离运行区，首次可能需 10~30 秒..."
            $lblRunTip.ForeColor = $cCyan
        }
        'RUNNING' {
            $lblStatusBadge.Text = "● 正在加载引擎..."
            $lblStatusBadge.BackColor = [System.Drawing.Color]::FromArgb(62, 46, 16)
            $lblStatusBadge.ForeColor = $cAmber
            $lblRunTip.Text = "正在启动无头引擎与加载战役存档，看到 READY 后队友即可连接。"
            $lblRunTip.ForeColor = $cAmber
        }
        'READY' {
            $lblStatusBadge.Text = "● 运行中 (READY)"
            $lblStatusBadge.BackColor = [System.Drawing.Color]::FromArgb(14, 66, 48)
            $lblStatusBadge.ForeColor = $cMint
            $lblRunTip.Text = "开服成功！点击右上角「一键复制 IP:端口#指纹」发给队友粘贴进 F10 即可入服。"
            $lblRunTip.ForeColor = $cMint
        }
        'STOPPING' {
            $lblStatusBadge.Text = "● 正在存盘关闭..."
            $lblStatusBadge.BackColor = [System.Drawing.Color]::FromArgb(84, 42, 16)
            $lblStatusBadge.ForeColor = $cAmber
            $lblRunTip.Text = "已发送 stop 指令，正在等待战役存盘并安全关闭，请勿直接强杀..."
            $lblRunTip.ForeColor = $cAmber
        }
    }
}

function Get-HostValue {
    $raw = $cmbPublicHost.Text.Trim()
    if ([string]::IsNullOrEmpty($raw)) { return "127.0.0.1" }
    $sp = $raw.IndexOf(' ')
    if ($sp -gt 0) { return $raw.Substring(0, $sp).Trim() }
    return $raw
}

function Update-SharePreview {
    $hostVal = Get-HostValue
    $portVal = [int]$numPort.Value
    $fp = $script:CachedFingerprint.Trim()
    if ([string]::IsNullOrEmpty($fp)) {
        $txtSha256.Text = "（首次点击启动服务端后将自动生成并显示 64 位指纹）"
        $txtSha256.ForeColor = $cMuted
        $txtShareString.Text = "${hostVal}:${portVal}"
    } else {
        $txtSha256.Text = $fp
        $txtSha256.ForeColor = $cAmber
        $txtShareString.Text = "${hostVal}:${portVal}#${fp}"
    }
}

function Refresh-DataDirAndSaves([string]$selectSaveName) {
    $gameDir = $txtGameDir.Text.Trim().Trim('"')
    $info = Resolve-DataDir $gameDir
    $script:CurrentDataDir = $info.DataDir
    $savesDir = Join-Path $info.DataDir 'saves'
    if ($info.IsInsideGame) {
        $lblDataDirHint.Text = "注意：检测到 ss-server 放在游戏目录内，为避免冲突，联机存档实际读取目录为：$savesDir"
        $lblDataDirHint.ForeColor = $cAmber
    } else {
        $lblDataDirHint.Text = "当前联机数据/存档目录：$savesDir（把纯原版存档放进此目录或点右侧「从本机游戏导入存档」）"
        $lblDataDirHint.ForeColor = $cMuted
    }

    $currentText = $selectSaveName
    if ([string]::IsNullOrEmpty($currentText) -and $cmbSave.SelectedItem) {
        $currentText = [string]$cmbSave.SelectedItem.Tag
    }
    $cmbSave.Items.Clear()
    $cmbSave.Items.Add([PSCustomObject]@{ Display = "（暂不自动加载存档 / 启动后再手动加载）"; Tag = "" }) | Out-Null
    $cmbSave.DisplayMember = "Display"
    $saves = Get-CampaignSaveList $savesDir
    $selIdx = 0
    foreach ($s in $saves) {
        $idx = $cmbSave.Items.Add([PSCustomObject]@{ Display = "$($s.Name)  [$($s.Modified)]"; Tag = $s.Name })
        if ($s.Name -eq $currentText) { $selIdx = $idx }
    }
    if (-not [string]::IsNullOrEmpty($currentText) -and $selIdx -eq 0) {
        $selIdx = $cmbSave.Items.Add([PSCustomObject]@{ Display = "$currentText  (配置记录 - 未在 saves 目录找到)"; Tag = $currentText })
    }
    $cmbSave.SelectedIndex = $selIdx
}

function Load-ConfigIntoUi {
    $state = Read-ServerProperties
    $m = $state.Map
    $portVal = 25565
    [void][int]::TryParse($m['server-port'], [ref]$portVal)
    $numPort.Value = [Math]::Max(1, [Math]::Min(65535, $portVal))

    $maxP = 8
    [void][int]::TryParse($m['max-players'], [ref]$maxP)
    $numMaxPlayers.Value = [Math]::Max(1, [Math]::Min(127, $maxP))

    $txtToken.Text = [string]$m['access-token']

    $cred = 50000
    [void][decimal]::TryParse($m['campaign-starting-credits'], [ref]$cred)
    $numCredits.Value = [Math]::Max(0, [Math]::Min(100000000, $cred))

    $autoM = 10
    [void][int]::TryParse($m['campaign-autosave-minutes'], [ref]$autoM)
    $numAutosave.Value = [Math]::Max(0, [Math]::Min(1440, $autoM))

    $wk = 2
    [void][int]::TryParse($m['campaign-max-battle-workers'], [ref]$wk)
    $numWorkers.Value = [Math]::Max(0, [Math]::Min(8, $wk))

    $wkMem = 768
    [void][int]::TryParse($m['campaign-worker-memory-mb'], [ref]$wkMem)
    $numWorkerMem.Value = [Math]::Max(384, [Math]::Min(2048, $wkMem))

    $chkSharedWallet.Checked = ($m['campaign-shared-wallet'] -ieq 'true')
    $chkUnlockGates.Checked = ($m['campaign-unlock-all-gates'] -ieq 'true')
    $chkAttackNeutral.Checked = ($m['campaign-allow-attack-neutral'] -ine 'false')

    Refresh-DataDirAndSaves ([string]$m['campaign-save'])
}

function Save-UiToConfig([bool]$logConfirm = $true) {
    $state = Read-ServerProperties
    $m = $state.Map
    $m['server-port'] = [string]([int]$numPort.Value)
    $m['max-players'] = [string]([int]$numMaxPlayers.Value)
    $m['access-token'] = $txtToken.Text.Trim()
    $m['campaign-starting-credits'] = [string]([int]$numCredits.Value)
    $m['campaign-autosave-minutes'] = [string]([int]$numAutosave.Value)
    $m['campaign-max-battle-workers'] = [string]([int]$numWorkers.Value)
    $m['campaign-worker-memory-mb'] = [string]([int]$numWorkerMem.Value)
    $m['campaign-shared-wallet'] = if ($chkSharedWallet.Checked) { 'true' } else { 'false' }
    $m['campaign-unlock-all-gates'] = if ($chkUnlockGates.Checked) { 'true' } else { 'false' }
    $m['campaign-allow-attack-neutral'] = if ($chkAttackNeutral.Checked) { 'true' } else { 'false' }
    $selSave = ""
    if ($cmbSave.SelectedItem -and $cmbSave.SelectedItem.Tag) {
        $selSave = [string]$cmbSave.SelectedItem.Tag
    }
    $m['campaign-save'] = $selSave
    Write-ServerProperties $state
    Update-SharePreview
    if ($logConfirm) {
        Append-Log "[开服助手] 配置已保存到 server.properties（端口 $($m['server-port'])，存档：$(if ($selSave) { $selSave } else { '未指定' })）"
    }
}

function Show-ImportSaveDialog([string]$gameDir, [string]$targetSavesDir) {
    $srcSaves = Join-Path $gameDir 'saves'
    $list = Get-CampaignSaveList $srcSaves
    if ($list.Count -eq 0) {
        [System.Windows.Forms.MessageBox]::Show("在游戏目录的 saves 文件夹中未找到任何包含 campaign.xml 的存档：`n$srcSaves", "未找到本机存档", [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Information) | Out-Null
        return
    }
    $dlg = New-Object System.Windows.Forms.Form
    $dlg.Text = "从本机 Starsector\saves 导入联机存档"
    $dlg.ClientSize = New-Object System.Drawing.Size(520, 340)
    $dlg.AutoScaleMode = [System.Windows.Forms.AutoScaleMode]::None
    $dlg.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::FixedDialog
    $dlg.MaximizeBox = $false
    $dlg.MinimizeBox = $false
    $dlg.StartPosition = [System.Windows.Forms.FormStartPosition]::CenterParent
    $dlg.BackColor = $cBg
    $dlg.ForeColor = $cText
    $dlg.Font = $fontMain

    $dlg.Controls.Add((New-HudLabel "请选择要复制进服务端 saves 目录的纯原版战役存档：" 14 12 490 22 $cCyan $fontBold))
    $lb = New-Object System.Windows.Forms.ListBox
    $lb.Location = New-Object System.Drawing.Point(14, 40)
    $lb.Size = New-Object System.Drawing.Size(492, 232)
    $lb.BackColor = $cInput
    $lb.ForeColor = $cText
    $lb.BorderStyle = [System.Windows.Forms.BorderStyle]::FixedSingle
    $lb.Font = $fontMain
    $lb.DisplayMember = "Display"
    foreach ($it in $list) {
        $lb.Items.Add([PSCustomObject]@{ Display = "$($it.Name)    (修改时间: $($it.Modified))"; Name = $it.Name; FullPath = $it.FullPath }) | Out-Null
    }
    $lb.SelectedIndex = 0
    $dlg.Controls.Add($lb)

    $btnOk = New-HudButton "导入并设为开服存档" 240 286 168 36 ([System.Drawing.Color]::FromArgb(16, 102, 68)) ([System.Drawing.Color]::White) $cMint
    $btnCancel = New-HudButton "取消" 418 286 88 36 ([System.Drawing.Color]::FromArgb(26, 38, 56)) $cText $cBorder
    $btnOk.Add_Click({ $dlg.DialogResult = [System.Windows.Forms.DialogResult]::OK; $dlg.Close() })
    $btnCancel.Add_Click({ $dlg.DialogResult = [System.Windows.Forms.DialogResult]::Cancel; $dlg.Close() })
    $dlg.Controls.Add($btnOk)
    $dlg.Controls.Add($btnCancel)

    if ($dlg.ShowDialog($form) -eq [System.Windows.Forms.DialogResult]::OK -and $lb.SelectedItem) {
        $chosen = $lb.SelectedItem
        New-Item -ItemType Directory -Force -Path $targetSavesDir | Out-Null
        $dst = Join-Path $targetSavesDir $chosen.Name
        if (Test-Path -LiteralPath $dst) {
            $ans = [System.Windows.Forms.MessageBox]::Show("服务端目录中已存在同名存档「$($chosen.Name)」，是否覆盖？", "确认覆盖", [System.Windows.Forms.MessageBoxButtons]::YesNo, [System.Windows.Forms.MessageBoxIcon]::Question)
            if ($ans -ne [System.Windows.Forms.DialogResult]::Yes) { return }
            Remove-Item -LiteralPath $dst -Recurse -Force
        }
        Copy-Item -LiteralPath $chosen.FullPath -Destination $dst -Recurse -Force
        Refresh-DataDirAndSaves $chosen.Name
        Save-UiToConfig $false
        Append-Log "[开服助手] 已从本机导入存档「$($chosen.Name)」并设为默认启动存档。"
    }
    $dlg.Dispose()
}

function Launch-ServerJava {
    $gameDir = $txtGameDir.Text.Trim().Trim('"').TrimEnd('\')
    $dataDir = $script:CurrentDataDir
    $javaExe = Join-Path $gameDir 'jre\bin\java.exe'
    $coreDir = Join-Path $gameDir 'starsector-core'
    $workCore = Join-Path $dataDir 'runtime\starsector-core'
    foreach ($sub in @('logs', 'mods', 'saves', 'screenshots')) {
        New-Item -ItemType Directory -Force -Path (Join-Path $dataDir $sub) | Out-Null
    }
    $cpParts = @(
        (Join-Path $script:SrvDir 'ss-server.jar'),
        (Join-Path $script:SrvDir 'lwjgl-headless.jar'),
        (Join-Path $coreDir 'janino.jar'),
        (Join-Path $coreDir 'commons-compiler.jar'),
        (Join-Path $coreDir 'commons-compiler-jdk.jar'),
        (Join-Path $coreDir 'starfarer.api.jar'),
        (Join-Path $coreDir 'starfarer_obf.jar'),
        (Join-Path $coreDir 'jogg-0.0.7.jar'),
        (Join-Path $coreDir 'jorbis-0.0.15.jar'),
        (Join-Path $coreDir 'json.jar'),
        (Join-Path $coreDir 'jinput.jar'),
        (Join-Path $coreDir 'log4j-1.2.9.jar'),
        (Join-Path $coreDir 'lwjgl_util.jar'),
        (Join-Path $coreDir 'fs.sound_obf.jar'),
        (Join-Path $coreDir 'fs.common_obf.jar'),
        (Join-Path $coreDir 'xstream-1.4.10.jar'),
        (Join-Path $coreDir 'txw2-3.0.2.jar'),
        (Join-Path $coreDir 'jaxb-api-2.4.0-b180830.0359.jar'),
        (Join-Path $coreDir 'webp-imageio-0.1.6.jar')
    )
    $cp = $cpParts -join ';'
    $jvmArgs = @(
        '-noverify',
        '-XX:+UnlockDiagnosticVMOptions',
        '-XX:-BytecodeVerificationLocal',
        '-XX:-BytecodeVerificationRemote',
        '-Xmx2048m', '-Xms512m',
        '-Djava.library.path=native\windows',
        '-Djava.util.Arrays.useLegacyMergeSort=true',
        '--enable-preview',
        '--add-opens=java.base/sun.nio.ch=ALL-UNNAMED',
        '--add-opens=java.base/java.nio=ALL-UNNAMED',
        '--add-opens=java.base/java.util=ALL-UNNAMED',
        '--add-opens=java.base/java.util.concurrent=ALL-UNNAMED',
        '--add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED',
        '--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED',
        '--add-opens=java.base/java.lang.reflect=ALL-UNNAMED',
        '--add-opens=java.base/java.lang.ref=ALL-UNNAMED',
        '--add-opens=java.base/java.text=ALL-UNNAMED',
        '--add-opens=java.desktop/java.awt.font=ALL-UNNAMED',
        '--add-opens=java.desktop/java.awt=ALL-UNNAMED',
        '--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED',
        '--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED',
        '--add-exports=java.base/sun.nio.ch=ALL-UNNAMED',
        ('-Dss.server.config=' + (Quote-Arg $script:PropFile)),
        ('-Dcom.fs.starfarer.settings.paths.logs=' + (Quote-Arg (Join-Path $dataDir 'logs'))),
        ('-Dcom.fs.starfarer.settings.paths.saves=' + (Quote-Arg (Join-Path $dataDir 'saves'))),
        ('-Dcom.fs.starfarer.settings.paths.screenshots=' + (Quote-Arg (Join-Path $dataDir 'screenshots'))),
        ('-Dcom.fs.starfarer.settings.paths.mods=' + (Quote-Arg (Join-Path $dataDir 'mods'))),
        '-cp', (Quote-Arg $cp),
        'ssmp.server.SsServerMain'
    )
    Set-PhaseUi 'RUNNING'
    Append-Log "[开服助手] 正在启动 ss-server 无头服务端..."
    [void]$script:Runner.StartProcess($javaExe, ($jvmArgs -join ' '), $workCore)
}

$btnBrowseGame.Add_Click({
    $fbd = New-Object System.Windows.Forms.FolderBrowserDialog
    $fbd.Description = "请选择《远行星号》Starsector 0.98a-RC8 安装根目录（包含 starsector-core 和 jre 的文件夹）"
    if (Test-Path -LiteralPath $txtGameDir.Text.Trim() -PathType Container) {
        $fbd.SelectedPath = $txtGameDir.Text.Trim()
    }
    if ($fbd.ShowDialog($form) -eq [System.Windows.Forms.DialogResult]::OK) {
        $chosen = $fbd.SelectedPath.TrimEnd('\')
        $txtGameDir.Text = $chosen
        if (Test-StarsectorDir $chosen) {
            Save-GameDirRecord $chosen
            Refresh-DataDirAndSaves ""
            if ([string]::IsNullOrEmpty($script:CachedFingerprint)) {
                $script:CachedFingerprint = Read-LocalFingerprint $chosen
                Update-SharePreview
            }
            Append-Log "[开服助手] 已选定游戏目录并校验通过：$chosen"
        } else {
            [System.Windows.Forms.MessageBox]::Show("所选目录缺少 starsector-core\starfarer_obf.jar 或 jre\bin\java.exe，请重新选择 Starsector 安装根目录。", "路径无效", [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Warning) | Out-Null
        }
    }
    $fbd.Dispose()
})

$btnCheckGame.Add_Click({
    $gd = $txtGameDir.Text.Trim().Trim('"').TrimEnd('\')
    if (Test-StarsectorDir $gd) {
        $txtGameDir.Text = $gd
        Save-GameDirRecord $gd
        Refresh-DataDirAndSaves ""
        Append-Log "[开服助手] 游戏目录校验通过：$gd"
    } else {
        [System.Windows.Forms.MessageBox]::Show("当前路径下未找到 starsector-core\starfarer_obf.jar 或 jre\bin\java.exe，请点击「浏览选择...」指定正确游戏目录。", "路径校验未通过", [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Warning) | Out-Null
    }
})

$btnRefreshSaves.Add_Click({
    Refresh-DataDirAndSaves ""
    Append-Log "[开服助手] 已刷新存档列表。"
})

$btnImportSave.Add_Click({
    $gd = $txtGameDir.Text.Trim().Trim('"').TrimEnd('\')
    if (-not (Test-StarsectorDir $gd)) {
        [System.Windows.Forms.MessageBox]::Show("请先选择有效的游戏安装目录。", "提示", [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Warning) | Out-Null
        return
    }
    Show-ImportSaveDialog $gd (Join-Path $script:CurrentDataDir 'saves')
})

$btnOpenSavesDir.Add_Click({
    $savesDir = Join-Path $script:CurrentDataDir 'saves'
    New-Item -ItemType Directory -Force -Path $savesDir | Out-Null
    Start-Process explorer.exe $savesDir
})

$btnSaveCfg.Add_Click({ Save-UiToConfig $true })

$numPort.Add_ValueChanged({ Update-SharePreview })
$cmbPublicHost.Add_TextChanged({ Update-SharePreview })
$cmbPublicHost.Add_SelectedIndexChanged({ Update-SharePreview })

$btnCopyShare.Add_Click({
    Update-SharePreview
    $s = $txtShareString.Text.Trim()
    if (-not [string]::IsNullOrEmpty($s)) {
        [System.Windows.Forms.Clipboard]::SetText($s)
        Append-Log "[开服助手] 已复制完整连接串（发给队友在游戏主菜单 F10 点击 PASTE 一键粘贴）：$s"
    }
})

$btnCopyShaOnly.Add_Click({
    $fp = $script:CachedFingerprint.Trim()
    if ([string]::IsNullOrEmpty($fp)) {
        [System.Windows.Forms.MessageBox]::Show("当前本机尚未生成 TLS 指纹，请先点击「一键启动服务端」让服务端自动生成一次。", "尚未生成指纹", [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Information) | Out-Null
        return
    }
    [System.Windows.Forms.Clipboard]::SetText($fp)
    Append-Log "[开服助手] 已复制 64 位 TLS 指纹：$fp"
})

$btnStart.Add_Click({
    $gd = $txtGameDir.Text.Trim().Trim('"').TrimEnd('\')
    if (-not (Test-StarsectorDir $gd)) {
        [System.Windows.Forms.MessageBox]::Show("游戏安装目录无效！请先点击上方「浏览选择...」指定 Starsector 根目录。", "无法启动", [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Warning) | Out-Null
        return
    }
    Save-GameDirRecord $gd
    Refresh-DataDirAndSaves ""
    Save-UiToConfig $true
    $selSave = if ($cmbSave.SelectedItem -and $cmbSave.SelectedItem.Tag) { [string]$cmbSave.SelectedItem.Tag } else { "" }
    if ([string]::IsNullOrEmpty($selSave)) {
        $ans = [System.Windows.Forms.MessageBox]::Show("当前尚未选择「联机战役存档」，服务端启动后将停留在空大厅等待控制台执行 campaign load。确定继续启动吗？", "未选战役存档", [System.Windows.Forms.MessageBoxButtons]::YesNo, [System.Windows.Forms.MessageBoxIcon]::Question)
        if ($ans -ne [System.Windows.Forms.DialogResult]::Yes) { return }
    }
    $prepPs1 = Join-Path $script:SrvDir 'prepare-core.ps1'
    $workCore = Join-Path $script:CurrentDataDir 'runtime\starsector-core'
    if (Test-Path -LiteralPath $prepPs1 -PathType Leaf) {
        Set-PhaseUi 'PREPARING'
        Append-Log "[开服助手] 正在校验并同步 starsector-core 核心资源..."
        $prepArgs = "-NoProfile -ExecutionPolicy Bypass -File " + (Quote-Arg $prepPs1) + " -GameDir " + (Quote-Arg $gd) + " -WorkingCore " + (Quote-Arg $workCore)
        [void]$script:Runner.StartProcess("powershell.exe", $prepArgs, $script:SrvDir)
    } else {
        Launch-ServerJava
    }
})

$btnStop.Add_Click({
    if ($script:Phase -eq 'RUNNING' -or $script:Phase -eq 'READY') {
        Set-PhaseUi 'STOPPING'
        $script:StopDeadline = [DateTime]::UtcNow.AddSeconds(20)
        Append-Log "[开服助手] 正在向服务端发送 stop 指令（触发安全存盘并停服）..."
        [void]$script:Runner.SendLine("stop")
    }
})

$btnKill.Add_Click({
    $ans = [System.Windows.Forms.MessageBox]::Show("强制终止不会保存尚未存盘的最新战役进度，确定要强行结束吗？", "确认强制终止", [System.Windows.Forms.MessageBoxButtons]::YesNo, [System.Windows.Forms.MessageBoxIcon]::Warning)
    if ($ans -eq [System.Windows.Forms.DialogResult]::Yes) {
        $script:Runner.Kill()
        Append-Log "[开服助手] 已强制终止服务端进程。"
    }
})

$sendConsoleCmd = {
    $cmd = $txtCmd.Text.Trim()
    if ([string]::IsNullOrEmpty($cmd)) { return }
    if ($script:Runner.SendLine($cmd)) {
        Append-Log "> $cmd"
        $txtCmd.Clear()
    }
}
$btnSendCmd.Add_Click($sendConsoleCmd)
$txtCmd.Add_KeyDown({
    param($s, $e)
    if ($e.KeyCode -eq [System.Windows.Forms.Keys]::Enter) {
        $e.SuppressKeyPress = $true
        & $sendConsoleCmd
    }
})

$btnQuickSave.Add_Click({ if ($script:Runner.SendLine("campaign save")) { Append-Log "> campaign save" } })
$btnQuickPlayers.Add_Click({ if ($script:Runner.SendLine("campaign players")) { Append-Log "> campaign players" } })
$btnQuickBattles.Add_Click({ if ($script:Runner.SendLine("campaign battles")) { Append-Log "> campaign battles" } })
$btnQuickBounty.Add_Click({ if ($script:Runner.SendLine("campaign bounties refresh")) { Append-Log "> campaign bounties refresh" } })
$btnQuickGates.Add_Click({ if ($script:Runner.SendLine("campaign unlock-gates")) { Append-Log "> campaign unlock-gates" } })
$btnQuickAtkOn.Add_Click({
    if ($script:Runner.SendLine("campaign attack-neutral on")) {
        $chkAttackNeutral.Checked = $true
        Save-UiToConfig $false
        Append-Log "> campaign attack-neutral on"
    }
})
$btnQuickAtkOff.Add_Click({
    if ($script:Runner.SendLine("campaign attack-neutral off")) {
        $chkAttackNeutral.Checked = $false
        Save-UiToConfig $false
        Append-Log "> campaign attack-neutral off"
    }
})
$btnClearLog.Add_Click({ $txtLog.Clear() })

$timer = New-Object System.Windows.Forms.Timer
$timer.Interval = 100
$timer.Add_Tick({
    $batch = $script:Runner.DrainLines()
    foreach ($ln in $batch) {
        Append-Log $ln
        if ($ln -match '\[ss-server\]\s+serverCertificateSha256=([0-9a-fA-F]{64})') {
            $script:CachedFingerprint = $Matches[1].ToLowerInvariant()
            Update-SharePreview
        } elseif ($ln -match 'TLS SHA-256:\s+([0-9a-fA-F]{64})') {
            $script:CachedFingerprint = $Matches[1].ToLowerInvariant()
            Update-SharePreview
        }
        if ($script:Phase -eq 'RUNNING' -and $ln -match 'Starsector Authoritative Server \(ss-server\) READY!') {
            Set-PhaseUi 'READY'
        }
    }

    if ($script:Phase -eq 'PREPARING' -and -not $script:Runner.IsRunning) {
        $code = $script:Runner.ExitCode
        if ($code -eq 0) {
            Append-Log "[开服助手] 核心资源同步完成。"
            Launch-ServerJava
        } else {
            Append-Log "[开服助手] 核心资源准备失败，退出码：$code"
            Set-PhaseUi 'IDLE'
        }
        return
    }

    if (($script:Phase -eq 'RUNNING' -or $script:Phase -eq 'READY' -or $script:Phase -eq 'STOPPING') -and -not $script:Runner.IsRunning) {
        $code = $script:Runner.ExitCode
        Append-Log "[开服助手] 服务端进程已退出（退出码：$code）。"
        Set-PhaseUi 'IDLE'
        if ($script:ClosePendingAfterStop) {
            $script:ClosePendingAfterStop = $false
            $form.Close()
        }
        return
    }

    if ($script:Phase -eq 'STOPPING' -and $script:Runner.IsRunning -and [DateTime]::UtcNow -gt $script:StopDeadline) {
        Append-Log "[开服助手] 等待优雅关闭超过 20 秒，若卡死可点击「强制终止」。"
        $script:StopDeadline = [DateTime]::MaxValue
    }
})

$form.Add_FormClosing({
    param($s, $e)
    if ($script:Phase -ne 'IDLE' -and $script:Runner.IsRunning) {
        $e.Cancel = $true
        $ans = [System.Windows.Forms.MessageBox]::Show("服务端仍在运行中！直接关闭窗口前将先安全存盘停服，是否立即存盘并关闭？", "确认关闭服务端", [System.Windows.Forms.MessageBoxButtons]::YesNo, [System.Windows.Forms.MessageBoxIcon]::Question)
        if ($ans -eq [System.Windows.Forms.DialogResult]::Yes) {
            $script:ClosePendingAfterStop = $true
            if ($script:Phase -eq 'PREPARING') {
                $script:Runner.Kill()
            } else {
                Set-PhaseUi 'STOPPING'
                $script:StopDeadline = [DateTime]::UtcNow.AddSeconds(20)
                Append-Log "[开服助手] 正在存盘并关闭服务端，完成后窗口将自动退出..."
                [void]$script:Runner.SendLine("stop")
            }
        }
    } else {
        $timer.Stop()
    }
})

$initGameDir = Resolve-InitialGameDir
$txtGameDir.Text = $initGameDir
$ipList = Get-LocalIpCandidates
foreach ($ipObj in $ipList) {
    [void]$cmbPublicHost.Items.Add($ipObj.Display)
}
if ($cmbPublicHost.Items.Count -gt 0) {
    $cmbPublicHost.SelectedIndex = 0
}
$script:CachedFingerprint = Read-LocalFingerprint $initGameDir
Load-ConfigIntoUi
Update-SharePreview
Set-PhaseUi 'IDLE'
Append-Log "[开服助手] 就绪。点击「一键启动服务端」即可后台无黑框运行并在此处实时显示状态与指纹。"

if (-not [string]::IsNullOrWhiteSpace($PreviewOut)) {
    $form.StartPosition = [System.Windows.Forms.FormStartPosition]::Manual
    $form.Location = New-Object System.Drawing.Point(-32000, -32000)
    $form.ShowInTaskbar = $false
    $form.Show()
    [System.Windows.Forms.Application]::DoEvents()
    $form.Refresh()
    $bmp = New-Object System.Drawing.Bitmap($form.Width, $form.Height)
    $form.DrawToBitmap($bmp, (New-Object System.Drawing.Rectangle(0, 0, $form.Width, $form.Height)))
    $previewDir = Split-Path -Parent $PreviewOut
    if (-not [string]::IsNullOrWhiteSpace($previewDir)) {
        New-Item -ItemType Directory -Force -Path $previewDir | Out-Null
    }
    $bmp.Save($PreviewOut, [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    $form.Close()
    $form.Dispose()
    exit 0
}

$timer.Start()
[void][System.Windows.Forms.Application]::Run($form)
$timer.Dispose()
