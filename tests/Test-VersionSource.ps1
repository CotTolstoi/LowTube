$ErrorActionPreference = 'Stop'
$src = Join-Path (Split-Path -Parent $PSScriptRoot) 'src'
$duplicates = @(Get-ChildItem -LiteralPath $src -Filter '*.cs' -File -Recurse |
    Where-Object Name -ne 'AppVersion.cs' |
    Select-String -Pattern '(?<!\d)0\.12\.\d+')
if ($duplicates.Count) {
    throw ('Hardcoded app version outside AppVersion.cs: ' + ($duplicates -join ', '))
}
Write-Host 'PASS: no duplicated app version in src'
