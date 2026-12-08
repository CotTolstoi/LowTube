#!/bin/sh
set -eu

DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cd "$DIR" || exit 1

LOWTUBE_PORT="${LOWTUBE_PORT:-${PORT:-8080}}"
export PORT="$LOWTUBE_PORT"

if [ -z "${OPENSSL_CONF:-}" ] && [ -r /etc/lowtube/openssl.cnf ]; then
    OPENSSL_CONF="/etc/lowtube/openssl.cnf"
    export OPENSSL_CONF
fi

if [ -z "${NODE_OPTIONS:-}" ]; then
    NODE_OPTIONS="--max-old-space-size=256"
    export NODE_OPTIONS
fi

if [ -x /opt/lowtube/.venv/bin/python3 ]; then
    PYTHON="/opt/lowtube/.venv/bin/python3"
elif [ -x "$DIR/.venv/bin/python3" ]; then
    PYTHON="$DIR/.venv/bin/python3"
elif command -v python3 >/dev/null 2>&1; then
    PYTHON=$(command -v python3)
else
    PYTHON="python"
fi

if [ "$#" -eq 0 ]; then
    exec "$PYTHON" "$DIR/server.py" "$LOWTUBE_PORT"
else
    exec "$PYTHON" "$DIR/server.py" "$@"
fi
