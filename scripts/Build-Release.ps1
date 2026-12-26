param(
    [ValidateSet('Standard','Full','All')][string]$Mode = 'All',
    [string]$OutputDir = (Join-Path ([IO.Path]::GetTempPath()) 'LowTube-release-out'),
    [string]$ReuseToolsFrom = '',
    [switch]$IncludeBenchmark,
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
$baseWhitelist = @(Get-Content -LiteralPath (Join-Path $PSScriptRoot 'Standalone-Files.txt'))
if ('LowTube.exe' -cnotin $baseWhitelist -or @($baseWhitelist | Sort-Object -Unique).Count -ne $baseWhitelist.Count) {
    throw 'Invalid standalone whitelist.'
}
foreach ($path in $baseWhitelist) {
    if ($path -cnotmatch '^(?:(?:player|docs)/)?[A-Za-z0-9_-][A-Za-z0-9_.-]*$') { throw "Invalid standalone path: $path" }
}
$whitelist = @($baseWhitelist)
if ($IncludeBenchmark) {
    $whitelist += @('LowTube.Benchmark.exe','LowTube.Benchmark.exe.config','benchmark/sample.lua','benchmark/BENCHMARK.cmd')
}

$output = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDir)
$prefix = if ($IncludeBenchmark) { "LowTube-$version-benchmark-win-x64" } else { "LowTube-$version-win-x64" }
$standardName = "$prefix.zip"
$fullName = "$prefix-full.zip"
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

function Check-Vulkan([string]$Directory, [string]$ExpectedHash = '') {
    $dll = Join-Path $Directory $vulkanPath
    $license = Join-Path $Directory $vulkanLicense
    Require-Leaf $dll
    Require-Leaf $license
    if ((Get-Item -LiteralPath $dll).Length -eq 0 -or (Get-Item -LiteralPath $license).Length -eq 0) {
        throw 'Non-empty vulkan-1.dll and VulkanRT-License.txt are required beside mpv.exe.'
    }
    $actual = Hash $dll
    if ($ExpectedHash -and ($actual -cne $ExpectedHash)) {
        throw "vulkan-1.dll SHA-256 mismatch: expected $ExpectedHash, got $actual."
    }
    return $actual
}

function Copy-ToolsFromSource([string]$SourcePath, [string]$TargetDirectory) {
    $resolved = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($SourcePath)
    if (Test-Path -LiteralPath $resolved -PathType Leaf) {
        if ([IO.Path]::GetExtension($resolved) -ine '.zip') {
            throw "Expected a .zip archive or tools directory for -ReuseToolsFrom: $SourcePath"
        }
        $srcArchive = [IO.Compression.ZipFile]::OpenRead($resolved)
        $extracted = 0
        try {
            foreach ($entry in $srcArchive.Entries) {
                if ($entry.FullName -notlike 'tools/*') { continue }
                if ($entry.FullName.EndsWith('/')) { continue }
                $leaf = [IO.Path]::GetFileName($entry.FullName)
                if ($entry.FullName -match '(?i)(?:^|/)(?:download-cache|\.setup-.*|__pycache__)(?:/|$)|setup-diagnostics\.txt$' -or
                    $leaf -match '(?i)\.(?:pyc|pyo|tmp|part|log)$') { continue }
                $dst = Join-Path $TargetDirectory ($entry.FullName -replace '/', '\')
                [void][IO.Directory]::CreateDirectory((Split-Path -Parent $dst))
                [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $dst, $true)
                $extracted++
            }
        } finally {
            $srcArchive.Dispose()
        }
        if ($extracted -eq 0) { throw "No tools/ entries found in archive: $SourcePath" }
    } elseif (Test-Path -LiteralPath $resolved -PathType Container) {
        $candidate = if (Test-Path -LiteralPath (Join-Path $resolved 'tools\mpv\mpv.exe')) {
            Join-Path $resolved 'tools'
        } else {
            $resolved
        }
        if (-not (Test-Path -LiteralPath (Join-Path $candidate 'mpv\mpv.exe'))) {
            throw "Directory does not contain tools/mpv/mpv.exe: $SourcePath"
        }
        $dstTools = Join-Path $TargetDirectory 'tools'
        $copyTree = {
            param([string]$SrcDir, [string]$DstDir, [scriptblock]$Self)
            [void][IO.Directory]::CreateDirectory($DstDir)
            foreach ($item in Get-ChildItem -LiteralPath $SrcDir -Force) {
                if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Reparse point in tools source: $($item.FullName)" }
                if ($item.Name -match '^(?:download-cache|\.setup-.*|__pycache__|setup-diagnostics\.txt)$' -or
                    $item.Extension -in @('.pyc','.pyo','.tmp','.part','.log')) { continue }
                $dstItem = Join-Path $DstDir $item.Name
                if ($item.PSIsContainer) {
                    & $Self $item.FullName $dstItem $Self
                } else {
                    Copy-Item -LiteralPath $item.FullName -Destination $dstItem -Force
                }
            }
        }
        & $copyTree $candidate $dstTools $copyTree
    } else {
        throw "Path not found for -ReuseToolsFrom: $SourcePath"
    }
    foreach ($reqTool in @('tools\mpv\mpv.exe','tools\ffmpeg\ffmpeg.exe','tools\yt-dlp\python\python.exe','tools\js\node22\node.exe')) {
        Require-Leaf (Join-Path $TargetDirectory $reqTool)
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
            $allowedDir = ($path -ceq 'player') -or
                ($path -ceq 'docs') -or
                ($IncludeBenchmark -and $path -ceq 'benchmark') -or
                ($IncludeTools -and ($path -ceq 'tools' -or $path -cmatch '^tools/(?:mpv|ffmpeg|yt-dlp|js)(?:/|$)'))
            if (-not $allowedDir) { throw "Unexpected package directory: $path" }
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

function Test-ZipIntegrity([string]$Zip, [bool]$IncludeTools, [string]$ExpectedWorkerHash, [string]$ExpectedVulkanHash) {
    $archive = [IO.Compression.ZipFile]::OpenRead($Zip)
    $tmpDir = Join-Path $scratch ('verify-' + [Guid]::NewGuid().ToString('N'))
    [void][IO.Directory]::CreateDirectory($tmpDir)
    try {
        $buf = New-Object byte[] 65536
        $sawExe = $false
        $sawConfig = $false
        $sawBenchExe = $false
        $sawBenchConfig = $false
        $sawWorker = $false
        $sawVulkanDll = $false
        $sawVulkanLicense = $false
        foreach ($entry in $archive.Entries) {
            $name = $entry.FullName
            $leaf = [IO.Path]::GetFileName($name)
            if ($name -match '(?i)(?:\.cs$|\.pdb$|LowTube\.Hybrid.*\.exe|^\.git/|^_local_artifacts/|__pycache__|\.pyc$|download-cache)' -or
                $leaf -match '(?i)^(?:settings\.json|cookies|cookies.*\.(?:txt|sqlite.*)|login data|web data|local state|history\.json|resume\.json|watch-queue\.json|downloads\.json|subscriptions\.json|local-playlists\.json|watched\.json|youtube-feeds\.json|(?:google|youtube)-session\.bin|saved[-_]session.*|google-token.*|client_secret.*\.json|google-client\.json|startup\.txt|playback-debug.*|\.env(?:\..*)?)$') {
                throw "Disallowed entry in archive $Zip`: $name"
            }
            if (-not $IncludeBenchmark -and ($name -ceq 'LowTube.Benchmark.exe' -or $name -like 'benchmark/*')) {
                throw "Unexpected benchmark entry in standard archive $Zip`: $name"
            }
            if (-not $IncludeTools -and $name -like 'tools/*') {
                throw "Unexpected tools/ entry in standard archive $Zip`: $name"
            }
            # Stream-read every entry to validate ZIP CRC integrity.
            $stream = $entry.Open()
            try {
                while ($stream.Read($buf, 0, $buf.Length) -gt 0) {}
            } finally {
                $stream.Dispose()
            }
            if ($name -ceq 'LowTube.exe') {
                $sawExe = $true
                $tmpExe = Join-Path $tmpDir 'LowTube.exe'
                [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $tmpExe, $true)
                $fv = [Diagnostics.FileVersionInfo]::GetVersionInfo($tmpExe).FileVersion
                if ($fv -cne ($version + '.0')) { throw "Unexpected LowTube.exe FileVersion in $Zip`: $fv" }
            }
            if ($name -ceq 'LowTube.exe.config' -or ($IncludeBenchmark -and $name -ceq 'LowTube.Benchmark.exe.config')) {
                $s2 = $entry.Open()
                try {
                    $sr = New-Object IO.StreamReader($s2, [Text.Encoding]::UTF8)
                    $xmlText = $sr.ReadToEnd()
                } finally { $s2.Dispose() }
                [xml]$xml = $xmlText
                $dpi = @($xml.configuration.appSettings.add | Where-Object { $_.key -eq 'EnableWindowsFormsHighDpiAutoResizing' })
                if ($dpi.Count -eq 0 -or $dpi[0].value -cne 'true') {
                    throw "Missing EnableWindowsFormsHighDpiAutoResizing='true' in $name inside $Zip"
                }
                if ($name -ceq 'LowTube.exe.config') { $sawConfig = $true } else { $sawBenchConfig = $true }
            }
            if ($IncludeBenchmark -and $name -ceq 'LowTube.Benchmark.exe') {
                $sawBenchExe = $true
                $tmpBench = Join-Path $tmpDir 'LowTube.Benchmark.exe'
                [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $tmpBench, $true)
                if ((Get-Item -LiteralPath $tmpBench).Length -eq 0) { throw "Empty LowTube.Benchmark.exe in $Zip" }
            }
            if ($IncludeTools) {
                if ($name -ceq 'tools/yt-dlp/worker.py') {
                    $sawWorker = $true
                    $tmpWorker = Join-Path $tmpDir 'worker.py'
                    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $tmpWorker, $true)
                    $wh = Hash $tmpWorker
                    if ($wh -cne $ExpectedWorkerHash) {
                        throw "Packaged tools/yt-dlp/worker.py out of sync with repo yt-dlp-worker.py in $Zip"
                    }
                } elseif ($name -ceq 'tools/mpv/vulkan-1.dll') {
                    $sawVulkanDll = $true
                    $tmpDll = Join-Path $tmpDir 'vulkan-1.dll'
                    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $tmpDll, $true)
                    $vh = Hash $tmpDll
                    if ($vh -cne $ExpectedVulkanHash) {
                        throw "Packaged vulkan-1.dll SHA-256 mismatch in $Zip`: expected $ExpectedVulkanHash, got $vh"
                    }
                } elseif ($name -ceq 'tools/mpv/vulkan-runtime-docs/VulkanRT-License.txt') {
                    $sawVulkanLicense = $entry.Length -gt 0
                }
            }
        }
        if (-not $sawExe -or -not $sawConfig) { throw "Missing LowTube.exe or LowTube.exe.config in $Zip" }
        if ($IncludeBenchmark -and (-not $sawBenchExe -or -not $sawBenchConfig)) {
            throw "Missing LowTube.Benchmark.exe or LowTube.Benchmark.exe.config in $Zip"
        }
        if ($IncludeTools -and (-not $sawWorker -or -not $sawVulkanDll -or -not $sawVulkanLicense)) {
            throw "Missing tools/yt-dlp/worker.py, vulkan-1.dll, or VulkanRT-License.txt in $Zip"
        }
    } finally {
        $archive.Dispose()
        if (Test-Path -LiteralPath $tmpDir) { [IO.Directory]::Delete($tmpDir, $true) }
    }
}

function New-Archive([string]$Directory, [string]$Zip, [bool]$IncludeTools, [string]$ExpectedWorkerHash, [string]$ExpectedVulkanHash) {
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
        $info = [pscustomobject]@{ name = [IO.Path]::GetFileName($Zip); entries = $entries.Count; bytes = (Get-Item -LiteralPath $Zip).Length; sha256 = (Hash $Zip) }
    } finally { $archive.Dispose() }
    Test-ZipIntegrity $Zip $IncludeTools $ExpectedWorkerHash $ExpectedVulkanHash
    return $info
}

function Test-Relocation([string]$Zip, [string]$ExeHash, [string]$ExpectedWorkerHash, [string]$ExpectedVulkanHash) {
    $directory = Join-Path $scratch 'LowTube Relocation Smoke'
    [IO.Compression.ZipFile]::ExtractToDirectory($Zip, $directory)
    Check-Exe $directory $ExeHash
    [void](Check-Vulkan $directory $ExpectedVulkanHash)
    $relWorker = Join-Path $directory 'tools\yt-dlp\worker.py'
    Require-Leaf $relWorker
    if ((Hash $relWorker) -cne $ExpectedWorkerHash) { throw 'Relocated tools/yt-dlp/worker.py differs from root yt-dlp-worker.py.' }
    $python = Join-Path $directory 'tools\yt-dlp\python\python.exe'
    $imports = '-I -B -c "import certifi, pathlib, yt_dlp, yt_dlp_ejs; from Cryptodome.Cipher import AES; AES.new(bytes(16), AES.MODE_ECB).encrypt(bytes(16)); p=pathlib.Path(certifi.where()).resolve(); assert p.is_relative_to(pathlib.Path.cwd()) and p.is_file()"'
    [void](Invoke-Bounded $python $imports $directory 30 $null)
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
        $result = Invoke-Bounded (Join-Path $directory ('tools\' + $tool.path)) $tool.arg $directory 30 $null
        if ($result -notmatch $tool.pattern) { throw "Unexpected version output: $($tool.path)" }
        $versions[[IO.Path]::GetFileName($tool.path)] = ($result -split '\r?\n')[0]
    }
    if ($IncludeBenchmark) {
        $benchExe = Join-Path $directory 'LowTube.Benchmark.exe'
        Require-Leaf $benchExe
        [void](Invoke-Bounded $benchExe '--help' $directory 15 $null)
    }
    Write-Host 'Relocation passed: EXE, Vulkan, worker sync, Python imports/CA/AES, worker EOF, Node, mpv, FFmpeg and ffprobe.'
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
    $buildIcons = Join-Path $build 'icons'
    [void][IO.Directory]::CreateDirectory($buildSrc)
    [void][IO.Directory]::CreateDirectory($buildIcons)
    foreach ($relative in @('Build.ps1','app.manifest')) {
        $path = Join-Path $source $relative
        Require-Leaf $path
        Copy-Item -LiteralPath $path -Destination $build
    }
    foreach ($iconFile in @('lowtube.ico','lowtube-mark.png')) {
        $iconPath = Join-Path (Join-Path $source 'icons') $iconFile
        Require-Leaf $iconPath
        Copy-Item -LiteralPath $iconPath -Destination (Join-Path $buildIcons $iconFile)
    }
    foreach ($file in Get-ChildItem -LiteralPath (Join-Path $source 'src') -Filter '*.cs' -File) {
        Require-Leaf $file.FullName
        Copy-Item -LiteralPath $file.FullName -Destination $buildSrc
    }
    [void](Invoke-Bounded $powerShell '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\Build.ps1' $build 90 $null)
    $exe = Join-Path $build 'LowTube.exe'
    $exeHash = Hash $exe
    if ([Diagnostics.FileVersionInfo]::GetVersionInfo($exe).FileVersion -cne ($version + '.0')) {
        throw 'Build file version differs from AppVersion.Current.'
    }
    $benchBuiltExe = $null
    if ($IncludeBenchmark) {
        $compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
        $benchSources = @(Get-ChildItem -LiteralPath (Join-Path $source 'benchmark') -Filter '*.cs' -File | Sort-Object Name | ForEach-Object { $_.FullName })
        if ($benchSources.Count -eq 0) { throw 'No benchmark C# sources found.' }
        $benchBuiltExe = Join-Path $build 'LowTube.Benchmark.exe'
        $benchArgs = @('/nologo','/target:exe','/platform:x64','/optimize+','/codepage:65001',
            '/reference:System.dll','/reference:System.Core.dll','/reference:System.Xml.dll','/reference:System.Security.dll',
            '/reference:System.Drawing.dll','/reference:System.Windows.Forms.dll','/reference:System.Management.dll',
            ('/reference:' + $exe),('/out:' + $benchBuiltExe)) + $benchSources
        & $compiler @benchArgs
        if ($LASTEXITCODE -ne 0) { throw 'LowTube.Benchmark.exe compilation failed.' }
        Require-Leaf $benchBuiltExe
    }

    $repoWorker = Join-Path $source 'yt-dlp-worker.py'
    Require-Leaf $repoWorker
    $repoWorkerHash = Hash $repoWorker

    $standard = Join-Path $scratch 'standard'
    foreach ($relative in $whitelist) {
        $path = if ($relative -ceq 'LowTube.exe') {
            $exe
        } elseif ($relative -ceq 'LowTube.Benchmark.exe') {
            $benchBuiltExe
        } elseif ($relative -ceq 'LowTube.Benchmark.exe.config') {
            Join-Path $source 'benchmark\LowTube.Benchmark.exe.config'
        } else {
            Join-Path $source $relative
        }
        Require-Leaf $path
        $destination = Join-Path $standard $relative
        [void][IO.Directory]::CreateDirectory((Split-Path -Parent $destination))
        Copy-Item -LiteralPath $path -Destination $destination
    }
    $standardZip = Join-Path $scratch $standardName
    $standardInfo = New-Archive $standard $standardZip $false $repoWorkerHash ''
    if ($Mode -ne 'Full') { $artifacts += $standardInfo }
    if ($Mode -ne 'Standard') {
        $full = Join-Path $scratch 'full'
        [IO.Compression.ZipFile]::ExtractToDirectory($standardZip, $full)
        if ([string]::IsNullOrWhiteSpace($ReuseToolsFrom)) {
            # Force Setup's pinned, publisher-verified app-local Vulkan installer on all hosts.
            [void](Invoke-Bounded $powerShell '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\Setup.ps1 -BundleVulkan' $full 1500 $null)
        } else {
            Copy-ToolsFromSource $ReuseToolsFrom $full
        }
        # Always synchronize bundled worker with repository yt-dlp-worker.py.
        $bundledWorker = Join-Path $full 'tools\yt-dlp\worker.py'
        [void][IO.Directory]::CreateDirectory((Split-Path -Parent $bundledWorker))
        Copy-Item -LiteralPath $repoWorker -Destination $bundledWorker -Force
        Check-Exe $full $exeHash
        $stagedVulkanHash = Check-Vulkan $full
        $vulkan = [pscustomobject]@{ sha256=$stagedVulkanHash; license=($vulkanLicense -replace '\\','/') }
        $fullZip = Join-Path $scratch $fullName
        $artifacts += New-Archive $full $fullZip $true $repoWorkerHash $stagedVulkanHash
        $relocation = if ($SkipSmoke) { [pscustomobject]@{ status='Skipped' } } else { Test-Relocation $fullZip $exeHash $repoWorkerHash $stagedVulkanHash }
    }

    $summary = [pscustomobject]@{
        version=$version
        mode=$Mode
        includeBenchmark=[bool]$IncludeBenchmark
        reusedToolsFrom=if ([string]::IsNullOrWhiteSpace($ReuseToolsFrom)) { $null } else { $ReuseToolsFrom }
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
