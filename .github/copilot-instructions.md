# GitHub Copilot Instructions — LowTube

Follow [AGENTS.md](../AGENTS.md) as the single source of truth for rules, invariants, and workflow.

- **Stack:** C# 5 / .NET Framework 4.8 WinForms (`LowTube.exe`, Windows x64, no AVX/AVX2), `mpv` + Lua (`player/lowtube.lua`, GPLv2+ `player/lowtube_osc.lua`), Python (`yt-dlp-worker.py`, tests).
- **Architecture:** See [docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md) and [docs/DECISIONS.md](../docs/DECISIONS.md) (zero browser engine, `VideoGrid.Controls.Count == 0`, 128-entry LRU avatar cache, zero extra IPC polling timers, `480x270` window floor).
- **Verify:** Run `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Run-Checks.ps1` (must exit `0`, `>= 895` `PASS`, `0 FAIL`, `0 Skipped` locally with `tools\mpv\mpv.exe`).
- **Windows CI safety:** Keep offline tests free of implicit `tools/` dependencies and pass explicit `encoding="utf-8"` in Python tests.
- **Privacy & scope:** Never commit cookies, saved sessions, tokens, or `tools/` artifacts; stage explicit paths only.
- **Localization:** Maintain EN/UK/RU parity in `src/I18n.cs` and verify with `python .\tests\validate_localization.py`.
