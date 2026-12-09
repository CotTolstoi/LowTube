<p align="center">
  <img src="docs/screenshots/banner.png" alt="LowTube — Native Windows x64 YouTube Client" width="100%">
</p>

<h1 align="center">LowTube</h1>

<p align="center">
  A lightweight native Windows x64 YouTube desktop client built in C# 5 and .NET Framework 4.8 WinForms with <code>mpv</code> and <code>yt-dlp</code> — engineered for low-end and legacy hardware with zero Electron or Chromium overhead.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/platform-Windows%20x64-0078D4?style=flat-square" alt="Platform: Windows x64">
  <img src="https://img.shields.io/badge/stack-C%23%20%2F%20.NET%204.8-512BD4?style=flat-square" alt="Stack: C# / .NET 4.8">
  <img src="https://img.shields.io/badge/player-mpv%20%2B%20Lua%20IPC-2D882D?style=flat-square" alt="Player: mpv + Lua IPC">
  <img src="https://img.shields.io/badge/checks-615%20offline%20pass-2E7D32?style=flat-square" alt="Checks: 615 offline pass">
  <img src="https://img.shields.io/badge/license-MIT-444444?style=flat-square" alt="License: MIT">
</p>

---

## Interface Showcase

<p align="center">
  <img src="docs/screenshots/main-dark.png" alt="LowTube Dark Theme — Cards View" width="100%">
</p>

| Light Theme (List View) | Native `mpv` Playback + Custom OSC | Hardware & Performance Controls |
|---|---|---|
| ![LowTube Light Theme List View](docs/screenshots/main-light.png) | ![LowTube mpv Playback Window](docs/screenshots/player-mpv.png) | ![LowTube Video & Hardware Settings](docs/screenshots/settings-hardware.png) |
| High-contrast Light theme (`>= 4.5:1` WCAG button/text contrast), live resolution/codec/FPS filters, and dense table browsing. | Reused `mpv` window over JSON named-pipe IPC with custom Lua OSC (`player/lowtube_osc.lua`) and bounded demuxer cache. | Per-session resolution, H.264/30 FPS policy, hardware decoder (`dxva2` / `d3d11va` / `nvdec`), renderer, and buffer tuning. |

---

## Engineering Highlights

- **Zero browser engine:** Native WinForms desktop client (`~756 KB` `LowTube.exe`, `~341 KB` Standard release ZIP) paired with a direct InnerTube HTTP client for search, recommendations, subscriptions, and channel feeds.
- **Low-latency extraction pipeline:** Persistent warm Python/`yt-dlp` worker (`worker; no-js` guest-fast path, measured `~1.5 s` cold extraction) with in-memory format caching, opt-in media authentication (`AuthMedia = false` by default), and Node.js JS-challenge fallback.
- **Reusable `mpv` JSON IPC & custom Lua runtime:** Single reused `mpv` process controlled via named-pipe JSON IPC, tuned `lavf://` range requests (`8 MiB`), bounded external audio-track verification retry (up to 4 checks / `300 ms`), and a custom Lua fragmented-MP4 backward-seek reload guard (`lowtube-seek-reload`) working around FFmpeg `mov.c` stalls.
- **Disk & UI discipline for legacy PCs:** Coalesced `watched.json` writes with 5-second `resume.json` checkpoints, sanitized early-startup diagnostics (`startup.txt`, `playback-debug.txt`), real High-DPI scaling (`AutoScaleDimensions` + `.NET 4.8` `EnableWindowsFormsHighDpiAutoResizing`), Light/Dark themes verified to WCAG `>= 4.5:1` contrast, and complete EN/UK/RU localization.
- **Repeatable release engineering:** Single-source versioning (`src/AppVersion.cs`, current `0.12.5`), lock-guarded `Setup.ps1` with tools rollback, SHA-256-verified bundled LunarG `vulkan-1.dll`, relocation smoke tests, and `615` automated offline checks.

---

## Architecture Overview

```mermaid
flowchart LR
    UI["WinForms UI<br/>(C# 5 / .NET 4.8)"] --> IT["InnerTube HTTP Client<br/>(Search, Feeds, Channels)"]
    UI --> EXT["Warm yt-dlp Worker / CLI<br/>(no-js fast path + Node.js fallback)"]
    EXT --> MPV["mpv JSON Named-Pipe IPC<br/>(+ player/lowtube.lua & lowtube_osc.lua)"]
    UI --> MPV
    UI --> STORE["Local JSON Store & Sanitized Diagnostics<br/>(%LOCALAPPDATA%\\LowTube)"]
```

---

## Download & Quick Start

Requires **Windows 10/11 x64** and **.NET Framework 4.8**.

| Package | Size | Setup | Best For |
|---|---:|---|---|
| **Standard ZIP** (`LowTube-0.12.5-win-x64.zip`) | `~341 KB` | Unzip and run `SETUP.cmd` once (downloads & SHA-256-verifies `yt-dlp`, `mpv`, `FFmpeg`, `Node.js 22`, and LunarG Vulkan runtime) | Minimal download when internet access to upstream tool hosts is available |
| **Full Offline ZIP** (`LowTube-0.12.5-win-x64-full.zip`) | `~195 MB` | Unzip anywhere and launch `LowTube.exe` or `START.cmd` directly (zero setup required) | Portable installs or networks where upstream dependency downloads are blocked |

**Source checkout quick start:**

1. Clone or extract the repository on Windows x64.
2. Run `SETUP.cmd` to download and verify the runtime tools into `tools/` (gitignored; generates local `tools/versions.json`).
3. Launch `START.cmd` (or `LowTube.exe`).

User settings, cookies, sessions, history, and downloads stay outside the repository under `%LOCALAPPDATA%\LowTube`. Do not upload `cookies.txt`, session files, OAuth secrets, or `%LOCALAPPDATA%\LowTube`.

---

## Player Controls & Diagnostics

| Key / Action | Behavior |
|---|---|
| `Space` | Pause / resume playback |
| `F` | Toggle fullscreen |
| `N` | Play next item in watch queue |
| `F4` / Right-click | Open quick Video Settings overlay (`height`, `H.264`, `<=30 FPS`, `speed`, `ontop`) |
| `I` / `Shift+I` | Toggle `mpv` playback statistics |
| `F8` | Record a sanitized playback diagnostic marker |

- **Startup & error logs:** Early-startup and sanitized stream diagnostics are written to `%LOCALAPPDATA%\LowTube\startup.txt` with signed URLs and private headers stripped.
- **Opt-in verbose playback trace:** Set `LOWTUBE_PLAYBACK_DEBUG=1` before launching `LowTube.exe` to record bounded `mpv` property samples into `playback-debug.txt`.

---

## Build, Verification & Release Packaging

Requires Windows PowerShell 5.1 and .NET Framework 4.8 (`csc.exe`):

```powershell
# Compile LowTube.exe (/warnaserror, x64)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build.ps1

# Compile all four first-party executables (App, Benchmark, Hybrid, Hybrid.Compare)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-All.ps1

# Run full automated build + test + localization verification suite
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1
```

To build both **Standard** and **Full Offline** release ZIPs (with relocation smoke verification and `SHA256SUMS.txt` into `%TEMP%\LowTube-release-out` by default):

```powershell
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\scripts\Build-Release.ps1
```

> [!NOTE]
> `Run-Checks.ps1` runs all compiled C#, PowerShell, and Python localization checks offline (skipping the optional `lupa` Lua sampler if `requirements-dev.txt` is not installed). Real audio/GPU playback and older driver behavior require live Windows hardware validation.

---

## Documentation & License

- [Release History (`Change_log.txt`)](Change_log.txt)
- [Ukrainian User Guide (`docs/README_UK.txt`)](docs/README_UK.txt) · [Hardware Modes (`docs/HARDWARE_MODES.md`)](docs/HARDWARE_MODES.md)
- [Third-Party Notices (`SOURCES.md`)](SOURCES.md)
- **License:** Distributed under the [MIT License](LICENSE.txt). Bundled third-party runtimes (`mpv`, `FFmpeg`, `yt-dlp`, `Node.js`, LunarG Vulkan loader) retain their respective licenses.
