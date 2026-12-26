param([string]$PackageZip)
$ErrorActionPreference = 'Stop'
$setup = Join-Path (Split-Path -Parent $PSScriptRoot) 'Setup.ps1'
$tokens = $null
$errors = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile($setup, [ref]$tokens, [ref]$errors)
if ($errors.Count -gt 0) { throw ($errors | Out-String) }
# Load only these pure local helpers; never run the installer's network/main block.
foreach ($name in @('Asset','FindOne','FfmpegBin','InstallExtractor')) {
    $function = $ast.FindAll({ param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] }, $false) | Where-Object Name -eq $name
    . ([scriptblock]::Create($function.Extent.Text))
}
$tempRoot = Join-Path ([IO.Path]::GetTempPath()) ('lowtube-installer-test-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
function Assert([bool]$ok, [string]$description) {
    if (-not $ok) { throw "FAIL: $description" }
    Write-Host "PASS: $description"
}
try {
    $fixture = Join-Path $tempRoot 'fixture'
    $bin = Join-Path $fixture 'package/bin'
    New-Item -ItemType Directory -Path $bin -Force | Out-Null
    [IO.File]::WriteAllBytes((Join-Path $bin 'ffmpeg.exe'), [byte[]]@())
    $rejected = $false
    try { FfmpegBin $fixture | Out-Null } catch { $rejected = $_.Exception.Message -like '*ffprobe.exe together*' }
    Assert $rejected 'FFmpeg without ffprobe is rejected before installation'
    [IO.File]::WriteAllBytes((Join-Path $bin 'ffprobe.exe'), [byte[]]@())
    Assert ((FfmpegBin $fixture) -eq $bin) 'Nested matching pair is found'
    $extra = Join-Path $fixture 'other'
    New-Item -ItemType Directory -Path $extra | Out-Null
    [IO.File]::WriteAllBytes((Join-Path $extra 'ffmpeg.exe'), [byte[]]@())
    $rejected = $false
    try { FfmpegBin $fixture | Out-Null } catch { $rejected = $_.Exception.Message -like '*found 2*' }
    Assert $rejected 'Ambiguous FFmpeg directories are rejected'
    $release = @{ assets=@(
        @{name='ffmpeg-master-latest-win64-gpl.zip'},
        @{name='ffmpeg-master-latest-win64-gpl-shared.zip'},
        @{name='ffmpeg-master-latest-win64-v3-gpl-shared.zip'}
    ) }
    Assert ((Asset $release '^ffmpeg-master-latest-win64-gpl-shared\.zip$').name -eq 'ffmpeg-master-latest-win64-gpl-shared.zip') 'Correct complete win64 asset selected, not v3'
    # InstallExtractor with a small local ZIP: no download and no component is started.
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $embed = Join-Path $tempRoot 'embed'
    New-Item -ItemType Directory -Path $embed | Out-Null
    [IO.File]::WriteAllText((Join-Path $embed 'python.exe'),'fixture')
    [IO.File]::WriteAllText((Join-Path $embed 'python314._pth'),"python314.zip`r`n")
    $embedZip = Join-Path $tempRoot 'embed.zip'
    [IO.Compression.ZipFile]::CreateFromDirectory($embed,$embedZip)
    function Fetch($asset,[string]$destination) { Copy-Item -LiteralPath $embedZip -Destination $destination }
    function PeMachine([string]$path) { if ([IO.File]::Exists($path)) { return 0x8664 } }
    function WheelMetadata { }
    function WheelPin { }
    function InstallWheel { }
    function CheckComponent { }
    foreach ($name in 'LowTube','LowTube [1.3.2]') {
        $root = Join-Path $tempRoot $name
        $stage = Join-Path $root 'stage'
        [void][IO.Directory]::CreateDirectory($stage)
        [IO.File]::WriteAllText((Join-Path $root 'yt-dlp-worker.py'),'worker')
        $target = Join-Path $stage 'tools\yt-dlp'
        $failure = ''
        try { InstallExtractor $target } catch { $failure = $_.Exception.Message }
        Assert (-not $failure -and [IO.File]::Exists("$target\python\python.exe") -and [IO.File]::ReadAllText("$target\python\python314._pth").Contains('..\packages') -and
            [IO.File]::Exists("$target\worker.py")) "Python is unpacked in the folder '$name' $failure".TrimEnd()
    }
    if ($PackageZip) {
        $extract = Join-Path $tempRoot 'extracted'
        Expand-Archive -LiteralPath $PackageZip -DestinationPath $extract
        $actualBin = FfmpegBin $extract
        $destination = Join-Path $tempRoot 'installed'
        Copy-Item -LiteralPath $actualBin -Destination $destination -Recurse
        Assert (Test-Path -LiteralPath (Join-Path $destination 'ffmpeg.exe') -PathType Leaf) 'Actual ffmpeg.exe copied to final directory'
        Assert (Test-Path -LiteralPath (Join-Path $destination 'ffprobe.exe') -PathType Leaf) 'Actual ffprobe.exe copied to final directory'
        $dlls = @(Get-ChildItem -LiteralPath $actualBin -Filter '*.dll' -File)
        Assert ($dlls.Count -gt 0) 'Shared package has runtime DLLs'
        foreach ($dll in $dlls) {
            $copy = Join-Path $destination $dll.Name
            Assert ((Get-FileHash -LiteralPath $dll.FullName).Hash -eq (Get-FileHash -LiteralPath $copy).Hash) ('DLL preserved: ' + $dll.Name)
        }
    }
} finally {
    Remove-Item -LiteralPath $tempRoot -Recurse -Force
}
