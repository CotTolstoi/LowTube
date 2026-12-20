## Summary

Describe what changed and why. Note whether this PR changes application behavior, UI, docs, or CI only.

## Verification Checklist

- [ ] `Run-Checks.ps1` exits `0` locally (`>= 895` `PASS`, `0 FAIL`, `0 Skipped` with `tools\mpv\mpv.exe`)
- [ ] `python .\tests\validate_localization.py` passes (EN/UK/RU parity, matching placeholders)
- [ ] Changes stay C# 5 compatible with no new runtime dependencies or AVX/AVX2 requirements
- [ ] Offline tests pass without an implicit `tools/` directory and use explicit `encoding="utf-8"` in Python
- [ ] High-DPI (`100%` / `125%` / `150%`) and `VideoGrid.Controls.Count == 0` invariants preserved (if UI touched)
- [ ] Explicit, minimal diff (no unrelated edits, build outputs, `tools/`, or `_local_artifacts/`)
- [ ] Zero cookies, saved browser sessions, OAuth tokens, or unredacted personal logs included

See [AGENTS.md](../AGENTS.md) and [docs/DEVELOPMENT.md](../docs/DEVELOPMENT.md) for details.
