# Architecture Decision Records

Concise log of key decisions shipped in LowTube `v1.0.0`.

## ADR-001: C# 5 / .NET Framework 4.8 WinForms (no Electron, WPF, or .NET 8 runtime)
- **Decision:** Keep the desktop client as a single self-contained C# 5 / .NET Framework 4.8 x64 WinForms executable compiled with `csc.exe` (no `.sln`/`.csproj`, no NuGet packages, no `System.Web.Extensions`).
- **Why:** Minimal RAM footprint and instant startup on legacy hardware (Core 2 Duo T9600, 4 GB DDR2, Windows 10 x64 without AVX/AVX2). Eliminates browser-engine overhead and extra runtime installs.
- **Consequences:** All edits must stay C# 5 compatible. `Build-All.ps1` compiles `LowTube.exe`, `LowTube.Benchmark.exe`, `LowTube.Hybrid.exe`, and `LowTube.Hybrid.Compare.exe` together to prevent signature mismatches.

## ADR-002: Flat-ASS OSC (`player/lowtube_osc.lua`) with click-to-pause debounce
- **Decision:** Replace `mpv`'s built-in OSC with a customized flat-ASS fork of `mpv` `v0.41.0` `osc.lua` (`player/lowtube_osc.lua`, GPLv2+) featuring YouTube-style progress bar styling, a vector settings gear, and click-to-pause on the video canvas.
- **Why:** Keeps controls GPU-rendered inside the `mpv` window with zero WinForms overlay windows or IPC polling. To separate single-click pause from double-click fullscreen and borderless window dragging:
  - Drag threshold: `5` px; max click duration: `0.35` s.
  - Single-click pause debounce: `0.20` s timeout (`mp.add_timeout`).
  - Double-click suppress window: `0.30` s; if a pause already fired within `0.40` s, it is toggled back before toggling fullscreen.
- **Consequences:** `player/lowtube_osc.lua` is excluded from the MIT license (remains GPLv2+ per `player/OSC-SOURCE.txt`). Built-in OSC stays disabled to avoid duplicate controls.

## ADR-003: Unified `MiniPlayerBar` replacing `AudioForm` in `MainForm`
- **Decision:** Replace the separate floating audio-only window workflow with a single docked bottom `MiniPlayerBar` inside `MainForm` that controls both headless audio-only playback (`--vid=no`) and active video sessions (`Play/Pause`, `-10 s`, `+10 s`, `Next`, `Stop`, interactive seekbar, mute/volume slider, contextual `Video` / `Player` / `Always on top`).
- **Why:** Fewer top-level WinForms windows, consistent Light/Dark theme integration, and one predictable control surface for queue playback.
- **Consequences:** `src/AudioForm.cs` is no longer instantiated by `MainForm.cs` (it still exists in `src/` and compiles via `Build.ps1`'s glob to avoid unrequested source deletions).

## ADR-004: Owner-drawn `VideoGrid` hover actions and 128-entry LRU avatar cache
- **Decision:** Render all video cards, top-right hover quick actions (`Audio`, `Queue+`, `Download`), and circular channel avatars directly inside `VideoGrid.OnPaint` using a bounded `128`-entry LRU `ChannelAvatarCache` (FNV-1a monogram fallback on miss or failure).
- **Why:** Per-card WinForms child controls trigger heavy GDI handle churn, layout stalls, and flicker on large feeds and low-end CPUs. Enforcing `VideoGrid.Controls.Count == 0` keeps handle count constant regardless of feed size.
- **Consequences:** Hit-testing and keyboard/context-menu parity must stay synchronized with painted rectangles (`tests/ThemeTests.cs` verifies bounds and zero child controls).

## ADR-005: `895+` offline verification gate via `Run-Checks.ps1`
- **Decision:** Gate changes with `Run-Checks.ps1` compiling all 4 first-party executables and running 17 C# test suites, PowerShell AST/lock/version checks, `tests/validate_localization.py` (EN/UK/RU parity), and Lua regression tests (`lupa` or bundled `tools/mpv/mpv.exe`) with zero network access or real user data.
- **Why:** Catches regressions, High-DPI layout clamps, missing localization keys, and IPC/player-state bugs quickly before manual Windows GPU validation.
- **Consequences:** Local runs with `tools/mpv/mpv.exe` enforce `0 Skipped`. Offline tests do not replace real D3D11VA/DXVA2/audio playback checks on target hardware.
