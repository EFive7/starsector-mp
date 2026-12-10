param(
    [Parameter(Mandatory=$true)][string]$GameDir,
    [Parameter(Mandatory=$true)][string]$WorkingCore
)

$ErrorActionPreference = "Stop"
$game = (Resolve-Path -LiteralPath $GameDir).Path.TrimEnd('\')
$src = Join-Path $game 'starsector-core'
$dst = [IO.Path]::GetFullPath($WorkingCore).TrimEnd('\')
if ($dst -eq $game -or $dst.StartsWith($game + '\', [StringComparison]::OrdinalIgnoreCase)) {
    throw "Choose a working directory outside the game installation"
}
if (!(Test-Path -LiteralPath (Join-Path $src 'starfarer.api.jar'))) { throw "Game API jar missing" }
New-Item -ItemType Directory -Force -Path $dst | Out-Null
& robocopy $src $dst '*.jar' '*.json' '*.txt' /R:1 /W:1 /NFL /NDL /NJH /NJS /NP | Out-Null
if ($LASTEXITCODE -ge 8) { throw "Core library copy failed" }
foreach ($asset in @('data','graphics','sounds','native')) {
    & robocopy (Join-Path $src $asset) (Join-Path $dst $asset) /E /R:1 /W:1 /NFL /NDL /NJH /NJS /NP | Out-Null
    if ($LASTEXITCODE -ge 8) { throw "Core asset copy failed for $asset" }
}
exit 0
