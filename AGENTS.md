# LowTube — instructions for coding agents

Read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/DECISIONS.md](docs/DECISIONS.md), and [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) before making changes. See [docs/GIT_WORKFLOW_UK.md](docs/GIT_WORKFLOW_UK.md) for multi-branch rules.

The `lowtube-main` branch is the stable C# 5 / .NET Framework 4.8 Windows Forms application (`v1.0.0`), not WPF, Electron, or a `.NET 8` app. Active Android work lives on a separate branch (`android-main` / `codex/android-shorts-continuation`); do not mix Windows and Android work in one branch without an explicit request.

## User & Product Rules

- Default to communicating with the user in Ukrainian unless the user explicitly asks for another language.
- Preserve all existing features; never remove a feature silently. Discuss substantial functional or architectural changes before implementing them.
- Target Windows 10/11 x64 and legacy x86_64 CPUs without AVX/AVX2 requirements (never fetch `x86_64-v3` builds). Primary weak test machine: ASUS X71SL, Intel Core 2 Duo T9600, GeForce 9300M GS, 4 GB DDR2.
- Keep experimental `New-UI-WPF` / `experiment/new-ui-0124` parked on their own branches unless explicitly requested.
- Keep English as default UI and preserve full EN/UK/RU localization parity plus Light/Dark theme contrast.
- Saved browser session import is local only. Never commit, upload, or print real cookies, OAuth tokens, browser profiles, or user data.

## Build & Verification Commands

- Compile all four first-party executables together:
  `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-All.ps1`
- Full offline verification (`>= 895` `PASS`, `0 FAIL`, `0 Skipped` locally with `tools\mpv\mpv.exe`):
  `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1`
- EN/UK/RU localization audit:
  `python .\tests\validate_localization.py`
- Keep source code **C# 5 compatible** with zero new runtime dependencies.
- Separate compilation, offline checks, Windows runtime checks, and real GPU validation in reports. Never claim performance gains without measurements (assess media-time advance vs wall time and A/V sync, not dropped frames alone).

## Hard Performance & GDI Invariants

- Zero Electron, WebView, or Chromium overhead.
- `VideoGrid.Controls.Count == 0` (owner-drawn cards, hover quick actions, and circular avatars).
- Bounded `128`-entry LRU `ChannelAvatarCache` with deterministic monogram fallbacks.
- Zero extra IPC polling timers (use `mpv` `observe_property` and `script-message`) and no continuous `yt-dlp` polling or unbounded background requests.
- Preserve `480x270` window-shrink floor (`Player.MinWindowWidth` / `MinWindowHeight`), reusable idle `mpv` lifecycle, file-local `audio-files` options, and `ProcessJob` ownership with cancellation, timeouts, and bounded buffers.
- Never treat requested `hwdec` as verified actual decoding; keep hardware failures visible in diagnostics and never terminate playback when counters are unavailable.
- Keep `player/lowtube_osc.lua` GPLv2+ attribution intact (excluded from MIT).

## Git & Scope Hygiene

- Start by checking `git status --short --branch` and preserve existing local changes.
- Work on one task branch created from `lowtube-main` per task. Never merge or pull unrelated histories (`origin/main`, `origin/0.12.3`, `origin/android`).
- Stage explicit reviewed paths only (never `git add -A` or `git add .`). Never commit user data, cookies, saved sessions, logs, `tools/`, `_local_artifacts/`, compiled `.exe`/`.pdb`, or release archives.
- Use small `<type>: <short description>` commits. Never force-push, push, tag, or modify remote branches without an explicit user request.
- Historical checksum files under `handoff/` (e.g. `TRANSFER_SHA256.json`) are kept for context; `RUN_*TESTS.cmd` scripts are historical.
