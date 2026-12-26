# LowTube — instructions for coding agents

Single source of truth for AI coding agents working on Windows **LowTube** (`v1.3.2+`). Read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/DECISIONS.md](docs/DECISIONS.md), and [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) before changes. Multi-branch rules live in [docs/GIT_WORKFLOW_UK.md](docs/GIT_WORKFLOW_UK.md).

`lowtube-main` is the stable **C# 5 / .NET Framework 4.8 Windows Forms** x64 app (not WPF, Electron, or `.NET 8`). Android lives on `android-main`; do not mix Windows and Android work on one branch. Parked experiments (`New-UI-WPF`, `experiment/new-ui-0124`) stay untouched unless explicitly requested.

## User & Product Rules

- Default to communicating with the user in Ukrainian unless another language is requested.
- Preserve all existing features; discuss substantial functional or architectural changes before implementing.
- Target Windows 10/11 x64 and legacy x86_64 CPUs without AVX/AVX2 (never fetch `x86_64-v3` builds). Primary weak test laptop: ASUS X71SL, Core 2 Duo T9600, GeForce 9300M GS, 4 GB DDR2.
- English is default UI; preserve EN/UK/RU parity (`src/I18n.cs`) and Light/Dark theme contrast.
- Keep `player/lowtube_osc.lua` GPLv2+ attribution intact (excluded from MIT).

## Build & Verification

- Build all four first-party executables together:
  `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-All.ps1`
- Full offline verification (`>= 2040` `^PASS\b` and `0 FAIL` locally with `tools\mpv\mpv.exe`, measured without `lupa`; `lupa` adds more, and `0 Skipped` needs both):
  `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1`
- EN/UK/RU localization audit:
  `python .\tests\validate_localization.py`
- Keep source code **C# 5 compatible** with zero new runtime dependencies.
- Separate compilation, offline checks, Windows runtime checks, and real GPU validation in reports. Never claim performance gains without measurements (media-time advance vs wall time and A/V sync, not dropped frames alone).

## Performance, UI & Windows CI Hygiene

- Architectural invariants (zero browser engine, `VideoGrid.Controls.Count == 0`, 128-entry LRU `ChannelAvatarCache`, zero extra IPC polling timers, `480x270` window-shrink floor, reusable idle `mpv`, file-local `audio-files`, `ProcessJob` ownership) are defined in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/DECISIONS.md](docs/DECISIONS.md).
- Never treat requested `hwdec` as verified actual decoding; keep failures visible in diagnostics and never kill playback when counters are unavailable.
- **No implicit `tools/` dependency in offline tests:** Fresh GitHub Actions runners have no `tools/` directory. Guard or stub missing external executables inside the test sandbox (e.g. `StreamOpenTests.ToolStubs`) without weakening `Paths.Tool` in `src/`.
- **Explicit UTF-8 in Python tests:** Always pass `encoding="utf-8"` (or `"utf-8-sig"` where BOMs occur) to `Path.read_text()` / `open()` reading text/Lua/source files so Windows `cp1252` defaults never fail CI.
- **Headless monitor safety in WinForms tests:** Never weaken layout assertions; handle virtual monitor clamps (e.g. `1024x768`) cleanly as in `tests/ThemeTests.cs`.

## Git, Scope & Privacy

- Start with `git status --short --branch` and preserve existing local changes.
- Use one task branch from `lowtube-main` per task. Never merge unrelated histories (`origin/main`, `origin/0.12.3`, `origin/android`).
- Stage explicit reviewed paths only (never `git add -A` or `git add .`). Never commit cookies, saved sessions, OAuth tokens, browser profiles, user data, logs, `tools/`, `_local_artifacts/`, compiled `.exe`/`.pdb`, or release archives.
- Use small `<type>: <short description>` commits. Never force-push, push, tag, or modify remote branches without an explicit user request.
- Historical snapshots, checksums (`TRANSFER_SHA256.json`), and reports under `handoff/` are kept for context only — never treat them as current instructions. `RUN_*TESTS.cmd` scripts are historical.
