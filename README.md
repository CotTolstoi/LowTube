<p align="center">
  <img src="docs/screenshots/banner.png" alt="LowTube — Native Windows x64 YouTube Client" width="100%">
</p>

<h1 align="center">LowTube 1.7.1</h1>

<p align="center">
  A lightweight native Windows x64 YouTube desktop client built in C# 5 and .NET Framework 4.8 WinForms with <code>mpv</code>, InnerTube, and <code>yt-dlp</code> — engineered for low-end and legacy hardware with zero Electron or Chromium overhead.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/version-1.7.1-DC1E28?style=flat-square" alt="Version: 1.7.1">
  <img src="https://img.shields.io/badge/platform-Windows%20x64-0078D4?style=flat-square" alt="Platform: Windows x64">
  <img src="https://img.shields.io/badge/stack-C%23%205%20%2F%20.NET%204.8-512BD4?style=flat-square" alt="Stack: C# 5 / .NET 4.8">
  <img src="https://img.shields.io/badge/player-mpv%20%2B%20Lua%20IPC-2D882D?style=flat-square" alt="Player: mpv + Lua IPC">
  <img src="https://img.shields.io/badge/license-MIT-444444?style=flat-square" alt="License: MIT">
</p>

---

## Interface Overview

<p align="center">
  <img src="docs/screenshots/main-dark.jpg" alt="LowTube Dark Theme — Cards View" width="100%">
</p>

| Light Theme (List View) | Native `mpv` Playback + Custom OSC | Hardware & Performance Controls |
|---|---|---|
| ![LowTube Light Theme List View](docs/screenshots/main-light.jpg) | ![LowTube mpv Playback Window](docs/screenshots/player-mpv.jpg) | ![LowTube Video & Hardware Settings](docs/screenshots/settings-hardware.png) |
| High-contrast Light theme (`>= 4.5:1` WCAG button/text contrast), grouped 4-section sidebar (`YouTube`, `Local`, `Library`, `App`), and dense table or card browsing. | Reused `mpv` window over JSON named-pipe IPC with custom flat-ASS YouTube-style OSC (`player/lowtube_osc.lua`), click-to-pause, and `480x270` window-shrink protection. | Per-session resolution cap (`144p`–`2160p`), `H.264 only`, `<=30 FPS` policy, hardware decoder (`dxva2` / `d3d11va` / `nvdec`), renderer (`d3d11` / `opengl`), and buffer tuning. |

---

## Key Capabilities (`v1.7.1`)

- **Native WinForms desktop app (zero browser engine):** Single self-contained C# 5 / .NET Framework 4.8 executable (`LowTube.exe`) targeting Windows 10/11 x64 and legacy x86_64 CPUs without AVX/AVX2 requirements (tested on an Asus X71SL with Intel Core 2 Duo T9600 and 4 GB RAM).
- **Direct InnerTube catalog + resilient extraction:** Fast guest recommendations, search, local/YouTube subscriptions, channels, playlists, and history via HTTP InnerTube, paired with a thin C# `no-JS` Stage 0 fast path (`VISIONOS` + circuit breaker) and transparent fallback to the persistent warm Python/`yt-dlp` worker (`worker; no-js` with Node.js fallback and optional `guest-first -> saved` session escalation).
- **Owner-drawn cards & channel browsing:** Circular channel avatars backed by a bounded `128`-entry LRU bitmap cache with deterministic monogram fallbacks, zero per-card WinForms child controls, hover quick actions (`Audio`, `Queue+`, `Download`), right-click menu parity, and one-click channel opening from avatar or channel name.
- **Unified SoundCloud-style bottom mini-player:** Single bottom bar inside the main window (`Play/Pause`, `−10 s`, `+10 s`, `Next`, `Stop`, interactive seekbar, mute/volume slider, track info, contextual `Video` / `Player` / `Always on top`) handling both headless audio-only playback (`--vid=no`) and video remote control.
- **Resource profiles (`Eco` / `Balanced` / `Performance` / `Custom`):** Coordinated presets for feed cadence, preload, decode threads, and buffers with backward-compatible `settings.json` detection.
- **Video chapters & mini-player shortcuts:** File-local `chapters-file` (`FFMETADATA1` from `yt-dlp` and Stage 0 description timestamps) with session isolation and cleanup, plus `MiniPlayerBar` shortcuts (`Space`, `M`, `N`, `J`, `L`, `Alt+Left`/`Alt+Right`, focus-safe `Left`/`Right`) with zero polling timers.
- **Tuned reusable `mpv` & Lua pipeline:** Persistent idle `mpv` maintainer with backoff and in-flight reuse, named-pipe JSON IPC, bounded demuxer buffering, HLS/embedded stream recovery, external audio verification, fragmented-MP4 backward-seek reload guard (`player/lowtube.lua`), and clean Light/Dark High-DPI scaling across EN / UK / RU localizations.
- **Warm Node.js JSC provider:** Lazy persistent Node.js JavaScript challenge provider inside `yt-dlp-worker.py` (`--experimental-permission`, `--max-old-space-size=256`, bounded LRU `preprocessed_player` cache, 300 s idle exit, circuit breaker + stock `NodeJCP` fallback).
- **Subtitles (CC) & multi-audio track selection:** Sanitized Stage 0 + `yt-dlp` caption and audio-language extraction (`src/TrackSelection.cs`), file-local `sub-files` isolation, live `lowtube-subtitle` switching without video rebuffering, and windowed gear-menu pagination.
- **Fast InnerTube pipeline:** Key-skipping JSON parsing (`DeserializeSkipping<T>` + zero-`StringBuilder` string fast-path), zero-serialization live-badge checks, authenticated warmup with `60`-min config TTL, progressive first-batch rendering for Search / Recommendations / YouTube History, and profile-aware thumbnail concurrency (`2`/`4`).
- **List navigation, queue & library tools:** Back to the previous list without a new request, Refresh that keeps the old rows on failure, queue shuffle and repeat, `Play next`, search inside local playlists, and export/import of local playlists and channels as one file without account data.
- **Video page on request:** `About video` with description, views, date, chapters that seek, links that stay inside LowTube, and read-only comments loaded page by page; `Similar videos` as an ordinary list. Nothing is requested until it is opened.
- **Downloads & version check:** Whole playlists with a choice of videos, title, chapters and cover inside the file, optional human subtitles saved as SRT beside the video, `Open file`, and a manual `Check for updates` button that never downloads or installs anything.
- **yt-dlp update in the settings:** On request only; the new copy must read a test video before it replaces the current one, and the previous version can be restored with one press.
- **Optional SponsorBlock (off by default):** Privacy-preserving SHA-256 4-char k-anonymity segment lookup across 5 configurable categories (`sponsor`, `selfpromo`, `interaction`, `intro`, `outro`) with a `128`-entry, `30`-min in-memory LRU cache, circuit breaker, and event-driven one-shot Lua skipping with `safe_seeking` guard and fMP4 reload preservation.

---

## Quick Start

Requires **Windows 10/11 x64** and **.NET Framework 4.8**.

| Package | Setup | Best For |
|---|---|---|
| **Standard ZIP** (`LowTube-1.7.1-win-x64.zip`) | Extract and run `SETUP.cmd` once (downloads and SHA-256-verifies `mpv`, `yt-dlp` + embedded Python, `FFmpeg`, `Node.js 22`, and LunarG Vulkan runtime into `tools/`) | Minimal download when internet access to upstream release hosts is available |
| **Full Offline ZIP** (`LowTube-1.7.1-win-x64-full.zip`) | Extract anywhere and run `LowTube.exe` or `START.cmd` directly (zero downloads needed) | Portable USB / offline installs or constrained networks |

### Optional Browser Session & Hardware Notes

- **Guest by default:** Search, guest recommendations, local subscriptions, and local history work without signing in. YouTube account history, personal recommendations, and synced channel subscriptions require connecting a local browser session or `cookies.txt` in **Account**.
- **Media auth policy:** By default, playback uses cookie-free guest extraction first and escalates to a saved session only when YouTube requires sign-in. Downloads, and playback with the `Browser session` or `cookies.txt` modes, use the account only if you enable `Use this session for search, playback and downloads too` in **Account**.
- **Legacy / weak GPUs:** Prefer `d3d11` renderer with `auto` or `dxva2`/`d3d11va`, and use **H.264 only** / **≤30 FPS** on older GPUs (such as GeForce 9300M GS) that lack VP9/AV1 hardware decode.
- **Local user data:** Settings, history, queues, downloads, and sanitized diagnostics (`startup.txt`) live outside the repository in `%LOCALAPPDATA%\LowTube`. Never commit or share cookies, browser profiles, or session files.

---

## Controls & Shortcuts

| Surface | Input / Shortcut | Behavior |
|---|---|---|
| **Video canvas (`mpv`)** | Left-click canvas | Pause / resume playback (respects OSC hitboxes and drag threshold) |
| **Video canvas (`mpv`)** | Double-click / `F` | Toggle fullscreen without leaving playback unintentionally paused |
| **Video canvas (`mpv`)** | `Space` / `N` | Pause or play next item in Watch queue |
| **Video canvas (`mpv`)** | `F4` / Right-click | Open quick Video Settings menu (`height`, `H.264`, `≤30 FPS`, `speed`, `Always on top`, borderless) |
| **Video canvas (`mpv`)** | On-screen Previous / Next | Restart the current video / play the next item in Watch queue |
| **Video canvas (`mpv`)** | `I` / `Shift+I` · `F8` | Toggle `mpv` statistics · Record a sanitized diagnostic marker (only when started with `scripts\START_PLAYBACK_DEBUG.cmd` from a source checkout) |
| **Video cards and lists** | Double-click / `Enter` | Play video (`Audio`, `Queue+`, `Download` on top-right hover pills of cards; right-click for full menu) |
| **Video cards** | Click avatar or channel name | Open the creator's channel feed inside LowTube |
| **Main window** | `Backspace` / Back mouse button · `F5` | Return to the previous list · reload the open list |
| **Main window** | `Ctrl+L` / `Ctrl+F` | Move to the search box |
| **Main window** | `Ctrl+I` | Open `About video` for the selected video |
| **Bottom mini-player** | Click/drag seekbar · `Console` | Seek within track (disabled on live streams); toggle collapsible log console in footer |

---

## Build, Offline Verification & Packaging

Requires **Windows PowerShell 5.1** and **.NET Framework 4.8** (`csc.exe` x64):

```powershell
# Compile all four first-party executables (LowTube, Benchmark, Hybrid, Hybrid.Compare)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-All.ps1

# Run full offline C#, PowerShell, Python localization, High-DPI layout, and mpv Lua checks
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1
```

To build both **Standard** and **Full Offline** release archives with `SHA256SUMS.txt`, `vulkan-1.dll` SHA-256 verification, and relocation smoke checks into `%TEMP%\LowTube-release-out` (or pass `-ReuseToolsFrom <full.zip|tools-dir>` to package offline):

```powershell
powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File .\scripts\Build-Release.ps1
```

---

## Documentation, Third-Party Credits & License

- [Architecture (`docs/ARCHITECTURE.md`)](docs/ARCHITECTURE.md) · [Decisions (`docs/DECISIONS.md`)](docs/DECISIONS.md) · [Development (`docs/DEVELOPMENT.md`)](docs/DEVELOPMENT.md) · [Troubleshooting (`docs/TROUBLESHOOTING.md`)](docs/TROUBLESHOOTING.md) · [Roadmap, Ukrainian (`docs/ROADMAP_UK.md`)](docs/ROADMAP_UK.md)
- [Release History (`Change_log.txt`)](Change_log.txt) · [Ukrainian Guide (`docs/README_UK.txt`)](docs/README_UK.txt) · [Hardware Modes (`docs/HARDWARE_MODES.md`)](docs/HARDWARE_MODES.md) · [Third-Party Notices (`THIRD_PARTY_NOTICES.md`)](THIRD_PARTY_NOTICES.md) · [Sources (`SOURCES.md`)](SOURCES.md)
- Powered by [`mpv`](https://mpv.io/), [`yt-dlp`](https://github.com/yt-dlp/yt-dlp), [`FFmpeg`](https://ffmpeg.org/), [`Node.js`](https://nodejs.org/), and the LunarG Vulkan loader — each retained under its respective upstream license.
- **License:** Distributed under the [MIT License](LICENSE.txt).
