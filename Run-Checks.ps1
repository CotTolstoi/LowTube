param([switch]$WindowsMedia,[int]$Jobs = 0)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
# Suites are separate programs with their own temporary folders. Half of the logical processors, so that timing checks stay reliable.
if ($Jobs -lt 1) { $Jobs = [Math]::Max(1, [Math]::Min(6, [int][Math]::Floor([Environment]::ProcessorCount / 2))) }
$powerShell = Join-Path $env:WINDIR 'System32\WindowsPowerShell\v1.0\powershell.exe'
$console = [Console]::OutputEncoding
$utf8 = New-Object Text.UTF8Encoding($false)

function New-Check([string]$Name, [string]$File, [string]$Arguments, [int]$Seconds = 600, $Encoding = $console) {
    [pscustomobject]@{ Name=$Name; File=$File; Arguments=$Arguments; Seconds=$Seconds; Encoding=$Encoding; Process=$null; Clock=$null; Out=''; Err=''; Error='' }
}
function New-ScriptCheck([string]$Name) {
    New-Check $Name $powerShell ('-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + (Join-Path $root ('tests\' + $Name)) + '"')
}
# The log of a GitHub run needs a sign-in, its annotations do not: show there what failed.
function Write-Annotation($Check) {
    if ($env:GITHUB_ACTIONS -ne 'true') { return }
    $lines = @(foreach ($file in $Check.Out,$Check.Err) { [IO.File]::ReadAllLines($file, $Check.Encoding) | Where-Object { $_.Trim() -and $_ -notmatch '^PASS' } })
    $text = (@("$($Check.Name): $($Check.Error)") + @($lines | Select-Object -Last 15)) -join "`n"
    Write-Host ('::error title=Check failed::' + $text.Replace('%','%25').Replace("`r",'%0D').Replace("`n",'%0A'))
}
# Runs all checks, at most $Jobs at once, prints their output in the given order and then fails if any of them failed.
function Invoke-Checks($Checks, [string]$FailureText) {
    $all = @($Checks)
    $next = 0
    $printed = 0
    $failed = @()
    $times = @()
    try {
        while ($printed -lt $all.Count) {
            $running = @($all | Where-Object { $_.Process -and -not $_.Process.HasExited })
            foreach ($check in $running) {
                if ($check.Clock.Elapsed.TotalSeconds -gt $check.Seconds) {
                    $check.Error = "timed out after $($check.Seconds) seconds"
                    & (Join-Path $env:WINDIR 'System32\taskkill.exe') /PID $check.Process.Id /T /F | Out-Null
                }
            }
            while ($next -lt $all.Count -and @($all | Where-Object { $_.Process -and -not $_.Process.HasExited }).Count -lt $Jobs) {
                $check = $all[$next++]
                $check.Out = Join-Path ([IO.Path]::GetTempPath()) ('lowtube-check-' + [Guid]::NewGuid().ToString('N') + '.out')
                $check.Err = $check.Out + '.err'
                $check.Clock = [Diagnostics.Stopwatch]::StartNew()
                $start = @{ FilePath=$check.File; WorkingDirectory=$root; NoNewWindow=$true; PassThru=$true; RedirectStandardOutput=$check.Out; RedirectStandardError=$check.Err }
                if ($check.Arguments) { $start.ArgumentList = $check.Arguments }
                $check.Process = Start-Process @start
                [void]$check.Process.Handle # Keeps the exit code readable.
            }
            while ($printed -lt $all.Count -and $all[$printed].Process -and $all[$printed].Process.HasExited) {
                $check = $all[$printed++]
                $check.Process.WaitForExit()
                $times += [pscustomobject]@{ Name=$check.Name; Seconds=[int]($check.Process.ExitTime - $check.Process.StartTime).TotalSeconds }
                foreach ($file in $check.Out,$check.Err) {
                    $text = [IO.File]::ReadAllText($file, $check.Encoding).TrimEnd()
                    if ($text) { Write-Host $text }
                }
                if (-not $check.Error -and $check.Process.ExitCode -ne 0) { $check.Error = "exit $($check.Process.ExitCode)" }
                if ($check.Error) { $failed += "$($check.Name) ($($check.Error))"; Write-Host "FAILED: $($check.Name) ($($check.Error))"; Write-Annotation $check }
            }
            Start-Sleep -Milliseconds 50
        }
    } finally {
        foreach ($check in $all) {
            if (-not $check.Process) { continue }
            if (-not $check.Process.HasExited) { & (Join-Path $env:WINDIR 'System32\taskkill.exe') /PID $check.Process.Id /T /F | Out-Null }
            $check.Process.Dispose()
            Remove-Item -LiteralPath $check.Out,$check.Err -Force -ErrorAction SilentlyContinue
        }
    }
    Write-Host ('Slowest: ' + (($times | Sort-Object Seconds -Descending | Select-Object -First 5 | ForEach-Object { $_.Name + ' ' + $_.Seconds + ' s' }) -join ', '))
    if ($failed.Count) { throw ($FailureText + ': ' + ($failed -join ', ')) }
}

foreach ($relative in @('Setup.ps1','scripts\Build-Release.ps1')) {
    $tokens = $errors = $null
    [void][System.Management.Automation.Language.Parser]::ParseFile((Join-Path $root $relative), [ref]$tokens, [ref]$errors)
    if ($errors.Count) { throw ("PowerShell parser rejected " + $relative + ": " + ($errors -join '; ')) }
    Write-Host "PASS: PowerShell AST $relative"
}
Invoke-Checks @('Test-VersionSource.ps1','Test-SetupLock.ps1','Test-SetupRun.ps1','Test-Installer.ps1','Test-NodeSetup.ps1' | ForEach-Object { New-ScriptCheck $_ }) 'Setup checks failed'
& (Join-Path $root 'Build-All.ps1')
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$references = @('/reference:System.dll','/reference:System.Core.dll','/reference:System.Xml.dll','/reference:System.Security.dll','/reference:System.Drawing.dll','/reference:System.Windows.Forms.dll',('/reference:' + (Join-Path $root 'LowTube.exe')))
$testNames = @('CoreTests','AppVersionTests','StartupFatalTests','StandaloneTests','ThemeTests','FeatureTests','GoogleTests','ContinuityTests','CheckpointTests','WorkerTransportTests','InnerTubeTests','InnerTubeReliabilityTests','VisiblePagingTests','SessionRefreshTests','StreamOpenTests','PlaybackSelectionTests','Stage0ExtractorTests','ResourceProfileTests','ChaptersAndShortcutsTests','PlayerPrewarmTests','TrackSelectionTests','FastInnerTubeTests','SponsorBlockTests','BenchPlanTests')
$testNames += @(Get-ChildItem -LiteralPath (Join-Path $root 'tests') -Filter '*RegressionTests.cs' | Sort-Object Name | ForEach-Object { $_.BaseName })
if ($WindowsMedia) { $testNames += @('WindowsStreamOpenTests','WindowsPlayerStopTests') }
$compile = @()
# Reads the PE header of the freshly built LowTube.exe.
$checks = @(New-ScriptCheck 'Test-SetupDependencies.ps1')
foreach ($name in $testNames) {
    $source = if ($name -eq 'BenchPlanTests') { Join-Path $root 'benchmark\tests\PlanTests.cs' } else { Join-Path $root ('tests\' + $name + '.cs') }
    $output = Join-Path $root ('Test.' + $name + '.exe')
    $arguments = @('/nologo','/target:exe','/platform:x64','/codepage:65001',('/out:' + $output)) + $references
    if ($name -eq 'BenchPlanTests') { $arguments += '/reference:' + (Join-Path $root 'LowTube.Benchmark.exe') }
    $arguments += $source
    $compile += New-Check $name $compiler (($arguments | ForEach-Object { '"' + $_ + '"' }) -join ' ')
    $checks += New-Check $name $output ''
    if ($name -eq 'CoreTests') { $checks += New-Check 'Native process monitor check' $output '--process-monitor' }
    if ($name -eq 'PlaybackSessionRegressionTests') { $checks += New-Check 'Queue session checks' $output '--queue' }
}
Invoke-Checks $compile 'Test compilation failed'
$python = Get-Command python -ErrorAction SilentlyContinue
$lupa = $false
function New-PythonCheck([string]$Name, [string]$Path) { New-Check $Name $python.Source ('-X utf8 "' + (Join-Path $root $Path) + '"') 600 $utf8 }
if ($python) {
    if ($WindowsMedia) { $checks += New-PythonCheck 'mpv HTTP range check' 'tests\test_http_ranges.py' }
    $checks += New-PythonCheck 'Localization audit' 'tests\validate_localization.py'
    $checks += New-PythonCheck 'Warm Node JSC checks' 'tests\test_worker_warm_node.py'
    & $python.Source -c "import importlib.util,sys;sys.exit(0 if importlib.util.find_spec('lupa') else 1)"
    if ($LASTEXITCODE -eq 0) {
        $checks += New-PythonCheck 'Player Lua regression checks' 'tests\test_seek_guard.py'
        $checks += New-PythonCheck 'Benchmark sample test' 'benchmark\tests\test_sample.py'
        $lupa = $true
    }
} else { Write-Host 'Python checks skipped: Python 3 not found.' }
$bundledMpv = Join-Path $root 'tools\mpv\mpv.exe'
function New-MpvLuaCheck([string]$Name, [string]$Path) {
    New-Check $Name $bundledMpv ('--no-config --vo=null --ao=null --no-terminal --idle=yes --load-scripts=no "--script=' + (Join-Path $root $Path) + '"') 60 $utf8
}
# test_seek_guard.py does not cover SponsorBlock, subtitles, chapters or menus, so this suite runs with or without lupa.
if (Test-Path -LiteralPath $bundledMpv) {
    $checks += New-MpvLuaCheck 'Offline Lua regression checks' 'tests\test_lowtube_lua.lua'
} elseif ($lupa) {
    $checks += New-PythonCheck 'Offline Lua regression checks' 'tests\run_lowtube_lua.py'
} else {
    Write-Host 'Player Lua checks skipped: install optional requirements-dev.txt dependencies or bundled tools/mpv/mpv.exe.'
}
if ((Test-Path -LiteralPath $bundledMpv) -and (Test-Path -LiteralPath (Join-Path $root 'tests\test_osc_lua.lua'))) {
    $checks += New-MpvLuaCheck 'Offline OSC Lua regression checks' 'tests\test_osc_lua.lua'
} else {
    Write-Host 'OSC Lua check skipped: bundled tools/mpv/mpv.exe or tests/test_osc_lua.lua not found.'
}
# By far the longest suites: started last, they would run alone at the end.
$long = 'PlaybackSessionRegressionTests','Queue session checks'
$checks = @($checks | Where-Object { $_.Name -in $long }) + @($checks | Where-Object { $_.Name -notin $long })
Invoke-Checks $checks 'Checks failed'
Write-Host 'Checks completed. Windows playback/GPU performance and long benchmarks are separate manual validations.'
