# LowTube Architecture (`v1.7.2`)

LowTube is a native Windows x64 YouTube desktop client written in C# 5 / .NET Framework 4.8 Windows Forms (`LowTube.exe`). It ships with zero Electron, WebView, or Chromium runtime overhead and targets Windows 10/11 x64 including legacy x86_64 CPUs without AVX/AVX2 (primary test machine: ASUS X71SL, Intel Core 2 Duo T9600, GeForce 9300M GS, 4 GB DDR2).

This document replaces the legacy `handoff/ARCHITECTURE.md` snapshot.

## System Map

```text
+-------------------------------------------------------------------+
| LowTube.exe (C# 5 / .NET 4.8 WinForms, x64)                       |
|                                                                   |
|  UI & Theme       MainForm, VideoGrid (owner-drawn + 128-LRU),    |
|                   MiniPlayerBar, Ui, Theme, I18n (EN/UK/RU),      |
|                   VideoSettingsForm, EqualizerForm, DownloadForm  |
|                                                                   |
|  Catalog & Auth   InnerTube (key-skipping + progressive),         |
|                   InnerTubeJson, InnerTubeFailures, FeedCache,    |
|                   BackgroundFeeds, LocalFeeds, ContentFeeds,      |
|                   Paging, SavedSession, BrowserDiscovery          |
|                                                                   |
|  Local State      UserData, SingleInstance                        |
|                                                                   |
|  Extraction       Core (Backend/FormatPicker), Stage0Extractor,   |
|                   FormatCache, ExtractorRuntime,                  |
|                   StreamContinuity, StreamOpenRecovery            |
|                                                                   |
|  Player Control   Player, PlayerIpc, PlayerTuning, Chapters,      |
|                   SponsorBlock (opt-in IPC), ResourceProfiles,    |
|                   PlaybackWrites, PlaybackLibrary, PlaybackTrace, |
|                   ProcessJob                                      |
+------------------------+-----------------------+------------------+
                         |                       |
   newline-delimited     |                       |  Windows named-pipe
   stdin/stdout JSON     v                       v  JSON IPC + script-message
+--------------------------------+  +-------------------------------+
| yt-dlp-worker.py               |  | mpv.exe (baseline x86_64)     |
| embedded CPython + yt-dlp      |  | player/lowtube.lua (MIT)      |
| (no-js fast path -> warm       |  | player/lowtube_osc.lua (GPLv2)|
|  Node.js JSC; guest -> saved)  |  | idle maintainer + vo=gpu      |
+--------------------------------+  +-------------------------------+
```

Companion executables built in the same pass via `Build-All.ps1` (all reference `LowTube.exe`):
- `LowTube.Benchmark.exe` (`benchmark/`): isolated playback measurement runner.
- `LowTube.Hybrid.exe` (`hybrid/Hybrid.cs`): experimental two-GOP FFmpeg-to-mpv YUV4MPEG2 pipeline.
- `LowTube.Hybrid.Compare.exe` (`hybrid/Compare.cs`): side-by-side playback comparison harness.

## Key Modules

| Layer | Files | Responsibility |
|---|---|---|
| Core & JSON | `src/Core.cs`, `src/JsonCodec.cs`, `src/AppVersion.cs`, `src/ResourceProfiles.cs` | Settings/models, `Eco`/`Balanced`/`Performance`/`Custom` resource profiles, bounded JSON codec with zero-`StringBuilder` fast-path and `DeserializeSkipping<T>` (no `System.Web.Extensions`), format picking, `ProcessJob` runner, single version source (`1.7.2`). |
| UI & Localization | `src/MainForm.cs`, `src/ListNavigation.cs`, `src/VideoGrid.cs`, `src/MiniPlayerBar.cs`, `src/Ui.cs`, `src/Theme.cs`, `src/I18n.cs` | Single-window browsing, in-memory Back history (10 lists) and list reload, owner-drawn card/list grid with hover pills and profile-aware thumbnail concurrency (`2`/`4`), unified bottom audio/video bar, Light/Dark themes, EN/UK/RU catalogs. |
| Video page | `src/VideoDetails.cs`, `src/VideoInfoForm.cs` | "About video" window, comments and similar videos from the InnerTube `next` endpoint; every request follows a user action and has its own cancellation, outside `MainForm.Work` |
| InnerTube Catalog | `src/InnerTube.cs`, `src/InnerTubeJson.cs`, `src/InnerTubeFailures.cs`, `src/Paging.cs` | Direct HTTP catalog with key-skipping `ListSkipKeys` parsing, zero-serialization live-badge checks, `60`-min config TTL, authenticated warmup, progressive first-batch list delivery (`onPartial`), continuation paging, 5000-entry sliding windows, shared 429/503 cooldown (HTTP only; no polling timers). |
| Local State & Auth | `src/SavedSession.cs`, `src/BrowserDiscovery.cs`, `src/PlaybackLibrary.cs`, `src/LibraryFeatures.cs`, `src/LibraryBackup.cs`, `src/WorkspaceFeatures.cs` | DPAPI-encrypted local browser session import, resume positions, watch queue (shuffle, repeat), local playlists, library export/import, subscriptions, history in `%LOCALAPPDATA%\LowTube`. |
| Data Safety | `src/UserData.cs`, `src/SingleInstance.cs` | Loading of user files that never turns a failed read into an empty list, damaged-file copies, user notices; one window per data folder and Windows session. |
| Extraction & Continuity | `src/Stage0Extractor.cs`, `src/ExtractorRuntime.cs`, `src/FormatCache.cs`, `src/StreamOpenRecovery.cs`, `src/StreamContinuity.cs`, `src/ContinuityModels.cs`, `yt-dlp-worker.py` | Thin C# `no-JS` Stage 0 fast path (`VISIONOS` + circuit breaker), persistent warm `yt-dlp` worker with lazy warm Node.js JSC provider fallback, bounded fresh-link retry on initial stream-open failure, mid-playback recovery budget. |
| Player & IPC | `src/Player.cs`, `src/PlayerIpc.cs`, `src/PlayerTuning.cs`, `src/Chapters.cs`, `src/TrackSelection.cs`, `src/SponsorBlock.cs`, `src/PlaybackWrites.cs`, `player/lowtube.lua`, `player/lowtube_osc.lua` | Persistent idle `mpv` maintainer, named-pipe JSON IPC, file-local `lavf://`, `audio-files`, `sub-files`, and `chapters-file` (`FFMETADATA1`) options, live `lowtube-subtitle` switching, optional non-blocking k-anonymity SponsorBlock (`lowtube-sponsorblock` IPC + event-driven Lua skip), session-aware Stop/Close, custom flat-ASS OSC. |
| Downloads & Updates | `src/DownloadManager.cs`, `src/DownloadForm.cs`, `src/DownloadFiles.cs`, `src/PlaylistDownload.cs`, `src/UpdateCheck.cs` | One download at a time, playlists as separate jobs, final file path reported by `yt-dlp`, optional SRT in a separate run after the video, manual GitHub version check. |
| Media keys | `src/MediaKeys.cs` | `RegisterHotKey` for four keys, held only while sound plays without a video window and only when enabled |
| yt-dlp update | `src/ExtractorUpdate.cs`, `Setup.ps1 -StageYtDlp` | Setup prepares and verifies `tools/yt-dlp.new`; after a test video the folders are swapped under `ExtractorRuntime.Hold`; `tools/yt-dlp.previous` is the way back |
| Slow playback | `src/SlowPlayback.cs` | Reads ordinary playback samples; at least 60 % of the frames lost over 20 s of plain playback offers a lower quality once per video |
| Prepared player | `yt-dlp-worker.py` (`PreparedPlayerStore`) | Solver form of YouTube's player code in `player-cache`, with a checksum, at most three files; a file that fails is dropped and prepared anew |
| Diagnostics | `src/StartupTrace.cs`, `src/PlaybackTrace.cs` | Sanitized local logs (`startup.txt`, `playback-debug*.txt`) without URLs/cookies/tokens. |

## Hard Engineering Invariants

- **Zero browser engine:** No Electron, WebView2, or Chromium dependencies. Compile directly with .NET Framework 4.8 `csc.exe` (C# 5 only).
- **Zero child controls in `VideoGrid`:** `VideoGrid.Controls.Count == 0` (enforced by `tests/ThemeTests.cs`). Cards, hover quick actions (`Audio`, `Queue+`, `Download`), and circular channel avatars are owner-drawn in `OnPaint`.
- **Bounded avatar cache:** `ChannelAvatarCache` holds at most `128` circular `Bitmap` entries using LRU eviction with deterministic FNV-1a monogram fallbacks.
- **No extra IPC polling timers:** `Player.cs` observes `volume`, `mute`, `fullscreen`, and `pause` via `mpv` `observe_property` plus Lua `script-message` callbacks (`lowtube-stop`, `lowtube-next-request`, `lowtube-sponsorblock`, etc.); SponsorBlock skipping observes `time-pos` directly in `player/lowtube.lua`. Do not add polling loops or continuous `yt-dlp` polling.
- **User data is never replaced after a failed read:** Load files the user would miss with `UserData.Load`, not `Json.Load` (disposable caches only). A damaged file is moved to `<name>.damaged-<UTC time>`; a file that stays locked is marked unread, and `Json.Save`/`SaveDurable` refuse to write it (`UnreadDataException`). Use `strict` when the loaded list is edited and written straight back.
- **Single instance:** `Program.Main` takes `SingleInstance` before any user data is loaded. A second launch asks the first window to come forward and exits.
- **TLS 1.2:** `InnerTubeClient.ConfigureHttpDefaults` sets `ServicePointManager.SecurityProtocol` to `Tls12` for all in-process HTTPS. Do not switch it to `SystemDefault`, which does not work in this build.
- **OSC transport:** The host owns the queue. OSC Previous restarts the current seekable video, and Next sends `lowtube-next-request`. Next chapter in the last chapter also sends it, because `add chapter 1` there would end the file.
- **Window-shrink floor:** `Player.SmallestFit` (at most 480x270) keeps `mpv` from collapsing the window. It is lower for a small window, so that shapes from 1:1 to 21:9 change only one side of it. `HasUsableWindowSize` decides which sizes are saved.
- **Remembered window size:** `WindowSizeWatch` saves only sizes that the user gave to the window; the next video is fitted into the saved size. It is read once a second, never while an edge is held (`Player.WindowBeingDragged`). `lowtube.lua` also reports the size (`lowtube-window-size`) right before `mpv` sizes the window for the next video.
- **Reusable `mpv` and session isolation:** Closing the player window invokes `lowtube-stop` and keeps the idle `mpv` process alive. External audio and subtitles use file-local `audio-files` and `sub-files` in `loadfile`/`on_load`, never global runtime options. `ontop` and `border` belong to the window, not to a file: they are set with `set_property` and must not be added to the `loadfile` options.
- **Child-process ownership:** All spawned `mpv`, `yt-dlp`, and FFmpeg processes attach to `ProcessJob` with bounded buffers, timeouts, and cancellation.
- **Low-end hardware target:** Baseline x86_64 binaries only (no AVX/AVX2 / `x86_64-v3`). Never treat a requested `hwdec` mode as verified actual hardware decoding; read `hwdec-current`.
