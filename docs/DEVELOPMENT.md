# Development Guide

LowTube targets Windows 10/11 x64 using **Windows PowerShell 5.1** and **.NET Framework 4.8** (`%WINDIR%\Microsoft.NET\Framework64\v4.0.30319\csc.exe`). No Visual Studio solution or `dotnet` SDK is required.

## Build

Compile all four first-party executables (`LowTube.exe`, `LowTube.Benchmark.exe`, `LowTube.Hybrid.exe`, `LowTube.Hybrid.Compare.exe`) together:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-All.ps1
```

Build only `LowTube.exe` (fast check; always run `Build-All.ps1` before testing or packaging):

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build.ps1
```

Keep source code **C# 5 compatible** (no string interpolation, `?.`, `nameof`, expression-bodied members, or tuples).

## Offline Verification

Run the full offline test suite (every check must pass; nothing is skipped when Python with `lupa` and `tools\mpv\mpv.exe` are installed; at least `2040` `PASS` lines with `mpv.exe` and without `lupa`):

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1
```

Independent suites run at the same time: half of the logical processors, at most 6; `-Jobs 1` runs them one by one. The output keeps a fixed order, all suites finish even if one fails, and the failed ones are named at the end. A suite must therefore use its own temporary folders, pipes and free ports.

What `Run-Checks.ps1` executes:
1. `tests\Test-VersionSource.ps1` (ensures the current `AppVersion.Current` value, also with a trailing `.0`, is not hardcoded in `src\` outside `AppVersion.cs`).
2. PowerShell AST checks for `Setup.ps1` and `scripts\Build-Release.ps1`.
3. Offline Setup checks: `tests\Test-SetupLock.ps1` (sandbox lock & rollback), `tests\Test-SetupRun.ps1` (the main block with stubbed downloads), `tests\Test-Installer.ps1`, `tests\Test-NodeSetup.ps1`.
4. `Build-All.ps1` (all 4 executables), then `tests\Test-SetupDependencies.ps1`, which reads the built `LowTube.exe`.
5. Compiled C# test suites: the 24 named in `$testNames` (`CoreTests`, `AppVersionTests`, `StartupFatalTests`, `StandaloneTests`, `ThemeTests`, `FeatureTests`, `GoogleTests`, `ContinuityTests`, `CheckpointTests`, `WorkerTransportTests`, `InnerTubeTests`, `InnerTubeReliabilityTests`, `VisiblePagingTests`, `SessionRefreshTests`, `StreamOpenTests`, `PlaybackSelectionTests`, `Stage0ExtractorTests`, `ResourceProfileTests`, `ChaptersAndShortcutsTests`, `PlayerPrewarmTests`, `TrackSelectionTests`, `FastInnerTubeTests`, `SponsorBlockTests`, `BenchPlanTests`), plus every `tests\*RegressionTests.cs`, which is found automatically. A new regression suite needs only that file name, not an entry in the script. `CoreTests` runs a second time with `--process-monitor`.
6. `tests\validate_localization.py` and `tests\test_worker_warm_node.py` (if Python 3 is on `PATH`).
7. Lua regression checks:
   - If Python package `lupa` is installed (`pip install --only-binary=:all: lupa`): runs `tests\test_seek_guard.py` and `benchmark\tests\test_sample.py`.
   - `tests\test_lowtube_lua.lua` runs in `tools\mpv\mpv.exe` if it exists, otherwise in `lupa` through `tests\run_lowtube_lua.py`.
   - If `tools\mpv\mpv.exe` exists: runs `tests\test_osc_lua.lua`.

Optional live Windows media checks (not part of default CI):

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1 -WindowsMedia
```

## Localization (EN / UK / RU)

All UI strings live in `src\I18n.cs` (English default, Ukrainian, Russian). Whenever adding or editing a key or format placeholder, run:

```powershell
python .\tests\validate_localization.py
```

Current baseline: `585` complete EN/UK/RU entries, `518` referenced keys, zero hardcoded Cyrillic captions in `src\`.

The audit follows `L.T`, `Ui.Label` and `Ui.Button`, plus the caption helpers and data tables listed in its `rules`. When you add another helper or table, add a rule; the audit fails if a rule matches nothing or if a catalog key is used outside the rules.

## Release Packaging

`scripts\Build-Release.ps1` reads the version from `src\AppVersion.cs`, stages the allowlist in `scripts\Standalone-Files.txt` (including the `docs\README_EN|UK|RU.txt` guides behind **Open instructions**), builds **Standard** and/or **Full Offline** ZIP archives, verifies `vulkan-1.dll` SHA-256, runs relocation smoke checks, and emits `SHA256SUMS.txt` and `release-summary.json` into `%TEMP%\LowTube-release-out` (must be run in 64-bit Windows PowerShell 5.1).

```powershell
# Default: both Standard and Full archives
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\scripts\Build-Release.ps1

# Reuse an existing local tools directory or full ZIP (offline packaging)
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\scripts\Build-Release.ps1 -ReuseToolsFrom .\tools

# Common flags: -Mode Standard|Full|All  -OutputDir <path>  -IncludeBenchmark  -SkipSmoke
```

### Publishing

1. Set the version in `src\AppVersion.cs`, add a `## X.Y.Z` section to `Change_log.txt`, and merge into `lowtube-main`.
2. Push an annotated tag. Its first line becomes the release title:

```powershell
git tag -a vX.Y.Z -m "LowTube vX.Y.Z — Short summary"
git push origin vX.Y.Z
```

`.github/workflows/release.yml` then unpacks the components of the previous Full package after a SHA-256 check, updates `yt-dlp` with `Setup.ps1 -YtDlpOnly`, runs `Run-Checks.ps1` with them, builds both packages and publishes the GitHub Release with the notes from `Change_log.txt`. To ship newer `mpv`, FFmpeg or Node.js, publish a local build by hand. A published release is never changed. If a run failed, use **Re-run jobs**, or **Run workflow** with the tag.

## Notes

- To run anything that touches user data, set `USERPROFILE` to a scratch folder that contains `AppData\Local`. Setting `LOCALAPPDATA` does not redirect `Paths.Data`.
- Offline suites must pass without `tools\` and on a busy 2-core runner. A test that blocks pool threads calls `Program.ReserveWorkerThreads`. A test that waits with `Application.DoEvents` for UI continuations sets `WindowsFormsSynchronizationContext.AutoInstall = false` first; otherwise `DoEvents` removes the UI context and they run on pool threads.
- Offline checks and unit tests do not validate real D3D11VA/DXVA2/OpenGL rendering or live YouTube behavior. Test playback changes manually on target Windows hardware.
- Never commit user data, cookies, saved browser sessions, `tools\`, `_local_artifacts\`, compiled binaries, or release archives.
