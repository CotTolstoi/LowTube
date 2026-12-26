param([switch]$WindowsMedia)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
& (Join-Path $root 'tests\Test-VersionSource.ps1')
foreach ($relative in @('Setup.ps1','scripts\Build-Release.ps1')) {
    $tokens = $errors = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile((Join-Path $root $relative), [ref]$tokens, [ref]$errors)
    if ($errors.Count) { throw ("PowerShell parser rejected " + $relative + ": " + ($errors -join '; ')) }
    Write-Host "PASS: PowerShell AST $relative"
}
& (Join-Path $root 'tests\Test-SetupLock.ps1')
& (Join-Path $root 'tests\Test-SetupRun.ps1')
& (Join-Path $root 'tests\Test-Installer.ps1')
& (Join-Path $root 'tests\Test-NodeSetup.ps1')
& (Join-Path $root 'Build-All.ps1')
# Reads the PE header of the freshly built LowTube.exe.
& (Join-Path $root 'tests\Test-SetupDependencies.ps1')
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$references = @('/reference:System.dll','/reference:System.Core.dll','/reference:System.Xml.dll','/reference:System.Security.dll','/reference:System.Drawing.dll','/reference:System.Windows.Forms.dll',('/reference:' + (Join-Path $root 'LowTube.exe')))
$testNames = @('CoreTests','AppVersionTests','StartupFatalTests','StandaloneTests','ThemeTests','FeatureTests','GoogleTests','ContinuityTests','CheckpointTests','WorkerTransportTests','InnerTubeTests','InnerTubeReliabilityTests','VisiblePagingTests','SessionRefreshTests','StreamOpenTests','PlaybackSelectionTests','Stage0ExtractorTests','ResourceProfileTests','ChaptersAndShortcutsTests','PlayerPrewarmTests','TrackSelectionTests','FastInnerTubeTests','SponsorBlockTests','BenchPlanTests')
$testNames += @(Get-ChildItem -LiteralPath (Join-Path $root 'tests') -Filter '*RegressionTests.cs' | Sort-Object Name | ForEach-Object { $_.BaseName })
if ($WindowsMedia) { $testNames += @('WindowsStreamOpenTests','WindowsPlayerStopTests') }
foreach ($name in $testNames) {
    $source = if ($name -eq 'BenchPlanTests') { Join-Path $root 'benchmark\tests\PlanTests.cs' } else { Join-Path $root ('tests\' + $name + '.cs') }
    $output = Join-Path $root ('Test.' + $name + '.exe')
    $arguments = @('/nologo','/target:exe','/platform:x64','/codepage:65001',('/out:' + $output)) + $references
    if ($name -eq 'BenchPlanTests') { $arguments += '/reference:' + (Join-Path $root 'LowTube.Benchmark.exe') }
    $arguments += $source
    & $compiler @arguments
    if ($LASTEXITCODE -ne 0) { throw "Test compilation failed: $name" }
    & $output
    if ($LASTEXITCODE -ne 0) { throw "Test failed: $name" }
    if ($name -eq 'CoreTests') {
        & $output --process-monitor
        if ($LASTEXITCODE -ne 0) { throw 'Native process monitor check failed.' }
    }
}
$python = Get-Command python -ErrorAction SilentlyContinue
$lupa = $false
if ($python) {
    if ($WindowsMedia) {
        & $python.Source (Join-Path $root 'tests\test_http_ranges.py')
        if ($LASTEXITCODE -ne 0) { throw 'mpv HTTP range check failed.' }
    }
    & $python.Source (Join-Path $root 'tests\validate_localization.py')
    if ($LASTEXITCODE -ne 0) { throw 'Localization audit failed.' }
    & $python.Source (Join-Path $root 'tests\test_worker_warm_node.py')
    if ($LASTEXITCODE -ne 0) { throw 'Warm Node JSC checks failed.' }
    & $python.Source -c "import importlib.util,sys;sys.exit(0 if importlib.util.find_spec('lupa') else 1)"
    if ($LASTEXITCODE -eq 0) {
        & $python.Source (Join-Path $root 'tests\test_seek_guard.py')
        if ($LASTEXITCODE -ne 0) { throw 'Player Lua regression checks failed.' }
        & $python.Source (Join-Path $root 'benchmark\tests\test_sample.py')
        if ($LASTEXITCODE -ne 0) { throw 'Benchmark sample test failed.' }
        $lupa = $true
    }
} else { Write-Host 'Python checks skipped: Python 3 not found.' }
$bundledMpv = Join-Path $root 'tools\mpv\mpv.exe'
function Invoke-MpvLuaTest([string]$scriptPath, [string]$label) {
    $tag = [Guid]::NewGuid().ToString('N')
    $outFile = Join-Path ([IO.Path]::GetTempPath()) ("lowtube-lua-" + $tag + ".out")
    $errFile = Join-Path ([IO.Path]::GetTempPath()) ("lowtube-lua-" + $tag + ".err")
    $args = '--no-config --vo=null --ao=null --no-terminal --idle=yes --load-scripts=no "--script=' + $scriptPath + '"'
    $proc = Start-Process -FilePath $bundledMpv -ArgumentList $args -WorkingDirectory $root -NoNewWindow -PassThru -RedirectStandardOutput $outFile -RedirectStandardError $errFile
    try {
        [void]$proc.Handle
        if (-not $proc.WaitForExit(15000)) {
            if (-not $proc.HasExited) {
                & (Join-Path $env:WINDIR 'System32\taskkill.exe') /PID $proc.Id /T /F | Out-Null
            }
            throw "$label timed out after 15 seconds."
        }
        $proc.WaitForExit()
        $outText = if (Test-Path -LiteralPath $outFile) { [IO.File]::ReadAllText($outFile).TrimEnd() } else { '' }
        $errText = if (Test-Path -LiteralPath $errFile) { [IO.File]::ReadAllText($errFile).TrimEnd() } else { '' }
        if ($outText) { Write-Host $outText }
        if ($errText) { Write-Host $errText }
        if ($proc.ExitCode -ne 0) { throw "$label failed (exit $($proc.ExitCode))." }
    } finally {
        if ($proc -ne $null) {
            try {
                if (-not $proc.HasExited) {
                    & (Join-Path $env:WINDIR 'System32\taskkill.exe') /PID $proc.Id /T /F | Out-Null
                }
            } catch { }
            $proc.Dispose()
        }
        Remove-Item -LiteralPath $outFile, $errFile -Force -ErrorAction SilentlyContinue
    }
}
# test_seek_guard.py does not cover SponsorBlock, subtitles, chapters or menus, so this suite runs with or without lupa.
if (Test-Path -LiteralPath $bundledMpv) {
    Invoke-MpvLuaTest (Join-Path $root 'tests\test_lowtube_lua.lua') 'Offline Lua regression checks'
} elseif ($lupa) {
    & $python.Source (Join-Path $root 'tests\run_lowtube_lua.py')
    if ($LASTEXITCODE -ne 0) { throw 'Offline Lua regression checks failed.' }
} else {
    Write-Host 'Player Lua checks skipped: install optional requirements-dev.txt dependencies or bundled tools/mpv/mpv.exe.'
}
$oscLuaTest = Join-Path $root 'tests\test_osc_lua.lua'
if ((Test-Path -LiteralPath $bundledMpv) -and (Test-Path -LiteralPath $oscLuaTest)) {
    Invoke-MpvLuaTest $oscLuaTest 'Offline OSC Lua regression checks'
} else {
    Write-Host 'OSC Lua check skipped: bundled tools/mpv/mpv.exe or tests/test_osc_lua.lua not found.'
}
Write-Host 'Checks completed. Windows playback/GPU performance and long benchmarks are separate manual validations.'
