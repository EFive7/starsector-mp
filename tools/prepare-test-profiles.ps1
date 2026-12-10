param(
    [Parameter(Mandatory=$true)][string]$RunDir,
    [Parameter(Mandatory=$true)][string]$ServerConfig
)

$ErrorActionPreference = 'Stop'

function Write-ProfileJson([string]$Path, $Value) {
    $temp = Join-Path (Split-Path -Parent $Path) ([IO.Path]::GetRandomFileName())
    try {
        [IO.File]::WriteAllText($temp, (ConvertTo-Json -InputObject $Value -Depth 100), [Text.UTF8Encoding]::new($false))
        if ([IO.File]::Exists($Path)) {
            [IO.File]::Replace($temp, $Path, [System.Management.Automation.Language.NullString]::Value)
        } else {
            [IO.File]::Move($temp, $Path)
        }
    } finally {
        if ([IO.File]::Exists($temp)) { [IO.File]::Delete($temp) }
    }
}

$port = 25565
foreach ($line in (Get-Content -LiteralPath $ServerConfig)) {
    if ($line -cmatch '^\s*server-port(?:\s*[=:]\s*|\s+)(.*?)\s*$') {
        $parsed = 0
        if ([int]::TryParse($Matches[1], [ref]$parsed) -and $parsed -ge 1 -and $parsed -le 65535) {
            $port = $parsed
        } else {
            $port = 25565
        }
    }
}
foreach ($pilot in 1, 2) {
    $mods = Join-Path $RunDir "client-p$pilot\mods"
    $enabled = Join-Path $mods 'enabled_mods.json'
    if ([IO.File]::Exists($enabled)) {
        $list = ConvertFrom-Json -InputObject ([IO.File]::ReadAllText($enabled))
        if ($null -eq $list -or $list.enabledMods -isnot [array]) { throw "Invalid enabledMods array in $enabled" }
        if ($list.enabledMods -cnotcontains 'ss_mp_client') {
            $list.enabledMods = @($list.enabledMods) + 'ss_mp_client'
            Write-ProfileJson $enabled $list
        }
    } else {
        Write-ProfileJson $enabled @{ enabledMods = @('ss_mp_client') }
    }
    $config = Join-Path $mods 'ss-mp-client\data\config\ss_mp_client.json'
    if (![IO.File]::Exists($config)) {
        Write-ProfileJson $config ([ordered]@{ serverHost = '127.0.0.1'; serverPort = $port; playerName = "P$pilot" })
    }
}
