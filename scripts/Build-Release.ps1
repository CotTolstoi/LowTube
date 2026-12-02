param(
    [ValidateSet('Standard','Full','All')][string]$Mode = 'All',
    [string]$OutputDir = (Join-Path ([IO.Path]::GetTempPath()) 'LowTube-release-out'),
    [switch]$SkipSmoke
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2
if (-not [Environment]::Is64BitProcess -or $PSVersionTable.PSEdition -ne 'Desktop') { throw 'Use 64-bit Windows PowerShell 5.1.' }
# Start-Process from PowerShell 7 can inherit its module search paths.
$env:PSModulePath = (Join-Path $PSHOME 'Modules') + ';' + $env:PSModulePath
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem

$source = Split-Path -Parent $PSScriptRoot
$versionFile = Get-Content -LiteralPath (Join-Path $source 'src\AppVersion.cs') -Raw
$match = [regex]::Match($versionFile, 'public const string Current = "(\d+\.\d+\.\d+)";')
if (-not $match.Success) { throw 'Cannot read AppVersion.Current.' }
$version = $match.Groups[1].Value
$whitelist = @(Get-Content -LiteralPath (Join-Path $PSScriptRoot 'Standalone-Files.txt'))
if ('LowTube.exe' -cnotin $whitelist -or @($whitelist | Sort-Object -Unique).Count -ne $whitelist.Count) {
    throw 'Invalid standalone whitelist.'
}
foreach ($path in $whitelist) {
    if ($path -cnotmatch '^(?:player/)?[A-Za-z0-9_-][A-Za-z0-9_.-]*$') { throw "Invalid standalone path: $path" }
}

$output = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDir)
$standardName = "LowTube-$version-win-x64.zip"
$fullName = "LowTube-$version-win-x64-full.zip"
$publishNames = @()
if ($Mode -ne 'Full') { $publishNames += $standardName }
if ($Mode -ne 'Standard') { $publishNames += $fullName }
$publishNames += @('SHA256SUMS.txt','release-summary.json')
foreach ($name in $publishNames) {
    if (Test-Path -LiteralPath (Join-Path $output $name)) { throw "Output already exists: $name" }
}

$powerShell = Join-Path $env:WINDIR 'System32\WindowsPowerShell\v1.0\powershell.exe'
$vulkanPath = 'tools\mpv\vulkan-1.dll'
$vulkanLicense = 'tools\mpv\vulkan-runtime-docs\VulkanRT-License.txt'
$vulkanHash = 'E1FCFC9489BEEFA6A6D9D11D6C7517F6A2B7F16E0D3FB8F4103BEE0210F314A3'
$temp = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
$scratch = Join-Path $temp ('LowTube-release-' + [Guid]::NewGuid().ToString('N'))

function Invoke-Bounded([string]$Exe, [string]$Arguments, [string]$Directory, [int]$Seconds, [string]$InputLine) {
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = $Exe
    $start.Arguments = $Arguments
    $start.WorkingDirectory = $Directory
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $process = [Diagnostics.Process]::Start($start)
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if ($InputLine) { $process.StandardInput.WriteLine($InputLine) }
        $process.StandardInput.Close()
        if (-not $process.WaitForExit($Seconds * 1000)) {
            & (Join-Path $env:WINDIR 'System32\taskkill.exe') /PID $process.Id /T /F | Out-Null
            throw "Timed out after $Seconds seconds: $([IO.Path]::GetFileName($Exe)) $Arguments"
        }
        if (-not [Threading.Tasks.Task]::WaitAll(@($stdout,$stderr), 5000)) {
            throw "Output streams stayed open after process exit: $Exe"
        }
        if ($process.ExitCode -ne 0) {
            throw "Process exit $($process.ExitCode): $Exe $Arguments$([Environment]::NewLine)$($stdout.Result)$($stderr.Result)"
        }
        if ($Arguments -match ' -File ') {
            Write-Host $stdout.Result.TrimEnd()
            if ($stderr.Result) { Write-Host $stderr.Result.TrimEnd() }
        }
        # Worker protocol frames are stdout-only; yt-dlp writes debug diagnostics to stderr.
        if ($InputLine) { return $stdout.Result.Trim() }
        return ($stdout.Result + $stderr.Result).Trim()
    } finally {
        $process.Dispose()
    }
}

function Require-Leaf([string]$Path) {
    $item = Get-Item -LiteralPath $Path -Force
    if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Expected a regular file: $Path"
    }
}

function Hash([string]$Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash }

function Check-Exe([string]$Directory, [string]$Expected) {
    $exe = Join-Path $Directory 'LowTube.exe'
    Require-Leaf $exe
    if ((Hash $exe) -cne $Expected) { throw 'Packaged LowTube.exe SHA-256 changed.' }
}

function Check-Vulkan([string]$Directory) {
    $dll = Join-Path $Directory $vulkanPath
    $license = Join-Path $Directory $vulkanLicense
    Require-Leaf $dll
    Require-Leaf $license
    if ((Hash $dll) -cne $vulkanHash -or (Get-Item -LiteralPath $license).Length -eq 0) {
        throw 'The pinned LunarG x64 loader and its license are required beside mpv.exe.'
    }
}

function Get-StageFiles([string]$Directory, [string]$Relative, [bool]$IncludeTools) {
    foreach ($item in Get-ChildItem -LiteralPath $Directory -Force) {
        $path = if ($Relative) { "$Relative/$($item.Name)" } else { $item.Name }
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Reparse point in package: $path" }
        if ($IncludeTools -and ($item.Name -match '^(?:download-cache|\.setup-.*|__pycache__|setup-diagnostics\.txt)$' -or
            $item.Extension -in @('.pyc','.pyo','.tmp','.part','.log'))) { continue }
        if ($item.Name -match '^(?:profile|browserprofiles|appdata|session-work|downloads|feeds|cookies|login data|web data|local state|cookies.*\.(?:txt|sqlite.*)|settings\.json|history\.json|resume\.json|watch-queue\.json|downloads\.json|subscriptions\.json|local-playlists\.json|watched\.json|youtube-feeds\.json|channel-cache-v\d+\.json|(?:google|youtube)-session\.bin|saved[-_]session.*|google-token.*|client_secret.*\.json|google-client\.json|startup\.txt|playback-debug.*|\.env(?:\..*)?)$') {
            throw "Private data in release staging: $path"
        }
        if ($item.PSIsContainer) {
            if ($path -cne 'player' -and -not ($IncludeTools -and
                ($path -ceq 'tools' -or $path -cmatch '^tools/(?:mpv|ffmpeg|yt-dlp|js)(?:/|$)'))) {
                throw "Unexpected package directory: $path"
            }
            Get-StageFiles $item.FullName $path $IncludeTools
        } else {
            if ($path -cnotin $whitelist -and -not ($IncludeTools -and
                ($path -ceq 'tools/versions.json' -or $path -cmatch '^tools/(?:mpv|ffmpeg|yt-dlp|js)/'))) {
                throw "Unexpected package file: $path"
            }
            if ($item.Extension -notin @('.exe','.dll','.pyd','.zip','.pdb','.lib','.ico','.png','.jpg','.pdf')) {
                $text = [IO.File]::ReadAllText($item.FullName).Replace([string][char]0, '')
                if ($text -match $profilePattern) { throw "Absolute host profile path in package: $path" }
            }
            $path
        }
    }
}

function New-Archive([string]$Directory, [string]$Zip, [bool]$IncludeTools) {
    $paths = @(Get-StageFiles $Directory '' $IncludeTools | Sort-Object)
    foreach ($required in $whitelist) {
        if ($required -cnotin $paths) { throw "Missing package file: $required" }
    }
    $archive = [IO.Compression.ZipFile]::Open($Zip, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($path in $paths) {
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $archive, (Join-Path $Directory $path), $path, [IO.Compression.CompressionLevel]::Optimal)
        }
    } finally { $archive.Dispose() }
    $archive = [IO.Compression.ZipFile]::OpenRead($Zip)
    try {
        $entries = @($archive.Entries | ForEach-Object FullName)
        if ($entries.Count -ne $paths.Count -or (Compare-Object $paths $entries -CaseSensitive)) {
            throw 'ZIP entries differ from the validated staging inventory.'
        }
        return [pscustomobject]@{ name = [IO.Path]::GetFileName($Zip); entries = $entries.Count; bytes = (Get-Item -LiteralPath $Zip).Length; sha256 = (Hash $Zip) }
    } finally { $archive.Dispose() }
}

function Test-Relocation([string]$Zip, [string]$ExeHash) {
    $directory = Join-Path $scratch 'LowTube Relocation Smoke'
    [IO.Compression.ZipFile]::ExtractToDirectory($Zip, $directory)
    Check-Exe $directory $ExeHash
    Check-Vulkan $directory
    $python = Join-Path $directory 'tools\yt-dlp\python\python.exe'
    $imports = '-I -B -c "import certifi, pathlib, yt_dlp, yt_dlp_ejs; from Cryptodome.Cipher import AES; AES.new(bytes(16), AES.MODE_ECB).encrypt(bytes(16)); p=pathlib.Path(certifi.where()).resolve(); assert p.is_relative_to(pathlib.Path.cwd()) and p.is_file()"'
    [void](Invoke-Bounded $python $imports $directory 30)
    $options = @('--ignore-config','--no-plugin-dirs','--no-js-runtimes','--ffmpeg-location','tools\ffmpeg')
    $hello = @{fast=$options; node=($options + @('--js-runtimes','node:tools\js\node22\node.exe'))} | ConvertTo-Json -Compress
    $greeting = Invoke-Bounded $python '-I -B tools\yt-dlp\worker.py' $directory 30 $hello
    if ($greeting -cne 'ready 1') { throw 'Relocated yt-dlp worker failed to report ready 1 and close at EOF.' }
    $tools = @(
        @{ path='js\node22\node.exe'; arg='--version'; pattern='(?m)^v22\.\d+\.\d+' },
        @{ path='mpv\mpv.exe'; arg='--no-config --version'; pattern='(?m)^mpv ' },
        @{ path='ffmpeg\ffmpeg.exe'; arg='-version'; pattern='(?m)^ffmpeg version ' },
        @{ path='ffmpeg\ffprobe.exe'; arg='-version'; pattern='(?m)^ffprobe version ' }
    )
    $versions = [ordered]@{}
    foreach ($tool in $tools) {
        $result = Invoke-Bounded (Join-Path $directory ('tools\' + $tool.path)) $tool.arg $directory 30
        if ($result -notmatch $tool.pattern) { throw "Unexpected version output: $($tool.path)" }
        $versions[[IO.Path]::GetFileName($tool.path)] = ($result -split '\r?\n')[0]
    }
    Write-Host 'Relocation passed: EXE, Vulkan, Python imports/CA/AES, worker EOF, Node, mpv, FFmpeg and ffprobe.'
    return [pscustomobject]@{ status='Passed'; worker=$greeting; versions=$versions }
}

if ([string]::IsNullOrWhiteSpace($env:USERPROFILE)) { throw 'USERPROFILE is required for the staging privacy scan.' }
$profileParts = $env:USERPROFILE.TrimEnd('\','/') -split '[\\/]'
$profilePattern = ($profileParts | ForEach-Object {
    '(?:' + [regex]::Escape($_) + '|' + [regex]::Escape([Uri]::EscapeDataString($_)) + ')'
}) -join '(?:[\\/]+|\\u00(?:2f|5c)|%2f|%5c)+'
$artifacts = @()
$vulkan = $null
$relocation = [pscustomobject]@{ status='NotApplicable' }
$published = @()
$publishStage = $null
try {
    [void][IO.Directory]::CreateDirectory($scratch)
    $build = Join-Path $scratch 'build'
    $buildSrc = Join-Path $build 'src'
    [void][IO.Directory]::CreateDirectory($buildSrc)
    foreach ($relative in @('Build.ps1','app.manifest')) {
        $path = Join-Path $source $relative
        Require-Leaf $path
        Copy-Item -LiteralPath $path -Destination $build
    }
    foreach ($file in Get-ChildItem -LiteralPath (Join-Path $source 'src') -Filter '*.cs' -File) {
        Require-Leaf $file.FullName
        Copy-Item -LiteralPath $file.FullName -Destination $buildSrc
    }
    [void](Invoke-Bounded $powerShell '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\Build.ps1' $build 90)
    $exe = Join-Path $build 'LowTube.exe'
    $exeHash = Hash $exe
    if ([Diagnostics.FileVersionInfo]::GetVersionInfo($exe).FileVersion -cne ($version + '.0')) {
        throw 'Build file version differs from AppVersion.Current.'
    }

    $standard = Join-Path $scratch 'standard'
    foreach ($relative in $whitelist) {
        $path = if ($relative -ceq 'LowTube.exe') { $exe } else { Join-Path $source $relative }
        Require-Leaf $path
        $destination = Join-Path $standard $relative
        [void][IO.Directory]::CreateDirectory((Split-Path -Parent $destination))
        Copy-Item -LiteralPath $path -Destination $destination
    }
    $standardZip = Join-Path $scratch $standardName
    $standardInfo = New-Archive $standard $standardZip $false
    if ($Mode -ne 'Full') { $artifacts += $standardInfo }
    if ($Mode -ne 'Standard') {
        $full = Join-Path $scratch 'full'
        [IO.Compression.ZipFile]::ExtractToDirectory($standardZip, $full)
        # Force Setup's pinned, publisher-verified app-local Vulkan installer on all hosts.
        [void](Invoke-Bounded $powerShell '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\Setup.ps1 -BundleVulkan' $full 1500)
        Check-Exe $full $exeHash
        Check-Vulkan $full
        $vulkan = [pscustomobject]@{ sha256=$vulkanHash; license=($vulkanLicense -replace '\\','/') }
        $fullZip = Join-Path $scratch $fullName
        $artifacts += New-Archive $full $fullZip $true
        $relocation = if ($SkipSmoke) { [pscustomobject]@{ status='Skipped' } } else { Test-Relocation $fullZip $exeHash }
    }

    $summary = [pscustomobject]@{
        version=$version
        mode=$Mode
        exe=[pscustomobject]@{name='LowTube.exe'; entries=1; bytes=(Get-Item -LiteralPath $exe).Length; sha256=$exeHash}
        archives=$artifacts
        vulkan=$vulkan
        relocation=$relocation
    }
    $artifacts | ForEach-Object { "$($_.sha256)  $($_.name)" } |
        Set-Content -LiteralPath (Join-Path $scratch 'SHA256SUMS.txt') -Encoding ASCII
    $summary | ConvertTo-Json -Depth 6 |
        Set-Content -LiteralPath (Join-Path $scratch 'release-summary.json') -Encoding UTF8

    [void][IO.Directory]::CreateDirectory($output)
    $publishStage = Join-Path $output ('.LowTube-release-' + [Guid]::NewGuid().ToString('N'))
    [void][IO.Directory]::CreateDirectory($publishStage)
    foreach ($name in $publishNames) {
        [IO.File]::Copy((Join-Path $scratch $name), (Join-Path $publishStage $name))
    }
    foreach ($name in $publishNames) {
        $destination = Join-Path $output $name
        [IO.File]::Move((Join-Path $publishStage $name), $destination)
        $published += $destination
    }
    $summary | ConvertTo-Json -Depth 6
} catch {
    foreach ($path in $published) { [IO.File]::Delete($path) }
    throw
} finally {
    if ($publishStage -and [IO.Directory]::Exists($publishStage)) {
        foreach ($name in $publishNames) { [IO.File]::Delete((Join-Path $publishStage $name)) }
        [IO.Directory]::Delete($publishStage)
    }
    if ([IO.Directory]::Exists($scratch) -and (Split-Path -Parent ([IO.Path]::GetFullPath($scratch))) -eq $temp.TrimEnd('\')) {
        [IO.Directory]::Delete($scratch, $true)
    }
}
