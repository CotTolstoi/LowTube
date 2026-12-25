$ErrorActionPreference = 'Stop'
$src = Join-Path (Split-Path -Parent $PSScriptRoot) 'src'
$versionFile = [IO.File]::ReadAllText((Join-Path $src 'AppVersion.cs'))
$match = [regex]::Match($versionFile, 'public const string Current = "(\d+\.\d+\.\d+)";')
if (-not $match.Success) { throw 'Cannot read AppVersion.Current.' }
$version = $match.Groups[1].Value
$pattern = '(?<!\d\.?)' + [regex]::Escape($version) + '(?!\.?\d)'
if ("LowTube/$version" -notmatch $pattern -or "v$version." -notmatch $pattern -or "1$version" -match $pattern -or "$version.7" -match $pattern) {
    throw 'The version check no longer detects the current app version.'
}
$duplicates = @(Get-ChildItem -LiteralPath $src -Filter '*.cs' -File -Recurse |
    Where-Object Name -ne 'AppVersion.cs' |
    Select-String -Pattern $pattern)
if ($duplicates.Count) {
    throw ('Hardcoded app version outside AppVersion.cs: ' + ($duplicates -join ', '))
}
Write-Host "PASS: no duplicated app version $version in src"
