# LowTube

LowTube is a lightweight native YouTube client for Windows, designed to stay usable on older x64 PCs. The stable desktop application is written in C# 5 and Windows Forms for .NET Framework 4.8.

The main line in this repository is LowTube **0.12.4**. Experimental interface and platform work lives on separate branches and is not part of the stable Windows release.

## Features

- Browse YouTube search, recommendations, subscriptions, channels, playlists, history, and Shorts.
- Use InnerTube for catalogue data and yt-dlp to resolve playable media streams and downloads.
- Play video and audio-only streams in mpv with quality, codec, frame-rate, buffering, and recovery settings.
- Keep a local queue, watch history, subscriptions, playlists, and playback position.
- Import a YouTube session locally from a supported browser profile or cookies file.
- Use English, Ukrainian, or Russian, with light and dark themes.
- Run the experimental CPU/GPU decoding tools separately from normal playback.

YouTube changes can affect catalogue access and stream extraction. Saved sessions and application data stay in the user's local profile; do not upload browser cookies, session files, OAuth credentials, or `%LOCALAPPDATA%\LowTube`.

## Install and run

On Windows 10 x64 with .NET Framework 4.8:

1. Extract the Windows x64 release ZIP, or get the [project source](https://github.com/CotTolstoi/LowTube/tree/lowtube-main).
2. Run `SETUP.cmd` for the Standard ZIP or source checkout. The Full ZIP already includes the runtime and can skip this step. Setup downloads and verifies the media and JavaScript runtime dependencies. Setup generates a local `tools/versions.json` with installed versions and SHA-256 digests. Git ignores this manifest. Setup builds the app from source when a prebuilt EXE is absent.
3. Run `START.cmd`.

The large third-party tools are not stored in this source tree. Setup needs an internet connection. User settings, cookies, sessions, history, and downloads are stored outside the project under `%LOCALAPPDATA%\LowTube`.

## Build and checks

Use Windows PowerShell 5.1 and the .NET Framework 4.8 compiler:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-All.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1
```

`Build-All.ps1` builds the four first-party executables together. `Run-Checks.ps1` builds and runs the automated checks; optional Lua checks are skipped if Lupa is unavailable. Real playback, audio output, GPU decoding, and older GPU drivers require separate Windows runtime validation.

From a source checkout, build Standard and Full release ZIPs with Windows PowerShell 5.1:

```powershell
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\scripts\Build-Release.ps1
```

The default output is `%TEMP%\LowTube-release-out`. Full packaging needs internet access for publisher-verified dependencies and checks the relocated bundle before publishing ZIPs, a SHA-256 manifest, and a JSON summary to the output folder.

Useful launchers:

- `START.cmd` — LowTube desktop app.
- [`benchmark/BENCHMARK.cmd`](benchmark/BENCHMARK.cmd) — playback configuration benchmark.
- [`hybrid/HYBRID_EXPERIMENT.cmd`](hybrid/HYBRID_EXPERIMENT.cmd) and [`hybrid/HYBRID_BENCHMARK.cmd`](hybrid/HYBRID_BENCHMARK.cmd) — experimental decoding tools.
- [`scripts/`](scripts/) — Node.js preflight, playback diagnostics and yt-dlp update launchers.

## Project notes

- The application targets Windows 10 x64. Windows 7, Linux, and Android are not supported by this stable desktop branch.
- The YouTube catalogue client uses internal InnerTube endpoints, which may change without notice.
- Browser session import is local. Never commit cookies, session files, OAuth secrets, local diagnostics, build outputs, or downloaded dependencies.
- See [Ukrainian guide](docs/README_UK.txt), [hardware modes](docs/HARDWARE_MODES.md), and `handoff/` for more details and validation notes.

## License

LowTube is distributed under the MIT License. See [LICENSE.txt](LICENSE.txt). Third-party tools retain their own licenses; see [SOURCES.md](SOURCES.md).
- See [Change_log.txt](Change_log.txt) for release history.
