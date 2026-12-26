$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$sandbox = Join-Path ([IO.Path]::GetTempPath()) ('LowTube setup lock ' + [Guid]::NewGuid().ToString('N'))
$setup = Join-Path $sandbox 'Setup.ps1'
$lockFile = Join-Path $sandbox '.setup.lock'
$diagnostic = Join-Path $sandbox 'setup-diagnostics.txt'
$toolDir = Join-Path $sandbox 'tools'
$tool = Join-Path $toolDir 'marker.txt'
$exe = Join-Path $sandbox 'LowTube.exe'
[void][IO.Directory]::CreateDirectory($toolDir)

function Assert([bool]$ok,[string]$message) {
    if (-not $ok) { throw $message }
    Write-Host "PASS: $message"
}
function Run-Setup {
    $info = New-Object Diagnostics.ProcessStartInfo
    $info.FileName = Join-Path $env:WINDIR 'System32\WindowsPowerShell\v1.0\powershell.exe'
    $info.Arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $setup + '" -YtDlpOnly -BundleVulkan'
    $info.WorkingDirectory = $sandbox
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $info.RedirectStandardInput = $true
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $proc = [Diagnostics.Process]::Start($info)
    try {
        $proc.StandardInput.Close()
        $out = $proc.StandardOutput.ReadToEndAsync()
        $err = $proc.StandardError.ReadToEndAsync()
        if (-not $proc.WaitForExit(12000)) {
            & (Join-Path $env:WINDIR 'System32\taskkill.exe') /PID $proc.Id /T /F | Out-Null
            throw 'Setup lock fixture timed out.'
        }
        if (-not [Threading.Tasks.Task]::WaitAll(@($out,$err),3000)) { throw 'Setup lock streams stayed open.' }
        return @{code=$proc.ExitCode; text=$out.Result+$err.Result; ms=$clock.ElapsedMilliseconds}
    } finally { $proc.Dispose() }
}

try {
    Copy-Item -LiteralPath (Join-Path $root 'Setup.ps1') -Destination $setup
    [IO.File]::WriteAllText($tool,'original tools')
    [IO.File]::WriteAllText($exe,'original EXE')
    [IO.File]::WriteAllText($diagnostic,'original diagnostics')
    # A file at the cache pathname stops the unlocked run before any network request.
    [IO.File]::WriteAllText((Join-Path $sandbox 'download-cache'),'offline fixture')

    $hold = [IO.FileStream]::new($lockFile,[IO.FileMode]::CreateNew,[IO.FileAccess]::ReadWrite,
        [IO.FileShare]::None,4096,[IO.FileOptions]::DeleteOnClose)
    try {
        $blocked = Run-Setup
        if ($blocked.code -ne 1 -or $blocked.text -notmatch 'Another LowTube Setup is already running') {
            throw ('Wrong lock outcome: ' + $blocked.text)
        }
        Assert ($blocked.ms -lt 10000) ("setup install lock rejects a second process in " + $blocked.ms + " ms")
        Assert (([IO.File]::ReadAllText($tool) -eq 'original tools') -and ([IO.File]::ReadAllText($exe) -eq 'original EXE') -and
            ([IO.File]::ReadAllText($diagnostic) -eq 'original diagnostics')) 'setup install lock preserves tools, EXE and diagnostics'
    } finally { $hold.Dispose() }

    $unlocked = Run-Setup
    $diag = [IO.File]::ReadAllText($diagnostic)
    $reachedCache = $unlocked.code -eq 1 -and $diag -match 'LowTube setup diagnostics' -and $diag -match 'download-cache'
    Assert $reachedCache 'setup install proceeds to cache staging after lock release'
    Assert (-not (Test-Path -LiteralPath $lockFile)) 'setup install lock removed on exit'

    $tokens = $errors = $null
    $ast = [System.Management.Automation.Language.Parser]::ParseFile($setup,[ref]$tokens,[ref]$errors)
    if ($errors.Count) { throw ($errors -join '; ') }
    $definition = $ast.FindAll({param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst]},$false) |
        Where-Object Name -eq 'CommitToolsDirectory'
    . ([scriptblock]::Create($definition.Extent.Text))
    $missing = Join-Path $sandbox 'missing-source'
    $rolledBack = $false
    try { CommitToolsDirectory $missing $toolDir } catch { $rolledBack = $true }
    Assert ($rolledBack -and ([IO.File]::ReadAllText($tool) -eq 'original tools')) 'setup install restores tools when replacement fails'

    # A running executable can be moved with its directory but not deleted.
    [void][IO.Directory]::CreateDirectory((Join-Path $toolDir 'mpv'))
    $busy = Join-Path $toolDir 'mpv\mpv.exe'
    Copy-Item -LiteralPath (Join-Path $env:WINDIR 'System32\PING.EXE') -Destination $busy
    $replacement = Join-Path $sandbox 'replacement'
    [void][IO.Directory]::CreateDirectory($replacement)
    [IO.File]::WriteAllText((Join-Path $replacement 'marker.txt'),'new tools')
    $info = New-Object Diagnostics.ProcessStartInfo $busy,'-n 60 127.0.0.1'
    $info.WorkingDirectory = $sandbox
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $running = [Diagnostics.Process]::Start($info)
    try {
        # An antivirus scan of the fresh EXE can briefly hold the directory; that refusal changes nothing and is retried.
        for ($attempt = 1; $attempt -le 40; $attempt++) {
            $failure = ''
            $shown = try { CommitToolsDirectory $replacement $toolDir 6>&1 | Out-String -Width 4096 } catch { $failure = $_.Exception.Message }
            if (-not $failure -or -not [IO.Directory]::Exists($replacement)) { break }
            Start-Sleep -Milliseconds 250
        }
        if ($running.HasExited) { throw 'Running tool fixture exited early.' }
        Assert ((-not $failure) -and ([IO.File]::ReadAllText($tool) -eq 'new tools')) "setup install succeeds while an old tool is still running $failure".TrimEnd()
        $left = @(Get-ChildItem -LiteralPath $sandbox -Directory -Filter 'tools.previous-*')
        Assert ($left.Count -eq 1 -and $shown.Contains($left[0].FullName)) 'setup install names the leftover folder it could not delete'
    } finally {
        if (-not $running.HasExited) { $running.Kill(); $running.WaitForExit() }
        $running.Dispose()
    }
    [void][IO.Directory]::CreateDirectory($replacement)
    [IO.File]::WriteAllText((Join-Path $replacement 'marker.txt'),'newer tools')
    CommitToolsDirectory $replacement $toolDir
    Assert (([IO.File]::ReadAllText($tool) -eq 'newer tools') -and @(Get-ChildItem -LiteralPath $sandbox -Directory -Filter 'tools.previous-*').Count -eq 1) 'setup install removes only the backup of the tools it replaced'
} finally {
    $tempParent = [IO.Path]::GetTempPath().TrimEnd('\')
    if ((Split-Path -Parent ([IO.Path]::GetFullPath($sandbox))) -eq $tempParent -and [IO.Directory]::Exists($sandbox)) {
        [IO.Directory]::Delete($sandbox,$true)
    }
}
