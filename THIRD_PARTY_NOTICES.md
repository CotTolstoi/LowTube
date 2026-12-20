# Third-Party Notices

LowTube's own source code and `player/lowtube.lua` are distributed under the [MIT License](LICENSE.txt).

## Exception: Modified `mpv` OSC Script (`player/lowtube_osc.lua`)

- **Origin:** Adapted from [`mpv` `v0.41.0` `player/lua/osc.lua`](https://github.com/mpv-player/mpv/blob/v0.41.0/player/lua/osc.lua).
- **License:** GNU GPL v2 or later (**excluded** from LowTube's MIT license).
- **Notices included in repo:** [player/OSC-SOURCE.txt](player/OSC-SOURCE.txt), [player/MPV-Copyright.txt](player/MPV-Copyright.txt), [player/MPV-LICENSE.GPL](player/MPV-LICENSE.GPL).

## External Runtime & Setup Dependencies

In the **Standard ZIP**, `SETUP.cmd` / `Setup.ps1` downloads these third-party components into `tools\` and verifies SHA-256 checksums (recorded in `tools\versions.json`). In the **Full Offline ZIP**, they are bundled under `tools\` alongside their upstream licenses.

| Component | Upstream Source | License | Role in LowTube |
|---|---|---|---|
| `mpv` (baseline x86_64) | https://github.com/shinchiro/mpv-winbuild-cmake/releases (https://mpv.io/) | GPL / LGPL (build-dependent) | Video/audio playback and hardware decoding |
| `yt-dlp` | https://github.com/yt-dlp/yt-dlp | Unlicense (bundled dependencies carry their own licenses) | Media extraction, formats, and downloads |
| `FFmpeg` / `ffprobe` (`win64-gpl-shared`) | https://github.com/yt-dlp/FFmpeg-Builds/releases (https://ffmpeg.org/legal.html) | GPL / LGPL (build-dependent) | Stream muxing, remuxing, and audio conversion |
| CPython embeddable (`python-3.14.10-embed-amd64.zip`) | https://www.python.org/downloads/ | PSF License | Hosts `yt-dlp-worker.py` |
| Python packages (`yt-dlp-ejs`, `certifi`, `pycryptodomex`) | https://pypi.org/ | Per-package upstream licenses (MIT / MPL-2.0 / BSD-2-Clause & Public Domain) | EJS JS challenges, TLS CA bundle, crypto support for `yt-dlp` |
| `Node.js 22` | https://nodejs.org/ | MIT (plus bundled third-party licenses) | JavaScript challenge runtime fallback for `yt-dlp` |
| `QuickJS-ng` (`qjs-windows-x86_64.exe`) | https://github.com/quickjs-ng/quickjs/releases | MIT | Lightweight JavaScript runtime asset fetched by setup |
| `7-Zip` (`7zr.exe`) | https://github.com/ip7z/7zip (https://www.7-zip.org/license.txt) | GNU LGPL + unRAR restriction (see upstream license) | Temporary `.7z` extraction during `Setup.ps1` |
| LunarG Vulkan loader (`VulkanRT-X64-1.4.363.0-Components.zip`, `vulkan-1.dll`) | https://vulkan.lunarg.com/sdk/home#windows | LunarG / Khronos runtime licenses (`VulkanRT-License.txt` when bundled) | Mandatory startup DLL for the selected `mpv` build (rendering stays D3D11/OpenGL) |

### Pinned Checksum Reference (Vulkan Runtime)

- `VulkanRT-X64-1.4.363.0-Components.zip` SHA-256: `a25a927aa8b9f0371048f1861cf88ac3b9bc9b1fb332c42d897c8ab32695769a`

## Optional Development / Test Dependencies

Listed in `requirements-dev.txt` (not required at runtime):
- `lupa` (MIT) — runs Lua regression tests (`tests/test_seek_guard.py`, `benchmark/tests/test_sample.py`) without `mpv.exe`.
- `yt-dlp` (Unlicense) — optional local Python test dependency.

LowTube is an independent client and is not affiliated with or endorsed by Google, YouTube, NVIDIA, or any upstream component maintainers. Historical source notes are kept in [SOURCES.md](SOURCES.md).
