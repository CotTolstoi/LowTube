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

Run the full offline test suite (`1413` `PASS` checks locally when `tools\mpv\mpv.exe` is installed):

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1
```

What `Run-Checks.ps1` executes:
1. `tests\Test-VersionSource.ps1` (ensures no hardcoded `0.12.x` versions outside `src\AppVersion.cs`).
2. PowerShell AST checks for `Setup.ps1` and `scripts\Build-Release.ps1`.
3. `tests\Test-SetupLock.ps1` (offline sandbox lock & rollback check).
4. `Build-All.ps1` (all 4 executables).
5. 24 compiled C# test suites (`CoreTests`, `AppVersionTests`, `StartupFatalTests`, `StandaloneTests`, `ThemeTests`, `FeatureTests`, `GoogleTests`, `ContinuityTests`, `CheckpointTests`, `WorkerTransportTests`, `InnerTubeTests`, `InnerTubeReliabilityTests`, `VisiblePagingTests`, `SessionRefreshTests`, `StreamOpenTests`, `PlaybackSelectionTests`, `Stage0ExtractorTests`, `ResourceProfileTests`, `ChaptersAndShortcutsTests`, `PlayerPrewarmTests`, `TrackSelectionTests`, `FastInnerTubeTests`, `SponsorBlockTests`, `BenchPlanTests`).
6. `tests\validate_localization.py` and `tests\test_worker_warm_node.py` (if Python 3 is on `PATH`).
7. Lua regression checks:
   - If Python package `lupa` is installed (`pip install --only-binary=:all: lupa`): runs `tests\test_seek_guard.py` and `benchmark\tests\test_sample.py`.
   - Otherwise, if `tools\mpv\mpv.exe` exists: runs `tests\test_lowtube_lua.lua`.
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

Current baseline: `575` complete EN/UK/RU entries, `428` referenced keys, zero hardcoded Cyrillic captions in `src\`.

## Release Packaging

`scripts\Build-Release.ps1` reads the version from `src\AppVersion.cs`, stages the allowlist in `scripts\Standalone-Files.txt`, builds **Standard** and/or **Full Offline** ZIP archives, verifies `vulkan-1.dll` SHA-256, runs relocation smoke checks, and emits `SHA256SUMS.txt` and `release-summary.json` into `%TEMP%\LowTube-release-out` (must be run in 64-bit Windows PowerShell 5.1).

```powershell
# Default: both Standard and Full archives
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\scripts\Build-Release.ps1

# Reuse an existing local tools directory or full ZIP (offline packaging)
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\scripts\Build-Release.ps1 -ReuseToolsFrom .\tools

# Common flags: -Mode Standard|Full|All  -OutputDir <path>  -IncludeBenchmark  -SkipSmoke
```

## Notes

- Offline checks and unit tests do not validate real D3D11VA/DXVA2/OpenGL rendering or live YouTube behavior. Test playback changes manually on target Windows hardware.
- Never commit user data, cookies, saved browser sessions, `tools\`, `_local_artifacts\`, compiled binaries, or release archives.
