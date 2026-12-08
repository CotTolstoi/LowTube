# LowTube_TV

Lightweight local YouTube proxy, Smart TV web client (`/tv`), and mobile web remote (`/remote`) built for legacy Smart TV browsers (including Samsung Tizen WebKit 538.1 / Chrome < 90) and modern browsers alike.

## Architecture

- **`server.py`**: Single-file Python HTTP/1.1 (`ThreadingHTTPServer`) backend with `disable_nagle_algorithm = True`, keep-alive `urllib3` pooling, bounded 250 MB server-side read-ahead media prefetch cache, `yt-dlp` extraction, DASH MPD generation (`<SegmentBase indexRange>` via ISO BMFF `sidx` and WebM `EBML`/`SeekHead`/`Cues` probing), SponsorBlock skip/POI proxy, subtitle proxy, zero-cookie YouTube Atom/RSS feed poller, and SQLite WAL persistence (`lowtube.db`).
- **Cookie Firewall**: Authenticated `yt-dlp` extraction (`auth_ydl`) is strictly isolated from guest video extraction and upstream media proxying (`/proxy`, `/hls_proxy`), which never send cookies.
- **`tv.html`**: Strictly ES5 + legacy-CSS Smart TV browser UI with D-pad navigation, row-window thumbnail hydration, `dash.js` (auto-routed to `dash.legacy.min.js` for Chrome < 90 / Tizen / webOS and `dash.modern.min.js` for Chrome >= 90), `hls.js` live playback, FFmpeg remux fallback, SponsorBlock skip/undo, subtitle overlay, multi-audio track selection, and `Max FPS (60/30)` cap in Settings.
- **`remote.html`**: Mobile-first web remote (`/remote`) with multi-device selector (`device_id`), live playback controls (including codec & `Max FPS` selectors), queue management, search/suggest, History, Watch Later, RSS channel management/import (OPML & Takeout CSV), headless `cookies.txt` uploader, and TV MSE diagnostics.
- **Multi-Device Isolation (`device_id`)**: Concurrent TV browser clients register distinct `device_id` values persisted in `localStorage`, isolating `/api/tv/state` telemetry, codec/`max_fps` preferences, and `/api/tv/commands` queues per screen.
- **`deploy/alpine/`**: Production deployment and hardware benchmark scripts for headless Alpine Linux 3.24 x86.

## Quick Start

### Windows

1. Install Python 3 and dependencies:
   ```bat
   pip install -r requirements.txt
   ```
2. *(Optional)* Place `ffmpeg.exe` (and an optional JS runtime such as `qjs.exe` or `node`) in `bin\` or on `PATH` for remux fallback and JS-assisted extraction.
3. Launch the server:
   ```bat
   start_tv_server.bat
   ```
   Or directly:
   ```bat
   python server.py
   ```
4. At startup, `server.py` binds to `0.0.0.0:8080` and prints your machine's real LAN IPv4 URLs:
   - **Smart TV browser**: open `http://<LAN_IP>:8080/tv`
   - **Phone remote**: open `http://<LAN_IP>:8080/remote`
   - **Local PC fallback**: `http://127.0.0.1:8080/tv`

### Linux / macOS

1. Install dependencies (`python3`, and optionally `ffmpeg` and `nodejs` or `qjs`):
   ```sh
   pip install -r requirements.txt
   ```
2. Start the server (override port via `LOWTUBE_PORT` or positional arg):
   ```sh
   ./start_tv_server.sh
   ```
3. Open the printed `http://<LAN_IP>:8080/tv` URL in your Smart TV browser and `http://<LAN_IP>:8080/remote` on your phone.

## Browser Fullscreen Note

- When **Auto-Fullscreen** is enabled in Settings (`S` / `Info`), `tv.html` automatically requests browser fullscreen on the first remote/keyboard gesture or video open, and uses an idle cursor-hide timer in player mode.
- Some Smart TV browsers block programmatic `requestFullscreen()` outside a direct click/OK gesture; if fullscreen is blocked, press `F` or toggle fullscreen in your TV browser menu.

## Controls Reference

| Context | PC Keyboard | Smart TV Remote | Action |
|---|---|---|---|
| Grid / Bar | `ArrowUp` / `ArrowDown` / `ArrowLeft` / `ArrowRight` | D-Pad | Move focus |
| Grid / Bar | `Enter` | `Enter` / `OK` | Open video / activate tab |
| Grid | `W` | Yellow (`405`) | Toggle Watch Later |
| Grid (History / WL) | `Delete` | Red (`403`) | Remove focused item |
| Grid | — | Green (`404`) | Refresh current feed |
| Player | `Space` / `Enter` | `Enter` / `MediaPlayPause` (`10252`) | Play / Pause |
| Player | — | `MediaPlay` (`415`) / `MediaPause` (`19`) | Play / Pause |
| Player | `ArrowLeft` / `ArrowRight` | Left / Right / `Rewind` (`412`) / `FastForward` (`417`) | Burst seek (-10s / +10s) |
| Player | `ArrowUp` / `ArrowDown` | Up / Down (TV volume keys left to TV OS) | Player volume +10% / -10% |
| Player | `S` | `Info` / `Tools` (`457` / `10135`) | Open / close Settings |
| Player | `C` | `Caption` (`10221`) | Toggle Subtitles (CC) |
| Player | `U` | Blue (`406`) | Undo last SponsorBlock skip |
| Player | `W` | Yellow (`405`) | Toggle Watch Later |
| Player | `Escape` / `Backspace` | `Back` (`10009`) / `MediaStop` (`413`) | Close player & flush progress |

## Troubleshooting

- **TV or phone cannot connect to `http://<LAN_IP>:8080`**:
  - Make sure your PC, Smart TV, and phone are on the **same Wi-Fi network / LAN** (disable AP/client isolation on your router or mobile hotspot).
  - On Windows, allow TCP port `8080` through Windows Defender Firewall (run PowerShell/CMD as Administrator):
    ```bat
    netsh advfirewall firewall add rule name="LowTube TV" dir=in action=allow protocol=TCP localport=8080
    ```
  - If your PC has multiple virtual adapters (WSL2, Hyper-V, VPN), verify the printed LAN IP matches your Wi-Fi/Ethernet adapter (`ipconfig`).

## Deployment (Alpine Linux)

- See [deploy/alpine/README.md](deploy/alpine/README.md) for OpenSSL ChaCha20 configuration (`openssl.cnf`), sysctl TCP tuning (`99-lowtube.conf`), OpenRC service (`lowtube.initd`), installer (`install_alpine.sh`), and hardware benchmark (`benchmark_s110.sh`).

## Automated Tests

- **Offline Server Contract & Invariant Suite** (`unittest`, zero network, isolated temp DB/cookies):
  ```sh
  python -m unittest -v tests/test_server_contracts.py
  ```
- **Offline Proxy & SQLite WAL Stress Benchmark** (zero external deps, isolated temp DB & mock upstream):
  ```sh
  python tests/bench_proxy.py
  ```
- **Virtual Smart TV + Virtual Phone Remote CDP E2E Suite** (requires local Chrome/Edge + `ffmpeg`):
  ```sh
  python tests/virtual_tv_e2e.py
  ```
