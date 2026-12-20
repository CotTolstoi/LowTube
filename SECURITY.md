# Security Policy

## Reporting a Vulnerability

Please **do not** open a public GitHub Issue for security vulnerabilities (such as credential/session exposure, command injection, unsafe extraction/IPC handling, or path traversal).

Report privately via **GitHub Private Vulnerability Reporting** in this repository's **Security** tab (`Security` -> `Report a vulnerability`), including:
- Affected LowTube version and Windows version
- Minimal reproduction steps (no real credentials or personal data)
- Impact assessment and any suggested mitigation

## Privacy & Sensitive Files Warning

**NEVER** attach or paste any of the following into public Issues, Pull Requests, or logs:
- `cookies.txt`, browser profile directories, or saved session files (`saved-session*`, `*.dpapi`)
- Google OAuth client secrets or tokens (`client_secret*.json`, `google-token*`)
- Unredacted playback URLs containing tokens, signatures, or personal account data
- Raw `%LOCALAPPDATA%\LowTube` contents other than sanitized excerpts from `startup.txt` or `setup-diagnostics.txt`

LowTube stores local settings, queues, and encrypted sessions strictly outside the repository in `%LOCALAPPDATA%\LowTube`.

## Scope

Security reports cover LowTube's first-party code (`src/`, `player/lowtube.lua`, `yt-dlp-worker.py`, `Setup.ps1`, `scripts/Build-Release.ps1`). Vulnerabilities inside upstream runtime tools (`mpv`, `yt-dlp`, `FFmpeg`, `Node.js`, `QuickJS-ng`, CPython, LunarG Vulkan loader) should be reported to their respective maintainers; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
