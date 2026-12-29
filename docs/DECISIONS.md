# Architecture Decision Records

Concise log of key decisions shipped in LowTube `v1.7.2`.

## ADR-001: C# 5 / .NET Framework 4.8 WinForms (no Electron, WPF, or .NET 8 runtime)
- **Decision:** Keep the desktop client as a single self-contained C# 5 / .NET Framework 4.8 x64 WinForms executable compiled with `csc.exe` (no `.sln`/`.csproj`, no NuGet packages, no `System.Web.Extensions`).
- **Why:** Minimal RAM footprint and instant startup on legacy hardware (Core 2 Duo T9600, 4 GB DDR2, Windows 10 x64 without AVX/AVX2). Eliminates browser-engine overhead and extra runtime installs.
- **Consequences:** All edits must stay C# 5 compatible. `Build-All.ps1` compiles `LowTube.exe`, `LowTube.Benchmark.exe`, `LowTube.Hybrid.exe`, and `LowTube.Hybrid.Compare.exe` together to prevent signature mismatches.

## ADR-002: Flat-ASS OSC (`player/lowtube_osc.lua`) with click-to-pause debounce
- **Decision:** Replace `mpv`'s built-in OSC with a customized flat-ASS fork of `mpv` `v0.41.0` `osc.lua` (`player/lowtube_osc.lua`, GPLv2+) featuring YouTube-style progress bar styling, a vector settings gear, and click-to-pause on the video canvas.
- **Why:** Keeps controls GPU-rendered inside the `mpv` window with zero WinForms overlay windows or IPC polling. To separate single-click pause from double-click fullscreen and borderless window dragging:
  - Drag threshold: `5` px; max click duration: `0.35` s. `mpv` starts its own window drag only after `6` px (`input-dragging-deadzone`), and a press canceled by that drag is not a click. The script never sends `begin-vo-dragging` itself: a second request interrupts the drag of a borderless window.
  - Single-click pause debounce: `0.20` s timeout (`mp.add_timeout`).
  - Double-click suppress window: `0.30` s; if a pause already fired within `0.40` s, it is toggled back before toggling fullscreen.
- **Consequences:** `player/lowtube_osc.lua` is excluded from the MIT license (remains GPLv2+ per `player/OSC-SOURCE.txt`). Built-in OSC stays disabled to avoid duplicate controls. `mpv`'s playlist never holds a previous video that can be reopened and holds the next one only shortly before the end, so Previous restarts the current video (disabled for live and unseekable streams) and Next always asks the host (`lowtube-next-request`).

## ADR-003: Unified `MiniPlayerBar` replacing `AudioForm` in `MainForm`
- **Decision:** Replace the separate floating audio-only window workflow with a single docked bottom `MiniPlayerBar` inside `MainForm` that controls both headless audio-only playback (`--vid=no`) and active video sessions (`Play/Pause`, `-10 s`, `+10 s`, `Next`, `Stop`, interactive seekbar, mute/volume slider, contextual `Video` / `Player` / `Always on top`).
- **Why:** Fewer top-level WinForms windows, consistent Light/Dark theme integration, and one predictable control surface for queue playback.
- **Consequences:** `src/AudioForm.cs` was removed in `v1.1.0` after confirming zero remaining code or test references.

## ADR-004: Owner-drawn `VideoGrid` hover actions and 128-entry LRU avatar cache
- **Decision:** Render all video cards, top-right hover quick actions (`Audio`, `Queue+`, `Download`), and circular channel avatars directly inside `VideoGrid.OnPaint` using a bounded `128`-entry LRU `ChannelAvatarCache` (FNV-1a monogram fallback on miss or failure).
- **Why:** Per-card WinForms child controls trigger heavy GDI handle churn, layout stalls, and flicker on large feeds and low-end CPUs. Enforcing `VideoGrid.Controls.Count == 0` keeps handle count constant regardless of feed size.
- **Consequences:** Hit-testing and keyboard/context-menu parity must stay synchronized with painted rectangles (`tests/ThemeTests.cs` verifies bounds and zero child controls).

## ADR-005: Offline verification gate via `Run-Checks.ps1`
- **Decision:** Gate changes with `Run-Checks.ps1` compiling all 4 first-party executables and running the compiled C# test suites (including every `tests/*RegressionTests.cs`, found automatically), PowerShell AST/version and offline Setup checks, `tests/validate_localization.py` (EN/UK/RU parity), and Lua regression tests (`lupa` or bundled `tools/mpv/mpv.exe`) with zero network access or real user data.
- **Why:** Catches regressions, High-DPI layout clamps, missing localization keys, and IPC/player-state bugs quickly before manual Windows GPU validation.
- **Consequences:** `0 Skipped` needs both `tools/mpv/mpv.exe` and `lupa`. Offline tests do not replace real D3D11VA/DXVA2/audio playback checks on target hardware.

## ADR-006: Stage 0 C# `no-JS` fast-path with circuit breaker
- **Decision:** Try a thin C# `no-JS` extractor (`src/Stage0Extractor.cs`) using `VISIONOS` with in-memory anonymous `visitorData` before waking `yt-dlp-worker.py`, guarded by a circuit breaker that falls back transparently on failure or unsupported streams.
- **Why:** Avoids Python/JS startup latency for standard public videos while keeping full `yt-dlp` compatibility for everything else.
- **Consequences:** Never persists anonymous `visitorData` to disk; fallback to `yt-dlp-worker.py` stays intact and transparent. A refused stream changes the visitor (ADR-023).

## ADR-007: Coordinated resource profiles (`Eco`, `Balanced`, `Performance`, `Custom`)
- **Decision:** Group feed cadence, preload, decode threads, and buffer settings behind `src/ResourceProfiles.cs` with `Balanced` matching `v1.0.0` defaults and automatic `Custom` detection for existing `settings.json` files.
- **Why:** Lets users tune memory and CPU usage for legacy or constrained hardware in one step without breaking backward compatibility.
- **Consequences:** Existing user configurations remain untouched and resolve cleanly to the matching preset or `Custom`.

## ADR-008: File-local video chapters and `MiniPlayerBar` keyboard shortcuts
- **Decision:** Write video chapters (from `yt-dlp` metadata or Stage 0 description timestamps) as session-isolated file-local `FFMETADATA1` `chapters-file` inputs (`src/Chapters.cs`) cleaned up on session end, and handle `MiniPlayerBar` shortcuts (`Space`, `M`, `N`, `J`, `L`, `Alt+Left`/`Alt+Right`, focus-safe `Left`/`Right`) without polling timers.
- **Why:** Preserves reusable `mpv` session isolation (same pattern as file-local `audio-files`) and keeps CPU overhead flat during idle playback.
- **Consequences:** Chapters never leak across videos; keyboard shortcuts respect focused text controls and require zero extra timers.

## ADR-009: Lazy persistent warm Node.js JSC provider
- **Decision:** Run a lazy persistent warm Node.js JavaScript challenge provider inside `yt-dlp-worker.py` with `--experimental-permission`, `--max-old-space-size=256`, a bounded in-memory `preprocessed_player` LRU cache, `300 s` idle self-exit, and a circuit breaker falling back transparently to stock `NodeJCP`.
- **Why:** Avoids repeated Node.js cold-start and player-script preprocessing latency during JS-challenge fallbacks while keeping memory bounded and execution sandboxed.
- **Consequences:** Zero Node.js memory cost during Stage 0 / `no-JS` hits; failures degrade gracefully to stock `NodeJCP`.

## ADR-010: Persistent idle `mpv` maintainer (`Player.Maintain`)
- **Decision:** Maintain a reusable idle `mpv` process via `Player.Maintain` with exponential backoff and restart cap, in-flight pre-warm reuse in `Start`, and idle `ProcessKey` recycling without extra timers or window flash.
- **Why:** Eliminates cold `mpv` launch overhead on first play and after unexpected exits while preventing runaway restart loops on broken drivers or missing tools.
- **Consequences:** `Start` joins an active pre-warm seamlessly; idle processes recycle only when `ProcessKey` changes.

## ADR-011: File-local `sub-files` & multi-audio track selection
- **Decision:** Extract and sanitize subtitle (CC) and audio-language metadata from Stage 0 and `yt-dlp` in `src/TrackSelection.cs` (defaulting to `SubtitleLanguage = "off"` and `AudioLanguage = "auto"`), isolate subtitles via file-local `sub-files` in `player/lowtube.lua`, switch tracks live via `lowtube-subtitle` (`sub-remove` + `sub-add select`), and expose paginated controls in the gear menu (`lowtube-menu-state`).
- **Why:** Delivers subtitle and multi-audio switching without video rebuffering, cross-video leaks, extra IPC polling timers, or URL/ASS injection risks.
- **Consequences:** Audio language changes reload reusing `mpv` with preserved position, pause, and volume; subtitle URLs never enter `StartupTrace` or menu state payloads.

## ADR-012: Key-skipping JSON parser & progressive first-batch InnerTube delivery
- **Decision:** Add a zero-`StringBuilder` fast-path for unescaped strings and key-skipping `DeserializeSkipping<T>` (`ListSkipKeys`) to `src/JsonCodec.cs`, replace serialized live-badge scans with `HasLiveBadge` in `src/InnerTubeJson.cs`, raise InnerTube `ConfigTtl` to `60` minutes with cancellable authenticated warmup (`CancelCatalogueWarmup`), deliver page-0 Search / Recommendations / YouTube History results progressively via `onPartial` / `EmitPartialIfReady` (guarded by `feedViewVersion`), and scale `VideoGrid` thumbnail concurrency (`2` for `Eco` / `FeedPreset <= 0`, `4` for `Balanced` / `Performance`) without adding stale disk caching.
- **Why:** Cuts InnerTube JSON allocation and CPU cost on legacy x86_64 CPUs and surfaces initial feed cards earlier while keeping results fresh and avoiding extra disk churn.
- **Consequences:** Skipped keys (`topbar`, `header`, `sidebar`, `secondaryContents`, `engagementPanels`, `frameworkUpdates`, `menu`, `trackingParams`, `loggingDirectives`, `adSlotRenderer`, `promotedSparklesWebRenderer`, `serviceTrackingParams`) remain unmaterialized for list queries; stale partial callbacks from superseded views are dropped via `feedViewVersion`.

## ADR-013: Opt-in k-anonymity SponsorBlock with event-driven one-shot Lua skip
- **Decision:** Implement optional SponsorBlock (`src/SponsorBlock.cs`, default `SponsorBlock = false`, `SponsorBlockCategories = "sponsor"`) querying `https://sponsor.ajay.app/api/skipSegments/` with only the 4-char lowercase SHA-256 hex prefix of the video ID, bounded non-blocking async fetch (`2500 ms`, `512 KiB`, `64` segments), a `128`-entry, `30`-minute in-memory LRU cache, and a circuit breaker (`3` failures → `5`-minute cooldown). Push sanitized segments over `lowtube-sponsorblock` IPC and perform event-driven one-shot skipping inside `player/lowtube.lua` via `mp.observe_property('time-pos', 'number', ...)`.
- **Why:** Zero startup delay, zero network traffic when disabled, no full video IDs sent to a third party, no extra C# IPC polling timers, and clean interaction with `safe_seeking` and fMP4 backward-seek reloads.
- **Consequences:** Live and audio-only sessions skip SponsorBlock lookups; Lua tracks skipped segments per session (`sponsor_skipped`), defers OSD under `safe_seeking` (`sponsor_pending_osd`), clears segments on load/stop/shutdown/normal EOF, and preserves them across `seek_reload_active` fMP4 reloads.

## ADR-014: Protected user files and a single instance per data folder
- **Decision:** Load user files through `src/UserData.cs`: retry a locked file, set a damaged one aside as `<name>.damaged-<UTC time>` (last 3 kept), and refuse to save a file that could not be read. Allow one window per data folder and Windows session with `src/SingleInstance.cs` (named mutex plus request/answer events).
- **Why:** Lists are loaded once and saved whole. A failed read treated as an empty list, or a second window, would overwrite the user's queue, playlists, subscriptions or history.
- **Consequences:** Changes to an unread file are not saved until LowTube restarts, and the user is told. Clearing local history also deletes its damaged copies. If the first window does not answer within 10 seconds, the user decides whether to open another; if Windows refuses the named objects, LowTube starts without the guard.

## ADR-015: Explicit TLS 1.2 for in-process HTTPS
- **Decision:** Set `ServicePointManager.SecurityProtocol = Tls12` in `InnerTubeClient.ConfigureHttpDefaults`.
- **Why:** `csc.exe` builds have no `TargetFramework` attribute, so .NET Framework 4.8 still defaults to SSL 3.0/TLS 1.0, and `SystemDefault` does not work.
- **Consequences:** TLS 1.3 is not used by in-process requests. `mpv`, `yt-dlp` and FFmpeg use their own TLS stacks.

## ADR-016: Library backup file that only adds
- **Decision:** Export local playlists and local channels to one versioned JSON file (`LowTube library`, version 1, up to 32 MiB) with known fields only. Import validates the file, shows what will be added, and only adds after the user confirms.
- **Why:** Users move to another PC or keep a copy. Replacing the library, or copying unknown fields, could lose data or carry private values.
- **Consequences:** Importing the same file again adds nothing. Settings, history, the queue and sessions are not included. A file from a newer format version is refused.

## ADR-017: Version check only on request
- **Decision:** `src/UpdateCheck.cs` asks the GitHub releases API only when the user presses `Check for updates`, with a 10-second and 1 MiB limit. It offers the release page and never downloads or runs anything.
- **Why:** LowTube makes no background requests that the user did not ask for, and an updater would need its own trust and rollback design.
- **Consequences:** Users are not told about a new version on their own. The request sends no user data and no LowTube version.

## ADR-018: The host owns the player window between streams
- **Decision:** `player/lowtube.lua` sets `force-window=yes` once a video has opened. A failed or cancelled `Player.Start` stops the stream with `lowtube-stop keep-window`; `MainForm` closes the window (`Player.CloseIdleWindow`) when no operation, recovery, queue step or prepared video is left. Closing the empty window is reported as `lowtube-closed` and cancels what is being opened.
- **Why:** With `force-window=no` an idle `mpv` destroys its window, so every retry (up to four per video), repeated click or queue step looked like a restart of the player.
- **Consequences:** Every new path that ends playback must leave the state checked by `PlayerWindowUnused`; a one-second timer closes a window that a path has missed. Sound-only playback never holds a window.

## ADR-019: Video page as a separate window with its own requests
- **Decision:** `VideoInfoForm` loads details and comments through `InnerTubeClient.Details`/`Comments` (`next` endpoint, texts in the UI language) and never uses `MainForm.Work`. Similar videos are the list target `:related:<id>` in the ordinary list code. Text is shown in a `RICHEDIT50W` control with the positions of links kept by LowTube.
- **Why:** `Work` allows one operation at a time, so a window that used it would block playback. A list target gets pages, queue, Back and Refresh without new code. An embedded browser would contradict ADR-001.
- **Consequences:** Links are unwrapped from the YouTube redirect and only `http`/`https` addresses can be opened. Replies to comments are counted, not shown.

## ADR-020: Playlist downloads are ordinary jobs, covers are written by FFmpeg
- **Decision:** `PlaylistDownloadForm` reads the playlist page by page and adds one `DownloadJob` per chosen video. Such a job has `DownloadSelection.Best`: a format and a height limit instead of an exact stream. `DownloadFiles.EmbedArgs` adds the title, chapters and cover.
- **Why:** One job per video keeps progress, retry and resume per video, and exact streams of a whole playlist would need one extraction per video before the download starts.
- **Consequences:** `yt-dlp` marks the wrong MP4/M4A stream as the cover when chapters exist, and a repeated MP4 download damages chapter times; the `--ppa` options in `EmbedArgs` correct both and must be checked again after a `yt-dlp` update. WebM and Opus get no cover, because that needs a format feature or a library LowTube does not have.

## ADR-021: yt-dlp is updated beside the running copy and tested before the swap
- **Decision:** `Setup.ps1 -StageYtDlp` downloads and verifies a complete bundle into `tools/yt-dlp.new`. LowTube lets that copy read a public video, stops its worker, waits for running requests and renames the folders. One previous copy stays.
- **Why:** YouTube changes break extraction more often than LowTube is released. A test before the swap needs no rollback, and one installer keeps one set of verification rules.
- **Consequences:** The update runs only after two presses in the settings and never in the background. If LowTube ends between the two renames, `ExtractorUpdate.Restore` repairs the folder at the next start.

## ADR-022: Keep the prepared player code instead of starting Node.js early
- **Decision:** The worker saves the solver's prepared form of YouTube's player code between runs.
- **Why:** Measured for the first slow extraction on one core of a desktop PC: starting Node.js takes under 0.1 s, preparing the player code 2.8 s of 5.3 s. An early Node.js would save almost nothing, and preparing the code at every start would cost the same work for users who never need it.
- **Consequences:** Up to three files of about 5 MB. The key contains the player address and the solver version, so a new player or solver never uses an old file.

## ADR-023: A refused stream changes the anonymous visitor
- **Decision:** When mpv cannot open a guest stream, forget the anonymous visitor that got its link: clear the cached `visitorData` of Stage 0, or have `yt-dlp-worker.py` close the session of that mode (`new_visitor` in the request). Cached links of that visitor are dropped for every video. A refused Stage 0 stream is asked for once more as a new visitor before the full extraction.
- **Why:** Refusals follow the visitor, not the video or the address. In measurements on 2026-12-29 each visitor or session had either all of its open-ended requests accepted or all of them refused (HTTP 403), and a new one was usually served.
- **Consequences:** A new worker session costs about 0.15 s. Smaller range requests do not help: only the first megabytes of a refused link are served. Account sessions keep their visitor, so this does not apply to them.
