param([switch]$Update,[switch]$YtDlpOnly,[switch]$StageYtDlp,[switch]$Rebuild,[switch]$BundleVulkan)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
if ($StageYtDlp) { $YtDlpOnly = [switch]$true }
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$root = $PSScriptRoot
$downloadAgent = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
$headers = @{ 'User-Agent' = 'LowTube-Setup/0.1'; 'Accept' = 'application/vnd.github+json' }
$stage = Join-Path $root ('.setup-' + [Guid]::NewGuid().ToString('N'))
$toolStage = Join-Path $stage 'tools'
$versions = @()
$cache = Join-Path $root 'download-cache'
$diagnostic = Join-Path $root 'setup-diagnostics.txt'
$keepStage = $false
$installLock = $null
$done = $false

function Metadata([string]$service,[string]$uri,[hashtable]$requestHeaders=@{}) {
    try { return Invoke-RestMethod -Uri $uri -Headers $requestHeaders -TimeoutSec 60 }
    catch {
        # Never show $_.ErrorDetails: GitHub's text contains the user's public IP address.
        $reason = $_.Exception.Message
        $response = $_.Exception.Response
        if ($response -and [int]$response.StatusCode -in @(403,429) -and $response.Headers['X-RateLimit-Remaining'] -eq '0') {
            $retry = 'in an hour'
            if ($response.Headers['X-RateLimit-Reset'] -match '^\d{1,10}$') {
                $retry = 'after ' + [DateTimeOffset]::FromUnixTimeSeconds([long]$Matches[0]).LocalDateTime.ToString('HH:mm',[Globalization.CultureInfo]::InvariantCulture) + ' (local time)'
            }
            $hint = "The hourly request limit of $service for your internet address is used up; everyone behind the same router or VPN shares it. Run Setup again $retry."
        } else { $hint = "$reason`nCheck the internet connection, VPN, firewall and proxy settings, or run Setup again later: $service itself may be unavailable." }
        throw "Could not get release information from $service ($(([Uri]$uri).Host)).`n$hint`nInstalled components are unchanged."
    }
}
function Latest([string]$repo) {
    return Metadata 'GitHub' "https://api.github.com/repos/$repo/releases/latest" $headers
}
function Asset($release, [string]$pattern) {
    $found = @($release.assets | Where-Object { $_.name -match $pattern })
    if ($found.Count -ne 1) { throw "Expected one asset for $pattern; found $($found.Count). See README.md for setup instructions." }
    return $found[0]
}
function Fetch($asset, [string]$destination) {
    $urls = @($asset.browser_download_url) + @($asset.fallback_urls | Where-Object { $_ })
    foreach ($url in $urls) {
        $uri = [Uri]$url
        if ($uri.Scheme -ne 'https' -or $uri.UserInfo -or $uri.Host -notin @('github.com','sdk.lunarg.com','nodejs.org','www.python.org','files.pythonhosted.org','mirrors.huaweicloud.com')) { throw "Unexpected download URL: $url" }
    }
    if ($asset.digest -notmatch '^sha256:[a-fA-F0-9]{64}$') { throw "Publisher SHA256 digest missing for $($asset.name). Download manually after verification." }
    $parent = Split-Path -Parent $destination
    New-Item -ItemType Directory -Force -Path $parent | Out-Null
    New-Item -ItemType Directory -Force -Path $cache | Out-Null
    $expected = $asset.digest.Substring(7).ToLowerInvariant()
    $cached = Join-Path $cache ($expected + '-' + [IO.Path]::GetFileName($asset.name))
    $valid = (Test-Path -LiteralPath $cached -PathType Leaf) -and ((Get-FileHash -Algorithm SHA256 -LiteralPath $cached).Hash.ToLowerInvariant() -eq $expected)
    $source = $urls[0]
    $manual = Join-Path $cache ([IO.Path]::GetFileName($asset.name))
    if (-not $valid -and (Test-Path -LiteralPath $manual -PathType Leaf) -and (Get-FileHash -Algorithm SHA256 -LiteralPath $manual).Hash -eq $expected) {
        Copy-Item -LiteralPath $manual -Destination $cached -Force
        $valid = $true
    }
    if (-not $valid) {
        $partial = $cached + '.part'
        $curl = Join-Path $env:WINDIR 'System32\curl.exe'
        foreach ($source in $urls) {
            try {
                Write-Host "Downloading $($asset.name) from $source"
                try { Invoke-WebRequest -UseBasicParsing -Uri $source -UserAgent $downloadAgent -OutFile $partial -TimeoutSec 900 }
                catch {
                    Write-Host "PowerShell download failed: $source ($($_.Exception.Message))"
                    if (-not (Test-Path -LiteralPath $curl -PathType Leaf)) { throw }
                    & $curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --connect-timeout 30 --max-time 900 --user-agent $downloadAgent --output $partial -- $source
                    if ($LASTEXITCODE -ne 0) { throw "curl.exe failed with exit $LASTEXITCODE" }
                }
                if ((Get-FileHash -Algorithm SHA256 -LiteralPath $partial).Hash -ne $expected) { throw 'SHA256 mismatch' }
                Move-Item -LiteralPath $partial -Destination $cached -Force
                $valid = $true
                break
            } catch { Write-Host "Download failed: $source ($($_.Exception.Message))" }
            finally { if (Test-Path -LiteralPath $partial) { Remove-Item -LiteralPath $partial -Force } }
        }
        if (-not $valid) { throw "Could not download $($asset.name) from: $($urls -join ', '). Expected SHA-256: $expected. Place the verified file at $manual and re-run SETUP.cmd." }
    } else { Write-Host "Using verified cache: $($asset.name)" }
    Copy-Item -LiteralPath $cached -Destination $destination -Force
    $hash = $expected
    $script:versions += [pscustomobject]@{ asset=$asset.name; url=$source; sha256=$hash }
}
function InstallNode22 {
    try {
        $index = Invoke-RestMethod -Uri 'https://nodejs.org/dist/index.json' -UserAgent $downloadAgent -TimeoutSec 30
        $version = @($index | Where-Object { $_.version -match '^v22\.' })[0].version
        if ($version -notmatch '^v22\.\d+\.\d+$') { throw 'Could not find a Node.js 22 release.' }
        $name = "node-$version-win-x64.zip"
        $sums = (Invoke-WebRequest -UseBasicParsing -Uri "https://nodejs.org/dist/$version/SHASUMS256.txt" -UserAgent $downloadAgent -TimeoutSec 30).Content
        $match = [regex]::Match($sums, '(?m)^([a-fA-F0-9]{64})\s+' + [regex]::Escape($name) + '\s*$')
        if (-not $match.Success) { throw 'Node.js publisher checksum missing.' }
        $nodeSha = $match.Groups[1].Value
    } catch {
        $version = 'v22.23.5'
        $name = "node-$version-win-x64.zip"
        # Verified against the Node.js publisher checksum for this exact ZIP.
        $nodeSha = '4a191082e9706866830379d577d2cc8a50c776fcd9436a8d061b063ed0d9a0e3'
        Write-Host "Node.js release metadata unavailable. Using verified $version ($($_.Exception.Message))."
    }
    $asset = @{name=$name;digest=("sha256:$nodeSha");browser_download_url="https://nodejs.org/dist/$version/$name";fallback_urls=@("https://nodejs.org/download/release/$version/$name","https://mirrors.huaweicloud.com/nodejs/$version/$name")}
    $archive = Join-Path $stage 'node22.zip'
    Fetch $asset $archive
    $destination = Join-Path $toolStage 'js\node22'
    New-Item -ItemType Directory -Force -Path $destination | Out-Null
    # Unpack only what LowTube uses: the npm tree in this ZIP exceeds MAX_PATH in ordinary install folders.
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $package = [IO.Compression.ZipFile]::OpenRead($archive)
    try {
        foreach ($file in @('node.exe','LICENSE')) {
            $entries = @($package.Entries | Where-Object { $_.FullName.Replace('\','/') -eq "node-$version-win-x64/$file" })
            if ($entries.Count -ne 1) { throw "Expected one $file in $name; found $($entries.Count)." }
            # ExtractToFile cannot overwrite a read-only file copied from the installed tools.
            $target = Join-Path $destination $file
            if (Test-Path -LiteralPath $target) { Remove-Item -LiteralPath $target -Force }
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entries[0],$target)
        }
    } finally { $package.Dispose() }
}

function Extract7z([string]$archive,[string]$destination) {
    New-Item -ItemType Directory -Force -Path $destination | Out-Null
    & (Join-Path $stage '7zr.exe') x -y "-o$destination" $archive | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Could not extract $archive" }
}
function FindOne([string]$directory,[string]$filename) {
    $files = @(Get-ChildItem -LiteralPath $directory -Recurse -File -Filter $filename)
    if ($files.Count -ne 1) { throw "Expected one $filename in $directory; found $($files.Count)." }
    return $files[0].FullName
}
function WheelMetadata([string]$package,[string]$version) {
    $route = if ($version) { "$package/$version" } else { $package }
    Metadata 'PyPI' "https://pypi.org/pypi/$route/json"
}
function WheelPin($metadata,[string]$package) {
    $pins = @($metadata.info.requires_dist | ForEach-Object {
        if ($_ -match ('^'+[regex]::Escape($package)+'==([0-9.]+)\s*;')) { $Matches[1] }
    } | Select-Object -Unique)
    if ($pins.Count -ne 1) { throw "Expected one upstream version pin for $package." }
    return $pins[0]
}
function InstallWheel($metadata,[string]$pattern,[string]$destination) {
    $wheels = @($metadata.urls | Where-Object filename -match $pattern)
    if ($wheels.Count -ne 1) { throw "Expected one compatible wheel for $($metadata.info.name)." }
    $wheel = $wheels[0]
    $path = Join-Path $stage ([IO.Path]::GetFileName($wheel.filename))
    Fetch @{name=$wheel.filename; browser_download_url=$wheel.url; digest=('sha256:'+$wheel.digests.sha256)} $path
    [IO.Compression.ZipFile]::ExtractToDirectory($path,$destination)
}
function InstallExtractor([string]$destination) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $python = Join-Path $destination 'python'
    $packages = Join-Path $destination 'packages'
    New-Item -ItemType Directory -Path $python,$packages -Force | Out-Null
    $name = 'python-3.14.10-embed-amd64.zip'
    $archive = Join-Path $stage $name
    Fetch @{
        name=$name
        browser_download_url="https://www.python.org/ftp/python/3.14.10/$name"
        digest='sha256:90905e64a840557d8c1bc4f5b74db3d7ee85e3ffb217611cac1c7813acea4159'
    } $archive
    # Expand-Archive cannot see an existing destination folder when its path contains square brackets.
    [IO.Compression.ZipFile]::ExtractToDirectory($archive,$python)
    if ((PeMachine (Join-Path $python 'python.exe')) -ne 0x8664) { throw 'CPython is not x64.' }
    Add-Content -LiteralPath (Join-Path $python 'python314._pth') -Value '..\packages' -Encoding ascii
    $yt = WheelMetadata 'yt-dlp' ''
    InstallWheel $yt '-py3-none-any\.whl$' $packages
    foreach ($package in @('yt-dlp-ejs','certifi','pycryptodomex')) {
        $version = WheelPin $yt $package
        $pattern = if ($package -eq 'pycryptodomex') { '-cp\d+-abi3-win_amd64\.whl$' } else { '-py3-none-any\.whl$' }
        InstallWheel (WheelMetadata $package $version) $pattern $packages
    }
    Copy-Item -LiteralPath (Join-Path $root 'yt-dlp-worker.py') -Destination (Join-Path $destination 'worker.py')
    $exe = Join-Path $python 'python.exe'
    CheckComponent $exe '-I -B -m yt_dlp --version'
    CheckComponent $exe '-I -B -c "import certifi, sqlite3, ssl, yt_dlp_ejs; from Cryptodome.Cipher import AES; AES.new(bytes(16), AES.MODE_ECB).encrypt(bytes(16)); assert __import__(''os'').path.isfile(certifi.where())"'
}
function OpenInstallLock {
    $lockPath = Join-Path $root '.setup.lock'
    try {
        # Delete-on-close releases and removes the lock in one Windows filesystem operation.
        return [IO.FileStream]::new($lockPath,[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,
            [IO.FileShare]::None,4096,[IO.FileOptions]::DeleteOnClose)
    } catch [IO.IOException] {
        if (($_.Exception.HResult -band 0xffff) -in @(32,33)) {
            throw 'Another LowTube Setup is already running in this folder. Wait for it to finish and retry.'
        }
        throw
    }
}
function CommitToolsDirectory([string]$source,[string]$destination) {
    $backup = $destination + '.previous-' + [Guid]::NewGuid().ToString('N')
    $moved = [IO.Directory]::Exists($destination)
    if ($moved) { [IO.Directory]::Move($destination,$backup) }
    try {
        # Directory.Move rejects an occupied destination instead of moving into it.
        [IO.Directory]::Move($source,$destination)
    } catch {
        $installError = $_
        if ($moved) {
            try { [IO.Directory]::Move($backup,$destination) }
            catch { throw "Tools swap failed. Previous tools remain at $backup. Restore them after resolving the destination conflict. Swap error: $($installError.Exception.Message). Rollback error: $($_.Exception.Message)" }
        }
        throw $installError
    }
    if ($moved) {
        # The new tools are already in place, so a locked old file must not report a failed installation.
        try { Remove-Item -LiteralPath $backup -Recurse -Force -ErrorAction Stop }
        catch { Write-Host "New components are installed, but the old copy could not be deleted: $($_.Exception.Message)`nClose any program still using it, then delete this folder: $backup" -ForegroundColor Yellow }
    }
}
function Leftovers([string]$directory,[string]$pattern) {
    Get-ChildItem -LiteralPath $directory -ErrorAction SilentlyContinue | Where-Object { $_.Name -match $pattern }
}
function RemoveLeftovers($items) {
    foreach ($item in $items) {
        try { Remove-Item -LiteralPath $item.FullName -Recurse -Force -ErrorAction Stop }
        catch { Write-Host "Could not delete $($item.FullName), left by an earlier Setup run: $($_.Exception.Message)" -ForegroundColor Yellow }
    }
}
function RestoreTools([string]$tools) {
    # Setup was killed between the two moves of a swap: the backup is the only copy.
    if (Test-Path -LiteralPath $tools) { return }
    $backups = @(Leftovers $root '^tools\.previous-[0-9a-f]{32}$')
    if ($backups.Count -ne 1) { return }
    try { [IO.Directory]::Move($backups[0].FullName,$tools) }
    catch { throw "An earlier Setup run was interrupted. Rename $($backups[0].FullName) to tools, then run Setup again. Automatic restore failed: $($_.Exception.Message)" }
    Write-Host 'Restored the components saved by an interrupted Setup run.'
}
function FfmpegBin([string]$directory) {
    $ffmpeg = FindOne $directory 'ffmpeg.exe'
    $bin = Split-Path -Parent $ffmpeg
    if (-not (Test-Path -LiteralPath (Join-Path $bin 'ffprobe.exe') -PathType Leaf)) {
        throw 'The FFmpeg package must contain ffmpeg.exe and ffprobe.exe together. No components were installed.'
    }
    return $bin
}
function PeMachine([string]$file) {
    $stream = [IO.File]::OpenRead($file)
    $reader = New-Object IO.BinaryReader($stream)
    try {
        if ($stream.Length -lt 64 -or $reader.ReadUInt16() -ne 0x5A4D) { throw "Invalid PE file: $file" }
        $stream.Position = 0x3C
        $offset = $reader.ReadUInt32()
        if ($offset -gt $stream.Length - 6) { throw "Invalid PE header: $file" }
        $stream.Position = $offset
        if ($reader.ReadUInt32() -ne 0x4550) { throw "Invalid PE signature: $file" }
        return $reader.ReadUInt16()
    } finally { $reader.Dispose(); $stream.Dispose() }
}
function VulkanDll([string]$directory) {
    $files = @(Get-ChildItem -LiteralPath $directory -Filter 'vulkan-1.dll' -Recurse -File | Where-Object { (PeMachine $_.FullName) -eq 0x8664 })
    if ($files.Count -ne 1) { throw "Expected one x64 Vulkan loader in the official runtime package; found $($files.Count)." }
    return $files[0].FullName
}
function PrepareVulkan {
    # A system runtime can satisfy the loader dependency even with no Vulkan GPU.
    $system = [Environment]::GetFolderPath([Environment+SpecialFolder]::System)
    $systemDll = Join-Path $system 'vulkan-1.dll'
    if (-not $BundleVulkan -and (Test-Path -LiteralPath $systemDll -PathType Leaf) -and (PeMachine $systemDll) -eq 0x8664) {
        Write-Host 'Vulkan loader: using installed x64 Windows runtime.'
        return $null
    }
    # Pin publisher SHA256; never fetch a DLL from a third-party DLL download site.
    $asset = @{
        name = 'VulkanRT-X64-1.4.363.0-Components.zip'
        digest = 'sha256:a25a927aa8b9f0371048f1861cf88ac3b9bc9b1fb332c42d897c8ab32695769a'
        browser_download_url = 'https://sdk.lunarg.com/sdk/download/1.4.363.0/windows/VulkanRT-X64-1.4.363.0-Components.zip?Human=true'
    }
    $zip = Join-Path $stage 'vulkan-runtime.zip'
    # A manually downloaded official ZIP may be placed next to SETUP.cmd.
    $localZip = Join-Path $root $asset.name
    if (Test-Path -LiteralPath $localZip -PathType Leaf) {
        if ((Get-FileHash -LiteralPath $localZip -Algorithm SHA256).Hash.ToLowerInvariant() -ne $asset.digest.Substring(7)) { throw 'The local Vulkan ZIP has the wrong SHA256. Download the exact official 1.4.363.0 Components ZIP.' }
        Copy-Item -LiteralPath $localZip -Destination $zip
    } else {
        try { Fetch $asset $zip } catch {
            throw "The mpv build requires vulkan-1.dll. Automatic runtime download failed: $($_.Exception.Message)`nOpen https://vulkan.lunarg.com/sdk/home#windows and install the Windows x64 Vulkan Runtime (not the SDK), then run SETUP.cmd again. Alternatively place the official $($asset.name) next to SETUP.cmd. Other components have not been downloaded yet."
        }
    }
    $extract = Join-Path $stage 'vulkan-runtime'
    Expand-Archive -LiteralPath $zip -DestinationPath $extract
    return VulkanDll $extract
}
function CarryVulkan([string]$installed,[string]$destination) {
    # This PC has a system loader, but a portable folder may move to one without it.
    $dll = Join-Path $installed 'mpv\vulkan-1.dll'
    if (-not (Test-Path -LiteralPath $dll -PathType Leaf)) { return }
    $machine = try { PeMachine $dll } catch { 0 }
    if ($machine -ne 0x8664) { return }
    Copy-Item -LiteralPath $dll -Destination (Join-Path $destination 'mpv\vulkan-1.dll') -Force
    $docs = Join-Path $installed 'mpv\vulkan-runtime-docs'
    if (Test-Path -LiteralPath $docs) { Copy-Item -LiteralPath $docs -Destination (Join-Path $destination 'mpv') -Recurse -Force }
    try {
        $recorded = Get-Content -LiteralPath (Join-Path $installed 'versions.json') -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json
        $script:versions += @($recorded | Where-Object { $_.asset -like 'VulkanRT-*' })
    } catch { Write-Host "The origin of the bundled Vulkan loader is not recorded: $($_.Exception.Message)" }
    Write-Host 'Vulkan loader: keeping the copy bundled with mpv.'
}
function CheckComponent([string]$exe, [string]$argument) {
    $info = New-Object Diagnostics.ProcessStartInfo
    $info.FileName = $exe
    $info.Arguments = $argument
    $info.WorkingDirectory = Split-Path -Parent $exe
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $process = New-Object Diagnostics.Process
    $process.StartInfo = $info
    try {
        [void]$process.Start()
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(30000)) { $process.Kill(); throw "Component startup timed out: $exe" }
        $outText = $stdout.GetAwaiter().GetResult()
        $errText = $stderr.GetAwaiter().GetResult()
        $code = $process.ExitCode
        $hex = '0x{0:X8}' -f ([BitConverter]::ToUInt32([BitConverter]::GetBytes([int]$code),0))
        @("Component: $exe", "Exit: $code ($hex)", $outText, $errText) | Add-Content -LiteralPath $diagnostic -Encoding UTF8
        if ($code -ne 0) {
            $script:keepStage = $true
            $hint = switch ($hex) {
                '0xC0000135' { 'Windows could not load a required DLL. Vulkan runtime is checked separately; double-click the preserved EXE below to see the missing DLL name.' }
                '0xC000001D' { 'This executable uses an instruction unsupported by the CPU.' }
                '0xC000007B' { 'Windows rejected an executable or DLL image; check x64 architecture and file integrity.' }
                default { 'See setup-diagnostics.txt for component output.' }
            }
            throw "$hint`nExecutable: $exe`nExit: $code ($hex)`nDiagnostic log: $diagnostic`nExisting tools are unchanged."
        }
    } finally { $process.Dispose() }
}

try {
    $installLock = OpenInstallLock
    if (-not [Environment]::Is64BitOperatingSystem) { throw 'Windows 10/11 x64 is required.' }
    if (-not [Environment]::Is64BitProcess) { throw 'Run SETUP.cmd using 64-bit Windows PowerShell.' }
    $framework = Get-ItemProperty -LiteralPath 'HKLM:\SOFTWARE\Microsoft\NET Framework Setup\NDP\v4\Full' -ErrorAction SilentlyContinue
    if (-not $framework -or $framework.Release -lt 528040) { throw 'Install .NET Framework 4.8 first: https://dotnet.microsoft.com/download/dotnet-framework/net48' }
    $running = @(Get-Process -Name LowTube -ErrorAction SilentlyContinue)
    if ($BundleVulkan) {
        $clientPath = Join-Path $root 'LowTube.exe'
        $running = @($running | Where-Object { -not $_.Path -or $_.Path -eq $clientPath })
    }
    # LowTube itself asks for a staged copy and replaces the folder later, so it may run.
    if ($running.Count -and -not $StageYtDlp) {
        $copies = @($running | ForEach-Object { if ($_.Path) { $_.Path } else { "process $($_.Id) (its path cannot be read)" } } | Select-Object -Unique)
        throw "Close LowTube before installing or updating components. Running now:`n$($copies -join "`n")"
    }
    $client = Join-Path $root 'LowTube.exe'
    $build = Join-Path $root 'Build.ps1'
    $canBuild = Test-Path -LiteralPath $build -PathType Leaf
    if (-not $YtDlpOnly -and -not $canBuild) {
        if ($Rebuild) { throw '-Rebuild needs a copy of the LowTube source code, and Build.ps1 is not in this folder. Run SETUP.cmd to update components only.' }
        if (-not (Test-Path -LiteralPath $client -PathType Leaf)) { throw 'LowTube.exe is missing and Build.ps1 is not present.' }
    }
    Write-Host 'LowTube setup. LowTube itself does not require administrator rights.'
    if ($YtDlpOnly) { Write-Host 'Updates the portable yt-dlp bundle and its matching dependencies.' }
    else { Write-Host 'Downloads the portable yt-dlp bundle, mpv, FFmpeg, 7-Zip and Node.js 22.' }
    Write-Host 'Uses baseline x86_64 builds, never x86_64-v3. SHA256 is verified before execution.'
    if (-not $YtDlpOnly) { Write-Host 'Checks the Vulkan loader required by mpv. Verified downloads are cached.' }
    @('LowTube setup diagnostics', ('UTC: ' + [DateTime]::UtcNow.ToString('o')), ('OS: ' + [Environment]::OSVersion.VersionString)) | Set-Content -LiteralPath $diagnostic -Encoding UTF8
    $tools = Join-Path $root 'tools'
    RestoreTools $tools
    # The install lock is held, so no running Setup owns these.
    RemoveLeftovers (Leftovers $root '^\.setup-[0-9a-f]{32}$')
    RemoveLeftovers (Leftovers $cache '^[0-9a-f]{64}-.+\.part$')
    New-Item -ItemType Directory -Force -Path $toolStage | Out-Null
    $vulkanDll = $null
    if (-not $YtDlpOnly) { $vulkanDll = PrepareVulkan }
    InstallExtractor (Join-Path $toolStage 'yt-dlp')
    if ($YtDlpOnly) {
        $versions | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $toolStage 'yt-dlp\lowtube-version.json') -Encoding UTF8
        New-Item -ItemType Directory -Force -Path $tools | Out-Null
        if ($StageYtDlp) {
            $fresh = Join-Path $tools 'yt-dlp.new'
            if (Test-Path -LiteralPath $fresh) { Remove-Item -LiteralPath $fresh -Recurse -Force }
            [IO.Directory]::Move((Join-Path $toolStage 'yt-dlp'),$fresh)
            $done = $true
            Write-Host 'Ready. The new yt-dlp is prepared beside the current one.'
            return
        }
        $oldBackups = Leftovers $tools '^yt-dlp\.previous-[0-9a-f]{32}$'
        CommitToolsDirectory (Join-Path $toolStage 'yt-dlp') (Join-Path $tools 'yt-dlp')
        $done = $true
        RemoveLeftovers $oldBackups
        Write-Host 'Ready. Portable yt-dlp installed. mpv, FFmpeg and Node.js were not changed.' -ForegroundColor Green
        return
    }
    # Preserve optional JavaScript runtimes during a complete component update.
    $existingJs = Join-Path $root 'tools\js'
    if (Test-Path -LiteralPath $existingJs) { Copy-Item -LiteralPath $existingJs -Destination (Join-Path $toolStage 'js') -Recurse }
    InstallNode22
    $seven = Latest 'ip7z/7zip'
    Fetch (Asset $seven '^7zr\.exe$') (Join-Path $stage '7zr.exe')
    $mpv = Latest 'shinchiro/mpv-winbuild-cmake'
    Fetch (Asset $mpv '^mpv-x86_64-\d{8}-[^/]+\.7z$') (Join-Path $stage 'mpv.7z')
    # shinchiro's FFmpeg is built with --disable-ffprobe. Use the complete
    # yt-dlp FFmpeg package instead; retain its adjacent shared-library DLLs.
    $ffmpegRelease = Latest 'yt-dlp/FFmpeg-Builds'
    Fetch (Asset $ffmpegRelease '^ffmpeg-master-latest-win64-gpl-shared\.zip$') (Join-Path $stage 'ffmpeg.zip')
    $mpvExtract = Join-Path $stage 'mpv-extracted'
    $ffExtract = Join-Path $stage 'ffmpeg-extracted'
    Extract7z (Join-Path $stage 'mpv.7z') $mpvExtract
    Expand-Archive -LiteralPath (Join-Path $stage 'ffmpeg.zip') -DestinationPath $ffExtract
    # Preserve adjacent DLLs and license files in each distribution.
    $mpvDir = Split-Path -Parent (FindOne $mpvExtract 'mpv.exe')
    $ffDir = FfmpegBin $ffExtract
    Copy-Item -LiteralPath $mpvDir -Destination (Join-Path $toolStage 'mpv') -Recurse
    if ($vulkanDll) {
        Copy-Item -LiteralPath $vulkanDll -Destination (Join-Path $toolStage 'mpv\vulkan-1.dll')
        $runtimeLicense = Join-Path $toolStage 'mpv\vulkan-runtime-docs'
        New-Item -ItemType Directory -Path $runtimeLicense -Force | Out-Null
        Get-ChildItem -LiteralPath (Join-Path $stage 'vulkan-runtime') -File -Recurse | Where-Object { $_.Name -match '(?i)license|copyright|notice|readme' } | ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination $runtimeLicense -Force }
    }
    else { CarryVulkan $tools $toolStage }
    Copy-Item -LiteralPath $ffDir -Destination (Join-Path $toolStage 'ffmpeg') -Recurse
    # Keep the distribution's license and documentation alongside the binaries.
    $ffPackage = Split-Path -Parent $ffDir
    foreach ($entry in @(Get-ChildItem -LiteralPath $ffPackage)) {
        if ($entry.FullName -ne $ffDir) { Copy-Item -LiteralPath $entry.FullName -Destination (Join-Path $toolStage 'ffmpeg') -Recurse }
    }
    $checks = @(
        @{file='js\node22\node.exe'; arg='--version'},
        @{file='mpv\mpv.exe'; arg='--version'},
        @{file='ffmpeg\ffmpeg.exe'; arg='-version'},
        @{file='ffmpeg\ffprobe.exe'; arg='-version'}
    )
    foreach ($check in $checks) {
        $exe = Join-Path $toolStage $check.file
        CheckComponent $exe $check.arg
    }
    $versions | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $toolStage 'versions.json') -Encoding UTF8
    if ($Rebuild -or -not (Test-Path -LiteralPath $client -PathType Leaf)) {
        & $build
        if (-not (Test-Path -LiteralPath $client -PathType Leaf)) { throw 'Client build did not produce LowTube.exe.' }
    } elseif ($canBuild) { Write-Host 'Keeping the packaged LowTube.exe. Pass -Rebuild to compile from source.' }
    else { Write-Host 'Keeping the packaged LowTube.exe.' }
    # Only a complete new set of tools makes older backups worthless.
    $oldBackups = Leftovers $root '^tools\.previous-[0-9a-f]{32}$'
    CommitToolsDirectory $toolStage $tools
    $done = $true
    RemoveLeftovers $oldBackups
    Write-Host 'Ready. Start LowTube.exe or START.cmd.' -ForegroundColor Green
} catch {
    Write-Host $_.Exception.Message -ForegroundColor Red
    if ($installLock -and (Test-Path -LiteralPath $diagnostic)) {
        $_.Exception.Message | Add-Content -LiteralPath $diagnostic -Encoding UTF8 -ErrorAction SilentlyContinue
    }
    exit 1
} finally {
    try {
        if ($installLock -and (Test-Path -LiteralPath $stage) -and -not $keepStage) {
            Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction SilentlyContinue
        }
    } finally {
        if ($installLock) { $installLock.Dispose() }
    }
    # Ctrl+C skips the catch block and would otherwise return 0, which SETUP.cmd reports as success.
    if (-not $done) { exit 1 }
}
