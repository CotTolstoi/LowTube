# Troubleshooting

Quick fixes for common Windows setup, decoding, and YouTube playback issues. For low-level decoder notes and legacy GPU limits, see [HARDWARE_MODES.md](HARDWARE_MODES.md).

## Windows SmartScreen Blocks `LowTube.exe` or `SETUP.cmd`

LowTube executables are not commercially code-signed.
- If Windows Defender SmartScreen shows **"Windows protected your PC"**: click **More info** -> **Run anyway**.
- If files came from a downloaded ZIP, Windows may mark them as blocked: right-click the ZIP -> **Properties** -> check **Unblock** -> **OK** before extracting.
- Extract to a normal writable folder (e.g., `C:\Tools\LowTube`), not inside `Program Files`.

## Missing DLL (`0xC0000135`) or `mpv` Fails to Launch

- The selected `mpv` build requires the x64 Vulkan loader (`vulkan-1.dll`) at startup, even when rendering with D3D11 or OpenGL.
- Re-run `SETUP.cmd` (or `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Setup.ps1 -BundleVulkan`) to install or bundle the LunarG Vulkan runtime `1.4.363.0`.
- Verify `tools\mpv\mpv.exe`, `tools\ffmpeg\ffmpeg.exe`, `tools\ffmpeg\ffprobe.exe`, and `tools\js\node22\node.exe` exist if using the Standard ZIP.

## Video Stutters, Black Screen, or Wrong Colors (Decoder / Renderer)

Open **Video settings** (`F4` or right-click inside `mpv`) and adjust:

| Hardware / Symptom | Recommended Setting |
|---|---|
| Modern Intel / AMD / NVIDIA (Windows 10/11) | Renderer: `d3d11`, Decoder: `auto` or `d3d11va` |
| Legacy NVIDIA (e.g., GeForce 9300M GS) | Renderer: `d3d11`, Decoder: `dxva2-copy` (or `dxva2`), **H.264 only**, **<=30 FPS**, cap height to `720p` |
| Driver crashes, green frames, or bad color range | Switch `dxva2`/`d3d11va` to `dxva2-copy`/`d3d11va-copy`, or disable **D3D11 flip** / **D3D11 zero-copy** |
| Unsupported GPU decode or persistent artifacts | Decoder: `no` (software CPU decoding) or switch renderer to `opengl` |

Check actual active decoding via `I` / `Shift+I` in `mpv` (`hwdec-current`) — a requested hardware mode falls back to software if the codec or driver is unsupported.

## Refreshing `yt-dlp`, `mpv`, or Runtime Tools

YouTube changes extraction rules regularly. Update only `yt-dlp` and its embedded Python packages (`yt-dlp-ejs`, `certifi`, `pycryptodomex`):

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Setup.ps1 -YtDlpOnly
```

Update all components (`mpv`, `FFmpeg`, `yt-dlp`, `Node.js 22`, `qjs`, Vulkan check):

```powershell
SETUP.cmd
# or explicitly:
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Setup.ps1 -Update
```

If an update fails, `Setup.ps1` preserves existing working files in `tools\`. Check `setup-diagnostics.txt` in the app folder for the exact error.

## YouTube Session, Age-Gated, or Format Errors

- **Guest by default:** Search, recommendations, local subscriptions, and local history work without signing in.
- **Sign-in required / bot checks:** Open **Account** and connect a local browser session or import `cookies.txt`. By default, LowTube tries guest extraction first and escalates playback to your saved session only when needed. Downloads and **Available formats**, and playback with the `Browser session` or `cookies.txt` modes, need `Use this session for search, playback and downloads too` (**Account** -> **Show advanced session settings**).
- **Node.js JS challenges:** If signature/challenge extraction fails, run `scripts\START_NODE22.cmd` to verify `tools\js\node22\node.exe` passes `JS_RUNTIME_SMOKE.js`.
- **Collecting safe diagnostics:** Use **Playback status** -> **Export diagnostics**, or inspect `%LOCALAPPDATA%\LowTube\startup.txt`. For a verbose playback trace, start LowTube with `scripts\START_PLAYBACK_DEBUG.cmd` (source checkout only, not in the release ZIP) and press `F8` when the problem occurs; `F8` does nothing after a normal start. LowTube sanitizes logs, but **never** attach `cookies.txt`, browser profiles, or saved session files when filing an issue.

## "LowTube Is Already Running" or a Damaged Data File

- Only one LowTube window runs per data folder and Windows session. A second launch brings the first window forward; if it does not respond within 10 seconds, LowTube asks before opening another one.
- A damaged settings, queue, playlist, subscription or history file is kept in `%LOCALAPPDATA%\LowTube` as `<name>.damaged-<UTC time>` (last 3 copies). A file that another program locks is left unchanged and is not overwritten.
