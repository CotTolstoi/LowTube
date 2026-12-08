#!/bin/sh
# Idempotent setup script for LowTube_TV on Alpine Linux 3.24 x86 (32-bit musl).
set -eu

if [ "$(id -u)" -ne 0 ]; then
    echo "ERROR: install_alpine.sh must be run as root." >&2
    exit 1
fi

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
REPO_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/../.." && pwd)
APP_DIR="/opt/lowtube"

echo "[1/6] Installing Alpine packages..."
# NOTE: Do NOT install quickjs-ng (from v3.24 main), deno, or bun on 32-bit x86
# Intel Atom N2600/N2800 hosts (missing SSE4.2/AVX/64-bit). Node.js is used
# as the yt-dlp JS runtime with --max-old-space-size=256.
# Install prebuilt Alpine py3-* binary packages so 32-bit musllinux_i686
# doesn't need gcc or source wheel builds for yt-dlp's C extensions.
apk add --no-cache python3 py3-pip py3-urllib3 py3-certifi nodejs ffmpeg ca-certificates zram-init
for pkg in py3-requests py3-pycryptodomex py3-brotli py3-mutagen py3-websockets; do
    apk add --no-cache "$pkg" || echo "WARN: optional Alpine package $pkg not installed (ensure community repo is enabled)" >&2
done

echo "[2/6] Ensuring lowtube service user and directories..."
if ! getent group lowtube >/dev/null 2>&1; then
    addgroup -S lowtube
fi
if ! id lowtube >/dev/null 2>&1; then
    adduser -S -D -H -h "$APP_DIR" -s /sbin/nologin -G lowtube lowtube
fi

mkdir -p "$APP_DIR" /etc/lowtube /var/log/lowtube

echo "[3/6] Syncing application files to $APP_DIR..."
for item in server.py tv.html remote.html requirements.txt start_tv_server.sh static; do
    if [ -e "$REPO_DIR/$item" ]; then
        rm -rf "$APP_DIR/$item"
        cp -a "$REPO_DIR/$item" "$APP_DIR/$item"
    fi
done
chmod 0755 "$APP_DIR/start_tv_server.sh"

echo "[4/6] Setting up Python virtualenv and dependencies..."
if [ -d "$APP_DIR/.venv" ]; then
    if [ ! -f "$APP_DIR/.venv/pyvenv.cfg" ] || ! grep -q "include-system-site-packages = true" "$APP_DIR/.venv/pyvenv.cfg"; then
        rm -rf "$APP_DIR/.venv"
    fi
fi
if [ ! -x "$APP_DIR/.venv/bin/python3" ]; then
    python3 -m venv --system-site-packages "$APP_DIR/.venv"
fi
"$APP_DIR/.venv/bin/pip" install --upgrade pip
"$APP_DIR/.venv/bin/pip" install --prefer-binary --upgrade -r "$APP_DIR/requirements.txt"
"$APP_DIR/.venv/bin/python3" -c "import yt_dlp, urllib3, sqlite3; print('yt-dlp', yt_dlp.version.__version__)"

chown -R lowtube:lowtube "$APP_DIR" /var/log/lowtube

echo "[5/6] Installing OpenSSL config, sysctl tuning, and OpenRC service..."
cp "$SCRIPT_DIR/openssl.cnf" /etc/lowtube/openssl.cnf
chmod 0644 /etc/lowtube/openssl.cnf

cp "$SCRIPT_DIR/99-lowtube.conf" /etc/sysctl.d/99-lowtube.conf
chmod 0644 /etc/sysctl.d/99-lowtube.conf
sysctl -p /etc/sysctl.d/99-lowtube.conf >/dev/null 2>&1 || sysctl -p /etc/sysctl.d/99-lowtube.conf

cp "$SCRIPT_DIR/lowtube.initd" /etc/init.d/lowtube
chmod 0755 /etc/init.d/lowtube

echo "[6/6] Enabling zram-init and lowtube OpenRC services..."
rc-update add zram-init default >/dev/null 2>&1 || true
rc-service zram-init start >/dev/null 2>&1 || true
rc-update add lowtube default >/dev/null 2>&1 || true
rc-service lowtube restart >/dev/null 2>&1 || rc-service lowtube start

echo "Done. Check status with: rc-service lowtube status"
