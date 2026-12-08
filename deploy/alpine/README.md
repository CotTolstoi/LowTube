# LowTube_TV — Alpine Linux 3.24 x86 Deployment (Lenovo IdeaPad S110)

Deployment kit for running `LowTube_TV` headless on a 32-bit x86 Alpine Linux 3.24 host (Intel Atom N2600 / N2800, 1–2 GB RAM, no AES-NI / SSE4.2 / AVX).

## Hardware & Network Prerequisites

1. **BIOS / Boot (Lenovo IdeaPad S110 — InsydeH2O)**:
   - The Atom N2600/N2800 netbook uses 32-bit Legacy BIOS boot; install **Alpine Linux Standard `x86` (32-bit)** rather than `x86_64`.
   - Disable unnecessary wireless radios or power-saving Ethernet throttling in BIOS if present.
2. **Mandatory Wired Ethernet**:
   - Connect the S110 via **100 Mbps Ethernet** (not 2.4 GHz Wi-Fi). Proxying 4K60 VP9 streams (`~18–25 Mbps` sustained plus bursty DASH seeks) over 2.4 GHz single-stream Wi-Fi causes buffer stalls and packet loss.
3. **JS Runtime Choice (`nodejs`)**:
   - Do **not** install `quickjs-ng`, `deno`, or `bun` on 32-bit Atom N2600/N2800 hosts. `install_alpine.sh` installs `nodejs` with `NODE_OPTIONS="--max-old-space-size=256"`.
4. **OpenSSL ChaCha20 Priority**:
   - Because Atom N2600/N2800 lacks hardware AES-NI, `deploy/alpine/openssl.cnf` prioritizes `TLS_CHACHA20_POLY1305_SHA256` and `ECDHE-*-CHACHA20-POLY1305` ahead of AES-GCM.

## Files in `deploy/alpine/`

- `openssl.cnf` — OpenSSL 3 config prioritizing ChaCha20-Poly1305 (`OPENSSL_CONF=/etc/lowtube/openssl.cnf`)
- `99-lowtube.conf` — `/etc/sysctl.d/99-lowtube.conf` TCP buffer autotuning (`tcp_rmem`/`tcp_wmem` up to 4 MiB)
- `lowtube.initd` — `/etc/init.d/lowtube` OpenRC `supervise-daemon` service (`lowtube` user, clean `SIGTERM` shutdown)
- `install_alpine.sh` — Idempotent Alpine package, user, venv, config, and OpenRC setup script
- `benchmark_s110.sh` — CPU flags, memory, `openssl speed`, Node.js, and `yt-dlp` dry-run benchmark

## Installation

Copy the repository onto the Alpine host and run as `root`:

```sh
sh deploy/alpine/install_alpine.sh
```

By default the service listens on port `8080`. To override, set `LOWTUBE_PORT` in `/etc/conf.d/lowtube`.

### 32-bit Musl Binary Wheels (`--system-site-packages`)

PyPI frequently lacks prebuilt 32-bit `musllinux_i686` wheels for C-extension dependencies of `yt-dlp[default]` (`pycryptodomex`, `brotli`). To avoid source compilation without `gcc` on the S110:
- Ensure Alpine's `community` repository is enabled in `/etc/apk/repositories`.
- `install_alpine.sh` installs Alpine's prebuilt `py3-*` binary packages (`py3-urllib3`, `py3-certifi`, `py3-requests`, `py3-pycryptodomex`, `py3-brotli`, `py3-mutagen`, `py3-websockets`), creates `.venv` with `--system-site-packages`, installs `requirements.txt` with `--prefer-binary --upgrade`, and runs an explicit import smoke test.

## Logging & Flash Wear Protection

- Service stdout/stderr logs are written to `/var/log/lowtube/lowtube.log` and `/var/log/lowtube/lowtube.err` (explicit `directory="/opt/lowtube"` ensures `lowtube.db` and `cookies.txt` stay in `/opt/lowtube`, never `/`).
- Inspect live logs with `tail -n 100 -f /var/log/lowtube/lowtube.log /var/log/lowtube/lowtube.err`.
- To prevent unbounded flash wear on the S110, `lowtube.initd` rotates logs exceeding `LOWTUBE_LOG_MAX_BYTES` (default `2097152` bytes / 2 MiB, keeping `.1`) on every service start/restart. You can override `LOWTUBE_LOG_MAX_BYTES` in `/etc/conf.d/lowtube` or add a periodic `logrotate` / BusyBox `crond` entry if the service runs continuously for months.

## Verification

```sh
rc-service lowtube status
wget -qO- http://127.0.0.1:8080/api/ping
sh deploy/alpine/benchmark_s110.sh
```

Headless YouTube cookies can be uploaded from your phone or PC at `http://<host-ip>:8080/remote` under **System -> Headless cookies.txt Uploader**.
