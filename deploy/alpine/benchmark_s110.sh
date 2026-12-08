#!/bin/sh
# Hardware & TLS/JS benchmark for Lenovo IdeaPad S110 (Alpine Linux 3.24 x86).
set -eu

OPENSSL_CONF_PATH="${OPENSSL_CONF:-/etc/lowtube/openssl.cnf}"
if [ -r "$OPENSSL_CONF_PATH" ]; then
    export OPENSSL_CONF="$OPENSSL_CONF_PATH"
fi

echo "=== System ==="
uname -a
if [ -r /proc/cpuinfo ]; then
    grep -m 1 "^model name" /proc/cpuinfo || true
    CPU_FLAGS=$(grep -m 1 "^flags" /proc/cpuinfo || true)
    for flag in ssse3 sse4_2 avx aes; do
        case " $CPU_FLAGS " in
            *" $flag "*) echo "CPU flag $flag: YES" ;;
            *)           echo "CPU flag $flag: NO" ;;
        esac
    done
fi

echo ""
echo "=== Memory ==="
free -m

echo ""
echo "=== OpenSSL Cipher Speed (3s EVP) ==="
echo "Active OPENSSL_CONF: ${OPENSSL_CONF:-<system default>}"
openssl speed -seconds 3 -evp chacha20-poly1305 aes-128-gcm aes-256-gcm

echo ""
echo "=== OpenSSL Default Cipher Ordering Check ==="
openssl ciphers -v 'DEFAULT:@SECLEVEL=2' | head -n 5 || true

echo ""
echo "=== Node.js ==="
if command -v node >/dev/null 2>&1; then
    node -v
else
    echo "node: NOT FOUND"
fi

echo ""
echo "=== yt-dlp Dry Run Timing & Peak RSS ==="
YTDLP_BIN=""
if [ -x /opt/lowtube/.venv/bin/yt-dlp ]; then
    YTDLP_BIN="/opt/lowtube/.venv/bin/yt-dlp"
elif command -v yt-dlp >/dev/null 2>&1; then
    YTDLP_BIN=$(command -v yt-dlp)
fi

if [ -n "$YTDLP_BIN" ]; then
    TEST_URL="https://www.youtube.com/watch?v=jNQXAC9IVRw"
    if [ -x /usr/bin/time ] && /usr/bin/time -v true >/dev/null 2>&1; then
        /usr/bin/time -v "$YTDLP_BIN" --simulate --no-warnings -j "$TEST_URL" >/dev/null 2>&1 || true
    else
        START_TS=$(date +%s)
        "$YTDLP_BIN" --simulate --no-warnings --print id "$TEST_URL" || true
        END_TS=$(date +%s)
        echo "Elapsed: $((END_TS - START_TS))s"
    fi
else
    echo "yt-dlp: NOT FOUND"
fi
