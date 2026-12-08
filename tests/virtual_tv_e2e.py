"""Zero-dependency CDP WebSocket E2E suite for LowTube_TV (Virtual Smart TV + Virtual Remote)."""

from __future__ import annotations

import base64
import hashlib
import http.client
import http.server
import json
import os
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request
from http import HTTPStatus
from unittest import mock

_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

import server  # noqa: E402


# ---------------------------------------------------------------------------
# Minimal RFC 6455 WebSocket Client (Python stdlib only)
# ---------------------------------------------------------------------------
class _CdpWebSocket:
    def __init__(self, ws_url: str, timeout: float = 15.0) -> None:
        parsed = urllib.parse.urlparse(ws_url)
        host = parsed.hostname or "127.0.0.1"
        port = parsed.port or 80
        path = parsed.path or "/"
        if parsed.query:
            path += "?" + parsed.query

        self._sock = socket.create_connection((host, port), timeout=timeout)
        self._sock.settimeout(timeout)
        key = base64.b64encode(os.urandom(16)).decode("ascii")
        req = (
            f"GET {path} HTTP/1.1\r\n"
            f"Host: {host}:{port}\r\n"
            f"Upgrade: websocket\r\n"
            f"Connection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {key}\r\n"
            f"Sec-WebSocket-Version: 13\r\n\r\n"
        ).encode("ascii")
        self._sock.sendall(req)

        buf = b""
        while b"\r\n\r\n" not in buf:
            chunk = self._sock.recv(4096)
            if not chunk:
                raise RuntimeError("WebSocket handshake closed")
            buf += chunk
        hdr, extra = buf.split(b"\r\n\r\n", 1)
        if b"101" not in hdr.splitlines()[0]:
            raise RuntimeError(f"WebSocket handshake failed: {hdr!r}")
        self._buf = bytearray(extra)
        self._send_lock = threading.Lock()

    def _read_exact(self, n: int) -> bytes:
        while len(self._buf) < n:
            chunk = self._sock.recv(max(4096, n - len(self._buf)))
            if not chunk:
                raise EOFError("WebSocket closed")
            self._buf.extend(chunk)
        out = bytes(self._buf[:n])
        del self._buf[:n]
        return out

    def send_text(self, text: str) -> None:
        payload = text.encode("utf-8")
        mask = os.urandom(4)
        hdr = bytearray([0x81])
        ln = len(payload)
        if ln < 126:
            hdr.append(0x80 | ln)
        elif ln < 65536:
            hdr.append(0x80 | 126)
            hdr.extend(struct.pack(">H", ln))
        else:
            hdr.append(0x80 | 127)
            hdr.extend(struct.pack(">Q", ln))
        hdr.extend(mask)
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        with self._send_lock:
            self._sock.sendall(bytes(hdr) + masked)

    def _send_pong(self, data: bytes) -> None:
        mask = os.urandom(4)
        ln = len(data)
        hdr = bytes([0x8A, 0x80 | ln]) + mask
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
        with self._send_lock:
            self._sock.sendall(hdr + masked)

    def recv_text(self) -> str:
        msg_chunks: list[bytes] = []
        while True:
            b1, b2 = self._read_exact(2)
            fin = (b1 & 0x80) != 0
            opcode = b1 & 0x0F
            masked = (b2 & 0x80) != 0
            ln = b2 & 0x7F
            if ln == 126:
                ln = struct.unpack(">H", self._read_exact(2))[0]
            elif ln == 127:
                ln = struct.unpack(">Q", self._read_exact(8))[0]
            mask = self._read_exact(4) if masked else b""
            data = self._read_exact(ln)
            if masked:
                data = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
            if opcode == 0x8:
                raise EOFError("WebSocket close frame")
            if opcode == 0x9:
                self._send_pong(data)
                continue
            if opcode == 0xA:
                continue
            if opcode in (0x1, 0x2, 0x0):
                msg_chunks.append(data)
                if fin:
                    return b"".join(msg_chunks).decode("utf-8", errors="replace")

    def close(self) -> None:
        try:
            self._sock.close()
        except Exception:
            pass


# ---------------------------------------------------------------------------
# CDP Browser & Target Session Manager
# ---------------------------------------------------------------------------
_TINY_SVG_B64 = base64.b64encode(
    b'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 16 9"><rect width="16" height="9" fill="#1E1E26"/></svg>'
).decode("ascii")


class _CdpClient:
    def __init__(self, ws_url: str) -> None:
        self._ws = _CdpWebSocket(ws_url, timeout=20.0)
        self._seq = 0
        self._lock = threading.Lock()
        self._pending: dict[int, tuple[threading.Event, dict]] = {}
        self._events_lock = threading.Lock()
        self.target_errors: dict[str, list[str]] = {}
        self.network_responses: dict[str, list[dict]] = {}
        self._alive = True
        self._reader = threading.Thread(target=self._read_loop, daemon=True)
        self._reader.start()

    def _read_loop(self) -> None:
        while self._alive:
            try:
                raw = self._ws.recv_text()
            except Exception:
                break
            try:
                msg = json.loads(raw)
            except Exception:
                continue
            if "id" in msg:
                with self._lock:
                    slot = self._pending.get(msg["id"])
                if slot is not None:
                    ev, holder = slot
                    holder["msg"] = msg
                    ev.set()
            elif "method" in msg:
                self._on_event(msg)

    def _send_async(self, method: str, params: dict, session_id: str | None = None) -> None:
        with self._lock:
            self._seq += 1
            cid = self._seq
        payload: dict = {"id": cid, "method": method, "params": params}
        if session_id:
            payload["sessionId"] = session_id
        self._ws.send_text(json.dumps(payload))

    def _on_event(self, msg: dict) -> None:
        sid = msg.get("sessionId", "browser")
        method = msg.get("method", "")
        params = msg.get("params") or {}
        if method == "Fetch.requestPaused":
            req_id = params.get("requestId", "")
            req_url = (params.get("request") or {}).get("url", "")
            if "i.ytimg.com" in req_url:
                self._send_async("Fetch.fulfillRequest", {
                    "requestId": req_id,
                    "responseCode": 200,
                    "responseHeaders": [{"name": "Content-Type", "value": "image/svg+xml"}],
                    "body": _TINY_SVG_B64,
                }, session_id=sid)
            else:
                self._send_async("Fetch.continueRequest", {"requestId": req_id}, session_id=sid)
            return
        with self._events_lock:
            if method == "Runtime.consoleAPICalled" and params.get("type") == "error":
                args = [str(a.get("value") or a.get("description") or "") for a in (params.get("args") or [])]
                self.target_errors.setdefault(sid, []).append("console.error: " + " ".join(args))
            elif method == "Runtime.exceptionThrown":
                det = params.get("exceptionDetails") or {}
                txt = det.get("text") or ""
                exc = (det.get("exception") or {}).get("description") or ""
                self.target_errors.setdefault(sid, []).append(f"exceptionThrown: {txt} {exc}".strip())
            elif method == "Log.entryAdded":
                entry = params.get("entry") or {}
                if entry.get("level") == "error":
                    url_e = entry.get("url", "")
                    txt_e = entry.get("text", "")
                    self.target_errors.setdefault(sid, []).append(
                        f"Log.error ({entry.get('source', '')}): {txt_e} [{url_e}]"
                    )
            elif method == "Network.responseReceived":
                resp = params.get("response") or {}
                self.network_responses.setdefault(sid, []).append({
                    "url": resp.get("url", ""),
                    "status": resp.get("status", 0),
                    "headers": resp.get("headers") or {},
                })

    def call(self, method: str, params: dict | None = None, session_id: str | None = None, timeout: float = 15.0) -> dict:
        with self._lock:
            self._seq += 1
            cid = self._seq
            ev = threading.Event()
            holder: dict = {}
            self._pending[cid] = (ev, holder)
        payload: dict = {"id": cid, "method": method, "params": params or {}}
        if session_id:
            payload["sessionId"] = session_id
        self._ws.send_text(json.dumps(payload))
        if not ev.wait(timeout=timeout):
            with self._lock:
                self._pending.pop(cid, None)
            raise TimeoutError(f"CDP timeout on {method}")
        with self._lock:
            self._pending.pop(cid, None)
        msg = holder["msg"]
        if "error" in msg:
            raise RuntimeError(f"CDP error on {method}: {msg['error']}")
        return msg.get("result") or {}

    def close(self) -> None:
        self._alive = False
        self._ws.close()


class _PageSession:
    def __init__(self, cdp: _CdpClient, target_id: str, session_id: str, name: str) -> None:
        self.cdp = cdp
        self.target_id = target_id
        self.session_id = session_id
        self.name = name

    def call(self, method: str, params: dict | None = None, timeout: float = 15.0) -> dict:
        return self.cdp.call(method, params, session_id=self.session_id, timeout=timeout)

    def eval(self, expr: str, await_promise: bool = False):
        res = self.call("Runtime.evaluate", {
            "expression": expr,
            "returnByValue": True,
            "awaitPromise": await_promise,
        })
        if "exceptionDetails" in res:
            raise RuntimeError(f"[{self.name}] JS eval exception: {res['exceptionDetails']}")
        return (res.get("result") or {}).get("value")

    def wait_for(self, expr: str, timeout: float = 10.0, interval: float = 0.08):
        deadline = time.monotonic() + timeout
        last_val = None
        while time.monotonic() < deadline:
            last_val = self.eval(f"Boolean({expr})")
            if last_val:
                return last_val
            time.sleep(interval)
        raise TimeoutError(f"[{self.name}] wait_for timed out: {expr!r} (last={last_val!r})")

    def navigate(self, url: str) -> None:
        self.call("Page.navigate", {"url": url})
        self.wait_for("document.readyState === 'complete'", timeout=15.0)

    def dispatch_key(self, key: str, code: str, key_code: int, text: str = "") -> None:
        base = {
            "key": key,
            "code": code,
            "windowsVirtualKeyCode": key_code,
            "nativeVirtualKeyCode": key_code,
        }
        if key == "Enter" and not text:
            down = dict(base, type="keyDown", text="\r", unmodifiedText="\r")
            self.call("Input.dispatchKeyEvent", down)
            self.call("Input.dispatchKeyEvent", dict(base, type="keyUp"))
            return
        down = dict(base, type="rawKeyDown" if not text else "keyDown")
        if text:
            down["text"] = text
            down["unmodifiedText"] = text
        self.call("Input.dispatchKeyEvent", down)
        if text:
            self.call("Input.dispatchKeyEvent", dict(base, type="char", text=text, unmodifiedText=text))
        self.call("Input.dispatchKeyEvent", dict(base, type="keyUp"))

    def type_text(self, s: str) -> None:
        for ch in s:
            kc = ord(ch.upper())
            self.dispatch_key(ch, f"Key{ch.upper()}" if ch.isalpha() else f"Digit{ch}", kc, text=ch)

    def errors(self) -> list[str]:
        errs = list(self.cdp.target_errors.get(self.session_id, []))
        unhandled = self.eval("window.__E2E_UNHANDLED__ || []") or []
        for u in unhandled:
            errs.append(f"unhandledrejection: {u}")
        return errs

    def close_target(self) -> None:
        try:
            self.cdp.call("Target.closeTarget", {"targetId": self.target_id}, timeout=5.0)
        except Exception:
            pass


# ---------------------------------------------------------------------------
# Local Range-Capable Media Fixture Server & 5xx-Tracking LowTube Handler
# ---------------------------------------------------------------------------
def _make_media_handler(media_files: dict[str, bytes]):
    class _MediaHandler(http.server.BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):
            pass

        def do_GET(self):
            self.close_connection = True
            name = urllib.parse.urlparse(self.path).path.lstrip("/")
            data = media_files.get(name)
            if data is None:
                self.send_response(404)
                self.send_header("Content-Length", "0")
                self.send_header("Connection", "close")
                self.end_headers()
                return
            total = len(data)
            ctype = "audio/mp4" if name.endswith(".m4a") else "video/mp4"
            rng = self.headers.get("Range", "")
            if rng.startswith("bytes="):
                spec = rng[len("bytes="):].split(",", 1)[0].strip()
                s_str, e_str = spec.split("-", 1)
                start = int(s_str) if s_str else 0
                end = int(e_str) if e_str else total - 1
                end = min(end, total - 1)
                if start > end or start < 0:
                    self.send_response(416)
                    self.send_header("Content-Range", f"bytes */{total}")
                    self.send_header("Content-Length", "0")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    return
                chunk = data[start : end + 1]
                self.send_response(206)
                self.send_header("Content-Type", ctype)
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
                self.send_header("Content-Length", str(len(chunk)))
                self.send_header("Connection", "close")
                self.end_headers()
                self.wfile.write(chunk)
                return

            self.send_response(200)
            self.send_header("Content-Type", ctype)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(total))
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(data)

    return _MediaHandler


def _make_recording_handler(http_5xx_log: list[tuple[int, str]], log_lock: threading.Lock):
    class _RecordingLowTubeHandler(server.LowTubeHandler):
        def send_response(self, code, message=None):
            try:
                if int(code) >= 500:
                    with log_lock:
                        http_5xx_log.append((int(code), getattr(self, "path", "")))
            except Exception:
                pass
            super().send_response(code, message)

    return _RecordingLowTubeHandler


def _find_browser_binary() -> str:
    candidates = [
        r"C:\Program Files\Google\Chrome\Application\chrome.exe",
        r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
        r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
        r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    ]
    for c in candidates:
        if os.path.isfile(c):
            return c
    for name in ("google-chrome", "chromium", "chromium-browser", "chrome", "msedge"):
        p = shutil.which(name)
        if p:
            return p
    raise FileNotFoundError("No Chrome or Edge binary found for CDP E2E suite")


def _find_ffmpeg() -> str:
    local_ff = os.path.join(_ROOT, "bin", "ffmpeg.exe" if os.name == "nt" else "ffmpeg")
    if os.path.isfile(local_ff):
        return local_ff
    found = shutil.which("ffmpeg")
    if found:
        return found
    raise FileNotFoundError("No ffmpeg binary found in bin/ or PATH")


def _generate_synthetic_media(tmpdir: str) -> dict[str, bytes]:
    ff = _find_ffmpeg()
    v_p = os.path.join(tmpdir, "v_dash.mp4")
    a_p = os.path.join(tmpdir, "a_dash.m4a")
    c_p = os.path.join(tmpdir, "clip.mp4")

    cmds = [
        [
            ff, "-y", "-f", "lavfi", "-i", "testsrc=size=320x180:rate=25:duration=15",
            "-c:v", "libx264", "-profile:v", "baseline", "-pix_fmt", "yuv420p",
            "-g", "25", "-keyint_min", "25", "-sc_threshold", "0",
            "-movflags", "+dash+global_sidx", "-frag_duration", "3000000", v_p,
        ],
        [
            ff, "-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100:duration=15",
            "-c:a", "aac", "-b:a", "64k",
            "-movflags", "+dash+global_sidx", "-frag_duration", "3000000", a_p,
        ],
        [
            ff, "-y", "-f", "lavfi", "-i", "testsrc=size=320x180:rate=25:duration=15",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100:duration=15",
            "-c:v", "libx264", "-profile:v", "baseline", "-pix_fmt", "yuv420p",
            "-g", "25", "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart", c_p,
        ],
    ]
    for cmd in cmds:
        res = subprocess.run(cmd, capture_output=True, text=True)
        if res.returncode != 0:
            raise RuntimeError(f"ffmpeg failed ({res.returncode}): {res.stderr[-500:]}")

    return {
        "v_dash.mp4": open(v_p, "rb").read(),
        "a_dash.m4a": open(a_p, "rb").read(),
        "clip.mp4": open(c_p, "rb").read(),
    }


def _launch_chrome(user_data_dir: str) -> tuple[subprocess.Popen, str]:
    browser = _find_browser_binary()
    args = [
        browser,
        "--headless=new",
        "--no-first-run",
        "--no-default-browser-check",
        "--disable-gpu",
        "--mute-audio",
        "--autoplay-policy=no-user-gesture-required",
        "--allow-file-access-from-files",
        "--remote-debugging-port=0",
        f"--user-data-dir={user_data_dir}",
        "about:blank",
    ]
    proc = subprocess.Popen(
        args,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.PIPE,
        text=True,
    )
    port_file = os.path.join(user_data_dir, "DevToolsActivePort")
    deadline = time.monotonic() + 15.0
    while time.monotonic() < deadline:
        if os.path.isfile(port_file):
            try:
                lines = open(port_file, "r", encoding="utf-8").read().strip().splitlines()
                if len(lines) >= 2:
                    port = int(lines[0].strip())
                    ws_path = lines[1].strip()
                    return proc, f"ws://127.0.0.1:{port}{ws_path}"
            except Exception:
                pass
        if proc.poll() is not None:
            err = proc.stderr.read() if proc.stderr else ""
            raise RuntimeError(f"Chrome exited early ({proc.returncode}): {err}")
        time.sleep(0.1)
    raise TimeoutError("Timed out waiting for Chrome DevToolsActivePort")


def _http_json(port: int, method: str, path: str, body: dict | None = None):
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        raw = json.dumps(body).encode("utf-8") if body is not None else None
        hdrs = {"Content-Type": "application/json"} if body is not None else {}
        conn.request(method, path, body=raw, headers=hdrs)
        resp = conn.getresponse()
        return resp.status, json.loads(resp.read().decode("utf-8"))
    finally:
        conn.close()


# ---------------------------------------------------------------------------
# Main E2E Runner (Scenarios 1..3, 5..6)
# ---------------------------------------------------------------------------
def run_e2e() -> None:
    tmpdir_obj = tempfile.TemporaryDirectory()
    tmpdir = tmpdir_obj.name
    media_dir = os.path.join(tmpdir, "media")
    chrome_dir = os.path.join(tmpdir, "chrome_profile")
    os.makedirs(media_dir, exist_ok=True)
    os.makedirs(chrome_dir, exist_ok=True)

    orig_db_path = server.DB_PATH
    orig_cookies_path = server.MANAGED_COOKIES_PATH
    orig_account_info = dict(server.ACCOUNT_INFO)
    orig_cookie_opts = dict(server._COOKIE_OPTS)

    server.close_db()
    server._close_all_ydl_lanes()

    media_httpd = None
    lt_httpd = None
    chrome_proc = None
    cdp = None
    sessions: list[_PageSession] = []

    try:
        media_files = _generate_synthetic_media(media_dir)
        media_httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _make_media_handler(media_files))
        media_port = media_httpd.server_address[1]
        threading.Thread(target=media_httpd.serve_forever, daemon=True).start()

        # Isolate server globals
        server.MANAGED_COOKIES_PATH = os.path.join(tmpdir, "cookies.txt")
        server._set_account_none()
        server.ACCOUNT_INFO.update({"enabled": True, "source": "cookies", "label": "e2e@local"})
        server.init_db(os.path.join(tmpdir, "e2e.db"))
        server._video_cache.evict_where(lambda _k, _v: True)
        server._sponsorblock_cache.evict_where(lambda _k, _v: True)
        server._subs_cache.evict_where(lambda _k, _v: True)
        server._suggest_cache.evict_where(lambda _k, _v: True)
        server._clear_feed_mem_cache()
        with server._tv_lock:
            server._tv_devices.clear()
            server._playback_queue.clear()

        # Seed SVG thumb + 60-item feed, History, Watch Later, RSS
        svg_thumb = "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 16 9'%3E%3Crect width='16' height='9' fill='%231E1E26'/%3E%3C/svg%3E"
        xss_title = '<img src=x onerror="window.__XSS_FIRED=1"> & "quoted" \'single\''
        rec_items = [
            {
                "id": "VTVTEST0001",
                "title": "Synthetic 4K Test Video",
                "channel": "LowTube Lab",
                "thumb": svg_thumb,
                "duration": "0:15",
                "is_live": False,
            },
            {
                "id": "VXSS0000001",
                "title": xss_title,
                "channel": "XSS <script>window.__XSS_FIRED=2</script>",
                "thumb": svg_thumb,
                "duration": "1:00",
                "is_live": False,
            },
        ] + [
            {
                "id": f"VFEED{i:06d}",
                "title": f"Feed Video #{i}",
                "channel": f"Channel {i % 5}",
                "thumb": svg_thumb,
                "duration": "3:20",
                "is_live": False,
            }
            for i in range(3, 61)
        ]

        db = server.get_db()
        db.set_feed_cache("rec", rec_items, 60, fetched_at=time.time())
        db.set_feed_cache("subs", rec_items[:12], 60, fetched_at=time.time())
        db.record_progress("VHIST000001", 30.0, title="History One", channel="Hist Ch", thumb=svg_thumb, duration=120, force=True)
        db.record_progress("VHIST000002", 45.0, title="History Two", channel="Hist Ch", thumb=svg_thumb, duration=120, force=True)
        db.record_progress("VXSS0000001", 12.0, title=xss_title, channel="XSS Ch", thumb=svg_thumb, duration=120, force=True)
        db.record_progress("VTVTEST0001", 6.0, title="Synthetic 4K Test Video", channel="LowTube Lab", thumb=svg_thumb, duration=15, force=True)
        db.mutate_watch_later("add", "VWL00000001", title="Watch Later One", channel="WL Ch", thumb=svg_thumb, duration=90)

        rss_cid = "UC1111111111111111111111"
        db.rss_add_channels([(rss_cid, "RSS Test Channel")])
        db.rss_upsert_videos(
            rss_cid,
            [{"id": "VRSS0000001", "title": "RSS Episode 1", "channel": "RSS Test Channel", "thumb": svg_thumb, "published_at": int(time.time())}],
            etag='"e1"',
            last_modified="",
            fetched_at=time.time(),
            use_uulf=0,
            channel_title="RSS Test Channel",
        )

        # Synthetic /api/video info & mocks
        sub_tracks_150 = {
            "uk": [{"ext": "json3", "url": "https://www.youtube.com/api/timedtext?v=VTVTEST0001&lang=uk", "name": "Ukrainian"}],
            "en": [{"ext": "json3", "url": "https://www.youtube.com/api/timedtext?v=VTVTEST0001&lang=en", "name": "English"}],
        }
        for k in range(148):
            code = f"l{k:03d}"
            sub_tracks_150[code] = [{"ext": "vtt", "url": f"https://www.youtube.com/api/timedtext?v=VTVTEST0001&lang={code}", "name": f"Lang {k}"}]

        synthetic_info = {
            "id": "VTVTEST0001",
            "title": "Synthetic 4K Test Video",
            "uploader": "LowTube Lab",
            "channel": "LowTube Lab",
            "thumbnail": svg_thumb,
            "duration": 15,
            "is_live": False,
            "formats": [
                {
                    "format_id": "137",
                    "ext": "mp4",
                    "vcodec": "avc1.42e01e",
                    "acodec": "none",
                    "width": 320,
                    "height": 180,
                    "fps": 25,
                    "tbr": 250,
                    "protocol": "https",
                    "url": f"http://127.0.0.1:{media_port}/v_dash.mp4",
                },
                {
                    "format_id": "140",
                    "ext": "m4a",
                    "vcodec": "none",
                    "acodec": "mp4a.40.2",
                    "abr": 64,
                    "tbr": 64,
                    "language": "uk",
                    "language_preference": 10,
                    "format_note": "Ukrainian original",
                    "protocol": "https",
                    "url": f"http://127.0.0.1:{media_port}/a_dash.m4a",
                },
                {
                    "format_id": "140-d",
                    "ext": "m4a",
                    "vcodec": "none",
                    "acodec": "mp4a.40.2",
                    "abr": 128,
                    "tbr": 128,
                    "language": "en",
                    "language_preference": -10,
                    "format_note": "English (auto-dubbed)",
                    "protocol": "https",
                    "url": f"http://127.0.0.1:{media_port}/a_dash.m4a",
                },
                {
                    "format_id": "18",
                    "ext": "mp4",
                    "vcodec": "avc1.42e01e",
                    "acodec": "mp4a.40.2",
                    "width": 320,
                    "height": 180,
                    "fps": 25,
                    "tbr": 320,
                    "protocol": "https",
                    "url": f"http://127.0.0.1:{media_port}/clip.mp4",
                },
            ],
            "subtitles": sub_tracks_150,
            "automatic_captions": {},
        }

        def _fake_fetch_video_info(vid, codec="auto", force_refresh=False, allow_js_fallback=True):
            return server._slim_from_info(synthetic_info)

        def _fake_search(q):
            return rec_items[:8]

        def _fake_suggest(q):
            return {"query": q, "suggestions": [f"{q} hdr", f"{q} nature"]}

        def _fake_sb(vid):
            if vid == "VTVTEST0001":
                return [{"start": 7.0, "end": 10.0, "category": "sponsor", "actionType": "skip", "uuid": "sb-test-1"}]
            return []

        def _fake_subs(vid, lang, is_auto=False, tlang=""):
            return 200, {"lang": lang, "tlang": tlang, "cues": [[0, 4000, "Cue 1"], [4000, 15000, "Привіт ТВ"]]}

        orig_get_resume = db.get_resume_sec
        def _e2e_get_resume(vid, duration_hint=None):
            if vid == "VTVTEST0001":
                return 6.0
            return orig_get_resume(vid, duration_hint)

        http_5xx_log: list[tuple[int, str]] = []
        http_5xx_lock = threading.Lock()
        lt_httpd = server._LowTubeServer(("127.0.0.1", 0), _make_recording_handler(http_5xx_log, http_5xx_lock))
        lt_port = lt_httpd.server_address[1]
        threading.Thread(target=lt_httpd.serve_forever, daemon=True).start()
        base_http = f"http://127.0.0.1:{lt_port}"

        with mock.patch.object(server, "fetch_video_info", side_effect=_fake_fetch_video_info), \
             mock.patch.object(server, "search_youtube", side_effect=_fake_search), \
             mock.patch.object(server, "fetch_suggest", side_effect=_fake_suggest), \
             mock.patch.object(server, "fetch_sponsorblock", side_effect=_fake_sb), \
             mock.patch.object(server, "fetch_subtitles", side_effect=_fake_subs), \
             mock.patch.object(db, "get_resume_sec", side_effect=_e2e_get_resume):

            chrome_proc, ws_url = _launch_chrome(chrome_dir)
            cdp = _CdpClient(ws_url)

            def _open_tab(name: str, w: int, h: int, ua: str, mobile: bool = False, inject_tizen: bool = False, isolated_ctx: bool = False) -> _PageSession:
                create_params = {"url": "about:blank"}
                if isolated_ctx:
                    bc_id = cdp.call("Target.createBrowserContext")["browserContextId"]
                    create_params["browserContextId"] = bc_id
                tid = cdp.call("Target.createTarget", create_params)["targetId"]
                sid = cdp.call("Target.attachToTarget", {"targetId": tid, "flatten": True})["sessionId"]
                ps = _PageSession(cdp, tid, sid, name)
                sessions.append(ps)
                ps.call("Page.enable")
                ps.call("Runtime.enable")
                ps.call("Log.enable")
                ps.call("Network.enable")
                ps.call("Fetch.enable", {
                    "patterns": [
                        {"urlPattern": "*i.ytimg.com*", "requestStage": "Request"},
                    ]
                })
                ps.call("Emulation.setDeviceMetricsOverride", {
                    "width": w, "height": h, "deviceScaleFactor": 1, "mobile": mobile,
                })
                ps.call("Network.setUserAgentOverride", {"userAgent": ua})
                shim = """
                window.__E2E_UNHANDLED__ = [];
                window.addEventListener('unhandledrejection', function(ev) {
                  window.__E2E_UNHANDLED__.push(String(ev && ev.reason ? ev.reason : 'rejection'));
                });
                (function() {
                  window.__FS_DOC_CALLS__ = 0;
                  window.__FS_VID_CALLS__ = 0;
                  window.__FS_EXIT_CALLS__ = 0;
                  window.__FS_EL__ = null;
                  window.__FS_REJECT_NEXT__ = false;
                  Object.defineProperty(document, 'fullscreenElement', {
                    configurable: true,
                    get: function() { return window.__FS_EL__; }
                  });
                  Object.defineProperty(document, 'webkitFullscreenElement', {
                    configurable: true,
                    get: function() { return window.__FS_EL__; }
                  });
                  var reqFn = function() {
                    if (this === document.documentElement) {
                      window.__FS_DOC_CALLS__++;
                      if (window.__FS_REJECT_NEXT__) {
                        window.__FS_REJECT_NEXT__ = false;
                        return Promise.reject(new Error('Fullscreen denied'));
                      }
                      window.__FS_EL__ = this;
                      try { document.dispatchEvent(new Event('fullscreenchange')); } catch (e) {}
                      return Promise.resolve();
                    }
                    if (this && this.tagName === 'VIDEO') {
                      window.__FS_VID_CALLS__++;
                      return Promise.resolve();
                    }
                    return Promise.resolve();
                  };
                  Element.prototype.requestFullscreen = reqFn;
                  Element.prototype.webkitRequestFullscreen = reqFn;
                  var exitFn = function() {
                    window.__FS_EXIT_CALLS__++;
                    window.__FS_EL__ = null;
                    try { document.dispatchEvent(new Event('fullscreenchange')); } catch (e) {}
                    return Promise.resolve();
                  };
                  document.exitFullscreen = exitFn;
                  document.webkitExitFullscreen = exitFn;
                })();
                """
                if inject_tizen:
                    shim += """
                    window.__TIZEN_KEYS__ = [];
                    window.tizen = {
                      tvinputdevice: {
                        registerKeyBatch: function(keys) {
                          window.__TIZEN_KEYS__ = window.__TIZEN_KEYS__.concat(keys || []);
                        }
                      }
                    };
                    window.__SCREENSAVER_CALLS__ = [];
                    window.__THROW_SCREENSAVER = false;
                    window.webapis = {
                      appcommon: {
                        AppCommonScreenSaverState: { SCREEN_SAVER_OFF: 0, SCREEN_SAVER_ON: 1 },
                        setScreenSaver: function(st) {
                          window.__SCREENSAVER_CALLS__.push(st);
                          if (window.__THROW_SCREENSAVER) {
                            throw new Error('NotSupportedError: postMessageAndAwaitResponse is not a function');
                          }
                        }
                      }
                    };
                    """
                ps.call("Page.addScriptToEvaluateOnNewDocument", {"source": shim})
                return ps

            # ===============================================================
            # SCENARIO 1: Virtual Samsung Smart TV (1920x1080) + Tizen Shim
            # ===============================================================
            tizen_ua = "Mozilla/5.0 (SMART-TV; Linux; Tizen 3.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/3.0 TV Safari/538.1"
            tv = _open_tab("SamsungTV", 1920, 1080, tizen_ua, mobile=False, inject_tizen=True)
            tv.navigate(f"{base_http}/tv")
            tv.wait_for("document.querySelectorAll('#grid .card').length >= 12", timeout=10.0)

            dash_resps = [r for r in cdp.network_responses.get(tv.session_id, []) if "/static/dash.js" in r["url"]]
            assert dash_resps and dash_resps[0]["status"] == 200, dash_resps
            dash_cl = int({k.lower(): v for k, v in dash_resps[0]["headers"].items()}.get("content-length", "0"))
            legacy_sizes = {
                os.path.getsize(os.path.join(_ROOT, "static", "dash.legacy.min.js")),
                os.path.getsize(os.path.join(_ROOT, "static", "dash.legacy.min.js.gz")),
            }
            assert dash_cl in legacy_sizes, f"Expected legacy dash.js size in {legacy_sizes}, got {dash_cl}"

            bg = tv.eval("getComputedStyle(document.body).backgroundColor")
            assert bg == "rgb(11, 11, 13)", f"Unexpected background: {bg}"
            remote_txt = tv.eval("document.getElementById('remote-url').textContent")
            assert "/remote" in remote_txt, remote_txt
            tizen_keys = tv.eval("window.__TIZEN_KEYS__")
            for must_k in ("ColorF0Red", "ColorF1Green", "ColorF2Yellow", "ColorF3Blue", "Caption", "MediaPlayPause"):
                assert must_k in tizen_keys, f"Missing Tizen key {must_k}"
            for bad_k in ("VolumeUp", "VolumeDown", "VolumeMute"):
                assert bad_k not in tizen_keys, f"Forbidden volume key registered: {bad_k}"

            tv_dev_id = tv.eval("localStorage.getItem('lowtube_device_id')")
            assert tv_dev_id, "tvDeviceId missing"
            deadline = time.monotonic() + 5.0
            st_tv = None
            while time.monotonic() < deadline:
                _, s_tmp = _http_json(lt_port, "GET", f"/api/tv/state?device_id={tv_dev_id}")
                if s_tmp.get("client_caps"):
                    st_tv = s_tmp
                    break
                time.sleep(0.1)
            assert st_tv and st_tv["client_caps"]["is_legacy_tv"] is True, st_tv
            assert st_tv["client_caps"]["dash_loaded"] is True
            assert st_tv["client_caps"]["hls_loaded"] is True
            assert st_tv["client_caps"]["last_js_error"] == ""
            assert tv.eval("window.__XSS_FIRED === undefined"), "XSS payload executed on TV grid!"
            tv_xss_txt = tv.eval("document.querySelector('#grid .card[data-vid=\"VXSS0000001\"] .card-title').textContent")
            assert tv_xss_txt == xss_title, f"Unexpected TV escaped title: {tv_xss_txt!r}"
            print("PASS Scenario 1: Virtual Samsung Smart TV + Tizen Shim + Legacy Routing + TV XSS Guard")

            # ===============================================================
            # SCENARIO 2: Virtual D-Pad Navigation, Focus & Thumbnail Window
            # ===============================================================
            tv.eval("document.getElementById('q').focus();")
            tv.type_text("4k")
            tv.wait_for("document.getElementById('suggest-list').classList.contains('open')", timeout=4.0)
            tv.dispatch_key("ArrowDown", "ArrowDown", 40)
            tv.dispatch_key("Enter", "Enter", 13)
            tv.wait_for("document.querySelectorAll('#grid .card').length === 8", timeout=5.0)

            # Move up to feed pills and verify tab switching never lands on hidden pills
            tv.dispatch_key("ArrowUp", "ArrowUp", 38)
            for _ in range(3):
                if tv.eval("document.activeElement.classList.contains('feed-pill')"):
                    break
                tv.dispatch_key("ArrowUp", "ArrowUp", 38)
            assert tv.eval("document.activeElement.classList.contains('feed-pill') && !document.activeElement.classList.contains('hidden')")

            # Switch tabs via D-pad Left/Right + Enter without landing on hidden pills
            tv.eval("document.getElementById('tab-history').focus();")
            tv.dispatch_key("Enter", "Enter", 13)
            tv.wait_for("document.getElementById('tab-history').classList.contains('active') && document.querySelectorAll('#grid .card').length >= 1", timeout=4.0)
            tv.dispatch_key("ArrowUp", "ArrowUp", 38)
            assert tv.eval("document.activeElement.id === 'tab-history'")
            tv.dispatch_key("ArrowRight", "ArrowRight", 39)
            assert tv.eval("document.activeElement.id === 'tab-wl'")
            tv.dispatch_key("Enter", "Enter", 13)
            tv.wait_for("document.getElementById('tab-wl').classList.contains('active') && document.querySelectorAll('#grid .card').length >= 1", timeout=4.0)
            tv.dispatch_key("ArrowUp", "ArrowUp", 38)
            assert tv.eval("document.activeElement.id === 'tab-wl'")
            tv.dispatch_key("ArrowLeft", "ArrowLeft", 37)
            tv.dispatch_key("ArrowLeft", "ArrowLeft", 37)
            assert tv.eval("document.activeElement.id === 'tab-rss'")
            tv.dispatch_key("Enter", "Enter", 13)
            tv.wait_for("document.getElementById('tab-rss').classList.contains('active') && document.querySelectorAll('#grid .card').length >= 1", timeout=4.0)
            tv.dispatch_key("ArrowUp", "ArrowUp", 38)
            assert tv.eval("document.activeElement.id === 'tab-rss'")
            tv.dispatch_key("ArrowLeft", "ArrowLeft", 37)
            tv.dispatch_key("ArrowLeft", "ArrowLeft", 37)
            assert tv.eval("document.activeElement.id === 'tab-rec'")
            tv.dispatch_key("Enter", "Enter", 13)
            tv.wait_for("document.querySelectorAll('#grid .card').length === 60", timeout=5.0)

            # Card 0 is already focused by renderGrid; navigate 10 rows down and 5 rows up
            assert tv.eval("document.activeElement.classList.contains('card')")
            for step in range(10):
                tv.dispatch_key("ArrowDown", "ArrowDown", 40)
                is_body = tv.eval("document.activeElement === document.body")
                assert not is_body, f"Focus escaped to body at down step {step}"
                hyd = tv.eval("document.querySelectorAll('#grid .card .thumb img[src]').length")
                assert hyd <= 36, f"Hydrated thumbnails exceeded 36: {hyd}"
            for step in range(5):
                tv.dispatch_key("ArrowUp", "ArrowUp", 38)
                is_body = tv.eval("document.activeElement === document.body")
                assert not is_body, f"Focus escaped to body at up step {step}"
                hyd = tv.eval("document.querySelectorAll('#grid .card .thumb img[src]').length")
                assert hyd <= 36, f"Hydrated thumbnails exceeded 36: {hyd}"

            # Virtual color keys: Yellow (405) toggles Watch Later on focused card
            focused_vid = tv.eval("document.activeElement.dataset.vid")
            assert focused_vid
            tv.dispatch_key("ColorF2Yellow", "ColorF2Yellow", 405)
            time.sleep(0.25)
            _, wl_data = _http_json(lt_port, "GET", "/api/watch_later")
            assert any(it["id"] == focused_vid for it in wl_data["items"]), "Yellow key did not add to Watch Later"

            # Red (403) in History removes item while keeping focus on a valid card
            tv.eval("document.getElementById('tab-history').click();")
            tv.wait_for("document.getElementById('tab-history').classList.contains('active') && document.querySelectorAll('#grid .card').length >= 2", timeout=4.0)
            tv.eval("document.querySelector('#grid .card[data-vid=\"VHIST000001\"]').focus();")
            tv.dispatch_key("ColorF0Red", "ColorF0Red", 403)
            tv.wait_for("!document.querySelector('#grid .card[data-vid=\"VHIST000001\"]')", timeout=4.0)
            assert tv.eval("document.activeElement.classList.contains('card')"), "Focus lost after Red delete in History"

            # Green (404) refreshes feed
            tv.dispatch_key("ColorF1Green", "ColorF1Green", 404)
            time.sleep(0.2)
            print("PASS Scenario 2: Virtual D-Pad Navigation, Focus & Row-Window Thumbnails")

            # ===============================================================
            # SCENARIO 3: Synthetic Playback, Resume, SB + Undo, Burst Seek, CC, Fault Injection
            # ===============================================================
            tv.eval("document.getElementById('tab-rec').click();")
            tv.wait_for("document.querySelector('#grid .card[data-vid=\"VTVTEST0001\"]')", timeout=5.0)
            tv.eval("window.__FS_EL__ = null; window.__FS_DOC_CALLS__ = 0; window.__FS_VID_CALLS__ = 0; window.__FS_EXIT_CALLS__ = 0;")
            tv.eval("document.querySelector('#grid .card[data-vid=\"VTVTEST0001\"]').focus();")
            tv.dispatch_key("Enter", "Enter", 13)

            tv.wait_for(
                "document.getElementById('player-view').classList.contains('active') && "
                "!document.getElementById('vid').paused && "
                "document.getElementById('vid').readyState >= 2",
                timeout=10.0,
            )
            assert tv.eval("window.__FS_DOC_CALLS__") >= 1, "Expected documentElement fullscreen request on video open"
            assert tv.eval("window.__FS_VID_CALLS__") == 0, "Fullscreen must never target <video id='vid'>"
            assert tv.eval("document.fullscreenElement === document.documentElement"), "Expected documentElement to be fullscreenElement"
            assert tv.eval("document.getElementById('vid').getAttribute('tabindex') === '-1'"), "vid tabindex must be -1"
            assert tv.eval("document.activeElement && document.activeElement.id === 'vid'"), (
                f"Expected activeElement vid, got {tv.eval('document.activeElement && (document.activeElement.id || document.activeElement.tagName)')}"
            )
            toast_txt = tv.eval("document.getElementById('toast').textContent")
            assert "0:06" in toast_txt, f"Expected resume toast 0:06, got {toast_txt!r}"
            ss_calls = tv.eval("window.__SCREENSAVER_CALLS__")
            assert 0 in ss_calls, f"setScreenSaver(0) not called: {ss_calls}"

            # Ensure [7.0, 10.0] is buffered before crossing 7.0s so skip triggers deterministically near 7.0s
            tv.wait_for(
                "(function(){ var v=document.getElementById('vid'); "
                "for (var i=0; i<v.buffered.length; i++){ if (v.buffered.end(i) >= 10.1) return true; } "
                "return false; })()",
                timeout=6.0,
            )
            tv.eval("var v=document.getElementById('vid'); if (v.currentTime > 6.8 && v.currentTime < 9.9) v.currentTime = 6.2;")

            # Wait for SponsorBlock [7.0, 10.0] auto-skip
            tv.wait_for("document.getElementById('vid').currentTime >= 9.9", timeout=8.0)

            # Tizen Blue (406) Undo skip -> seeks back near 7.0 without re-skipping
            tv.dispatch_key("ColorF3Blue", "ColorF3Blue", 406)
            tv.wait_for("document.getElementById('vid').currentTime < 9.0", timeout=3.0)
            time.sleep(0.8)
            cur_after_undo = tv.eval("document.getElementById('vid').currentTime")
            assert cur_after_undo < 9.8, f"SponsorBlock re-skipped after undo: {cur_after_undo}"

            # Burst seek: 4x ArrowRight in <120ms -> wait 0.4s
            # Seek back to 1.0s first so +40s doesn't hit 15s EOF immediately; wait: 2x ArrowRight from 1.0s?
            # Requirement says: "Press ArrowRight 4 times in 120ms -> burst-debounce commits cleanly"
            # Wait: at 15s clip, +40s hits duration (15s) and triggers onended -> closePlayer!
            # Wait! Let's check! If video is 15s and we are at ~7.5s, 4x ArrowRight (+40s) clamps to dur (15.0s) and immediately fires onended!
            # Let's check: if onended fires, closePlayer() runs before Settings/CC/Pause/Play!
            # So let's pause or test Settings + CC + Fault Injection BEFORE burst-seeking to EOF, OR seek with ArrowLeft 4 times? No, the test specifies ArrowRight 4 times!
            # Wait: what if we test Settings, CC, Pause/Play fault injection FIRST, or keep video duration? No, in tv.html queueBurstSeek clamps `Math.min(dur, base + stepSec)`. If we pause at 2.0s or seek to 0.5s? Wait: 4x ArrowRight = +40s which is > 15s! Even from 0s, +40s >= 15s -> vid.currentTime = 15 -> ended!
            # Wait: if `vid.paused` is true when commitPendingSeek sets `vid.currentTime = 15`, does HTML5 video fire `ended` while paused, OR does our 15s synthetic clip need to be 60s?
            # Let's check Scenario 3 spec: "a real 15-second synthetic H.264+AAC clip" AND "Press ArrowRight 4 times in 120ms -> burst-debounce commits cleanly."
            # If we test Pause (19) -> Play (415), Settings, CC FIRST, OR if we pause before burst-seek? Let's test what Chrome does when `vid.currentTime = vid.duration` while paused vs playing, OR run Settings + CC + Fault Injection before burst seek so even if burst seek hits 15s it commits cleanly!
            # Wait: if burst seek hits 15s and fires `onended`, `onended` calls `playNextVideo()` -> `closePlayer()`! Then `Back (10009)` at the end wouldn't be closing an active player!
            # How does burst seek work? If `vid.paused` is true, setting `vid.currentTime = 15` in Chrome still sets `ended` or doesn't auto-fire `onended`? Actually in HTML5, seeking to `duration` while paused does NOT fire `ended` until `play()`, OR we can test Settings/CC/Pause+Play at t=5..9s, OR wait: if `vid.currentTime = 15` while paused doesn't fire `onended`, let's check! Better yet, in Scenario 3:
            # 1) Play -> Resume 0:06 -> SponsorBlock auto-skip >10 -> Blue (406) Undo -> t ~ 7.8s
            # 2) Press 's' -> Settings (2 audio, <=10 sub tracks) -> Escape
            # 3) Press Caption (10221) -> CC "Привіт ТВ" + OSD shift check
            # 4) Set __THROW_SCREENSAVER = true -> Pause (19) -> Play (415)
            # 5) Seek back to 0.5s (`vid.currentTime = 0.5`), Pause (19), press ArrowRight 4x in 120ms -> burst-debounce commits cleanly (vid.currentTime == 15 without errors!), then Back (10009) closes player!
            # Wait: if vid is paused and currentTime jumps to 15, does `inPlayer` stay true so Back (10009) closes player? Let's verify!
            tv.dispatch_key("s", "KeyS", 83)
            tv.wait_for("document.getElementById('settings-popup').classList.contains('open')", timeout=3.0)
            audio_cnt = tv.eval("document.querySelectorAll('#sp-audio-list .sp-row').length")
            assert audio_cnt == 2, f"Expected 2 audio tracks, got {audio_cnt}"
            assert tv.eval("document.querySelector('#sp-audio-list .sp-row[data-alang=\"uk:orig\"]').classList.contains('selected')")
            sub_rows_non_tlang = tv.eval(
                "Array.prototype.slice.call(document.querySelectorAll('#sp-sub-list .sp-row'))"
                ".filter(function(r){ return r.dataset.subLang !== 'off' && !r.dataset.subTlang; }).length"
            )
            assert 1 <= sub_rows_non_tlang <= 10, f"Subtitle cap failed: {sub_rows_non_tlang}"
            tv.dispatch_key("GoBack", "BrowserBack", 10009)
            tv.wait_for("!document.getElementById('settings-popup').classList.contains('open')", timeout=3.0)

            # Caption (10221) -> CC overlay & OSD shift
            tv.eval("if (document.getElementById('vid').currentTime < 4.2) document.getElementById('vid').currentTime = 4.5;")
            tv.dispatch_key("Caption", "Caption", 10221)
            tv.wait_for("document.getElementById('sub-text').textContent === 'Привіт ТВ'", timeout=4.0)
            tv.eval("document.getElementById('osd').classList.add('visible');")
            tv.wait_for("parseFloat(getComputedStyle(document.getElementById('sub-overlay')).bottom) >= 160", timeout=4.0)
            bottom_with_osd = tv.eval("document.getElementById('sub-overlay').getBoundingClientRect().bottom")
            tv.eval("document.getElementById('osd').classList.remove('visible');")
            tv.wait_for("parseFloat(getComputedStyle(document.getElementById('sub-overlay')).bottom) <= 52", timeout=4.0)
            bottom_no_osd = tv.eval("document.getElementById('sub-overlay').getBoundingClientRect().bottom")
            assert bottom_with_osd < bottom_no_osd, f"CC did not shift up with OSD: with={bottom_with_osd}, without={bottom_no_osd}"

            # Screensaver fault injection during Pause (19) / Play (415)
            tv.eval("window.__THROW_SCREENSAVER = true;")
            tv.dispatch_key("MediaPause", "MediaPause", 19)
            tv.wait_for("document.getElementById('vid').paused === true", timeout=3.0)
            tv.dispatch_key("MediaPlay", "MediaPlay", 415)
            tv.wait_for("document.getElementById('vid').paused === false", timeout=3.0)

            # Verify cursor auto-hides when OSD hides during playback
            tv.eval("document.getElementById('vid').currentTime = 1.0;")
            tv.wait_for(
                "!document.getElementById('osd').classList.contains('visible') && "
                "document.documentElement.classList.contains('hide-cursor')",
                timeout=6.0,
            )
            assert tv.eval("document.getElementById('player-view').classList.contains('hide-cursor')"), (
                "Expected #player-view to have hide-cursor when OSD hides"
            )

            # 4x ArrowRight burst seek within 120ms (while paused so 15s clip doesn't immediately fire ended)
            tv.dispatch_key("MediaPause", "MediaPause", 19)
            tv.wait_for("document.getElementById('vid').paused === true", timeout=3.0)
            tv.eval("document.getElementById('vid').currentTime = 1.0;")
            for _ in range(4):
                tv.dispatch_key("ArrowRight", "ArrowRight", 39)
                time.sleep(0.02)
            time.sleep(0.5)
            burst_time = tv.eval("document.getElementById('vid').currentTime")
            if burst_time < 14.5:
                diag = tv.eval("({t: document.getElementById('toast').textContent, dur: document.getElementById('vid').duration, seeking: document.getElementById('vid').seeking, rs: document.getElementById('vid').readyState, ae: document.activeElement.id || document.activeElement.tagName})")
                raise AssertionError(f"Burst seek did not commit forward: {burst_time}, diag={diag}")

            # Back (10009) closes player, reuses <video> with src cleared, calls setScreenSaver(1), flushes SQLite
            tv.dispatch_key("GoBack", "BrowserBack", 10009)
            tv.wait_for("!document.getElementById('player-view').classList.contains('active')", timeout=4.0)
            assert not tv.eval("document.documentElement.classList.contains('hide-cursor')"), (
                "hide-cursor must be cleared on documentElement after closePlayer()"
            )
            assert not tv.eval("document.getElementById('player-view').classList.contains('hide-cursor')"), (
                "hide-cursor must be cleared on #player-view after closePlayer()"
            )
            assert tv.eval("window.__FS_EXIT_CALLS__") == 0, "closePlayer() must not exit browser fullscreen"
            assert tv.eval("document.fullscreenElement === document.documentElement"), "Fullscreen must persist after closePlayer()"
            assert not tv.eval("document.getElementById('vid').getAttribute('src')"), "vid src not cleared"
            ss_calls_end = tv.eval("window.__SCREENSAVER_CALLS__")
            assert ss_calls_end[-1] == 1, f"Expected trailing setScreenSaver(1), got {ss_calls_end}"
            _, hist_after = _http_json(lt_port, "GET", "/api/history")
            assert any(it["id"] == "VTVTEST0001" for it in hist_after["items"]), "History not flushed on close"

            # Direct Back (10009) WITHOUT prior pause still flushes non-zero progress
            tv.eval("document.getElementById('tab-rec').click();")
            tv.wait_for("document.querySelector('#grid .card[data-vid=\"VTVTEST0001\"]')", timeout=5.0)
            tv.eval("window.__FS_EL__ = null; window.__FS_REJECT_NEXT__ = true;")
            tv.eval("document.querySelector('#grid .card[data-vid=\"VTVTEST0001\"]').focus();")
            tv.dispatch_key("Enter", "Enter", 13)
            tv.wait_for(
                "document.getElementById('player-view').classList.contains('active') && "
                "!document.getElementById('vid').paused && "
                "document.getElementById('vid').readyState >= 2",
                timeout=10.0,
            )
            tv.eval("document.getElementById('vid').currentTime = 2.5;")
            tv.wait_for("document.getElementById('vid').currentTime >= 2.0 && !document.getElementById('vid').paused", timeout=4.0)
            _http_json(lt_port, "POST", "/api/history/remove", {"id": "VTVTEST0001"})
            _, hist_cleared = _http_json(lt_port, "GET", "/api/history")
            assert not any(it["id"] == "VTVTEST0001" for it in hist_cleared["items"])
            tv.dispatch_key("GoBack", "BrowserBack", 10009)
            tv.wait_for("!document.getElementById('player-view').classList.contains('active')", timeout=4.0)
            deadline = time.monotonic() + 3.0
            flushed_item = None
            while time.monotonic() < deadline:
                _, hist_direct = _http_json(lt_port, "GET", "/api/history")
                flushed_item = next((it for it in hist_direct["items"] if it["id"] == "VTVTEST0001"), None)
                if flushed_item and flushed_item.get("position_sec", 0) > 0:
                    break
                time.sleep(0.1)
            assert flushed_item and flushed_item["position_sec"] > 0, (
                f"closePlayer() without prior pause dropped progress: {flushed_item}"
            )
            print("PASS Scenario 3: Playback, vid Focus, Direct-Close Flush, Resume, SB+Undo, Burst Seek, CC, Audio, Fault Injection")

            # ===============================================================
            # SCENARIO 5: Multi-Device Isolation + Virtual Phone Remote (390x844)
            # ===============================================================
            tv.eval("window.__THROW_SCREENSAVER = false;")
            ff_ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:161.0) Gecko/20100101 Firefox/161.0"
            pc_tv = _open_tab("FirefoxPC", 1280, 720, ff_ua, mobile=False, inject_tizen=False, isolated_ctx=True)
            pc_tv.navigate(f"{base_http}/tv")
            pc_tv.wait_for("document.querySelectorAll('#grid .card').length >= 12", timeout=10.0)
            pc_dev_id = pc_tv.eval("localStorage.getItem('lowtube_device_id')")
            assert pc_dev_id and pc_dev_id != tv_dev_id

            # Ensure server has both online devices
            deadline = time.monotonic() + 6.0
            while time.monotonic() < deadline:
                _, s_all = _http_json(lt_port, "GET", "/api/tv/state")
                dev_ids = {d["device_id"] for d in s_all.get("devices", []) if d.get("online")}
                if {tv_dev_id, pc_dev_id} <= dev_ids:
                    break
                time.sleep(0.15)
            assert {tv_dev_id, pc_dev_id} <= dev_ids, f"Missing online devices: {dev_ids}"

            remote = _open_tab(
                "PhoneRemote",
                390,
                844,
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148",
                mobile=True,
                inject_tizen=False,
                isolated_ctx=True,
            )
            remote.navigate(f"{base_http}/remote")
            remote.wait_for("document.querySelectorAll('#device-bar .device-chip').length === 2", timeout=6.0)
            chip_texts = remote.eval("Array.prototype.map.call(document.querySelectorAll('#device-bar .device-chip'), function(c){ return c.textContent; })")
            assert any("Samsung TV" in t for t in chip_texts) and any("Firefox PC" in t for t in chip_texts), chip_texts

            # Select Samsung TV explicitly and check System -> TV Diagnostics
            remote.eval(f"document.querySelector('#device-bar .device-chip[data-device-id=\"{tv_dev_id}\"]').click();")
            remote.eval("document.getElementById('tab-system').click();")
            remote.wait_for("document.getElementById('diag-summary').textContent.indexOf('Tizen 3.0') !== -1", timeout=5.0)
            assert "Legacy TV" in remote.eval("document.getElementById('diag-grid').textContent")
            assert remote.eval("document.querySelectorAll('#diag-mse .cap-chip').length") == 6
            remote.wait_for("document.getElementById('auth-source').textContent === 'cookies'", timeout=5.0)

            # Click through all Remote tabs
            remote.eval("document.getElementById('tab-search').click();")
            remote.eval("var qi=document.getElementById('q-input'); qi.focus(); qi.value='4k'; qi.dispatchEvent(new Event('input'));")
            remote.wait_for("!document.getElementById('suggest-dropdown').hidden", timeout=4.0)
            remote.eval("document.getElementById('btn-queue-toggle').click();")
            remote.wait_for("document.getElementById('queue-drawer').classList.contains('active')", timeout=3.0)
            remote.eval("document.getElementById('tab-history').click();")
            remote.wait_for("document.getElementById('history-pane').classList.contains('active')", timeout=3.0)
            remote.eval("document.getElementById('tab-wl').click();")
            remote.wait_for("document.getElementById('wl-pane').classList.contains('active')", timeout=3.0)
            remote.eval("document.getElementById('tab-rss').click();")
            remote.wait_for("document.getElementById('rss-pane').classList.contains('active')", timeout=3.0)
            remote.eval("document.getElementById('btn-rss-manage-toggle').click();")
            remote.wait_for("!document.getElementById('rss-manage-panel').hidden", timeout=3.0)

            # Codec change to vp9 affects ONLY Samsung TV, not Firefox PC
            remote.eval("var sc=document.getElementById('sel-codec'); sc.value='vp9'; sc.dispatchEvent(new Event('change'));")
            deadline = time.monotonic() + 5.0
            while time.monotonic() < deadline:
                _, st_s = _http_json(lt_port, "GET", f"/api/tv/state?device_id={tv_dev_id}")
                if st_s.get("codec") == "vp9":
                    break
                time.sleep(0.15)
            _, st_s = _http_json(lt_port, "GET", f"/api/tv/state?device_id={tv_dev_id}")
            _, st_f = _http_json(lt_port, "GET", f"/api/tv/state?device_id={pc_dev_id}")
            assert st_s["codec"] == "vp9", st_s
            assert st_f["codec"] == "auto", f"Firefox PC stole codec command: {st_f}"

            # Max FPS toggle to 30 from Remote affects ONLY Samsung TV, not Firefox PC
            remote.eval("var sf=document.getElementById('sel-maxfps'); sf.value='30'; sf.dispatchEvent(new Event('change'));")
            deadline = time.monotonic() + 5.0
            while time.monotonic() < deadline:
                _, st_s = _http_json(lt_port, "GET", f"/api/tv/state?device_id={tv_dev_id}")
                if st_s.get("max_fps") == 30:
                    break
                time.sleep(0.15)
            _, st_s = _http_json(lt_port, "GET", f"/api/tv/state?device_id={tv_dev_id}")
            _, st_f = _http_json(lt_port, "GET", f"/api/tv/state?device_id={pc_dev_id}")
            assert st_s["max_fps"] == 30, st_s
            assert st_f["max_fps"] == 60, f"Firefox PC stole max_fps command: {st_f}"

            # Play VTVTEST0001 on Samsung TV from Remote, check Remote XSS guard + max_fps=30 MPD URL
            mpd_idx_before = len(cdp.network_responses.get(tv.session_id, []))
            remote.eval("document.getElementById('tab-history').click();")
            remote.wait_for("document.querySelectorAll('#history-list .video-card').length >= 1", timeout=4.0)
            assert remote.eval("window.__XSS_FIRED === undefined"), "XSS payload executed on Remote!"
            rem_xss_ok = remote.eval(
                "Array.prototype.some.call(document.querySelectorAll('#history-list .card-title'), "
                "function(el){ return el.textContent.indexOf('<img src=x') !== -1; })"
            )
            assert rem_xss_ok, "XSS literal text missing on Remote history card"
            remote.eval(
                "Array.prototype.find.call(document.querySelectorAll('#history-list .video-card'), "
                "function(c){ return c.textContent.indexOf('Synthetic 4K Test Video') !== -1; }).click();"
            )
            tv.wait_for(
                "document.getElementById('player-view').classList.contains('active') && "
                "!document.getElementById('vid').paused",
                timeout=10.0,
            )
            deadline = time.monotonic() + 5.0
            mpd_30 = []
            while time.monotonic() < deadline:
                mpd_30 = [
                    r for r in cdp.network_responses.get(tv.session_id, [])[mpd_idx_before:]
                    if "/manifest.mpd" in r["url"] and "max_fps=30" in r["url"] and r["status"] == 200
                ]
                if mpd_30:
                    break
                time.sleep(0.1)
            assert mpd_30, f"Expected /manifest.mpd with max_fps=30: {cdp.network_responses.get(tv.session_id, [])[mpd_idx_before:]}"
            remote.wait_for("document.getElementById('np-title').textContent.indexOf('Synthetic 4K') !== -1", timeout=4.0)

            # Switch Max FPS back to 60 from TV Settings and verify reload drops max_fps=30
            mpd_idx_60 = len(cdp.network_responses.get(tv.session_id, []))
            tv.dispatch_key("s", "KeyS", 83)
            tv.wait_for("document.getElementById('settings-popup').classList.contains('open')", timeout=3.0)
            tv.eval("document.querySelector('#sp-maxfps-list .sp-row[data-maxfps=\"60\"]').click();")
            tv.wait_for("localStorage.getItem('lowtube_max_fps') === '60'", timeout=3.0)
            deadline = time.monotonic() + 5.0
            mpd_60 = []
            while time.monotonic() < deadline:
                mpd_60 = [
                    r for r in cdp.network_responses.get(tv.session_id, [])[mpd_idx_60:]
                    if "/manifest.mpd" in r["url"] and "max_fps=30" not in r["url"] and r["status"] == 200
                ]
                _, st_s60 = _http_json(lt_port, "GET", f"/api/tv/state?device_id={tv_dev_id}")
                if mpd_60 and st_s60.get("max_fps") == 60:
                    break
                time.sleep(0.1)
            assert mpd_60 and st_s60.get("max_fps") == 60, f"Failed switching back to 60 fps: mpd={mpd_60}, st={st_s60}"
            tv.wait_for("!document.getElementById('vid').paused && document.getElementById('vid').readyState >= 2", timeout=8.0)

            # Pause via Remote
            remote.eval("document.getElementById('mini-main').click();")
            remote.wait_for("document.body.classList.contains('sheet-open')", timeout=3.0)
            remote.eval("document.getElementById('btn-play-pause').click();")
            tv.wait_for("document.getElementById('vid').paused === true", timeout=5.0)

            # Stop via Remote -> Samsung closes player, Firefox PC stays idle
            remote.eval("document.getElementById('btn-stop').click();")
            tv.wait_for("!document.getElementById('player-view').classList.contains('active')", timeout=5.0)
            assert not pc_tv.eval("document.getElementById('player-view').classList.contains('active')"), "Firefox PC entered player!"
            _, st_f2 = _http_json(lt_port, "GET", f"/api/tv/state?device_id={pc_dev_id}")
            assert st_f2["video_id"] is None and st_f2["playing"] is False
            print("PASS Scenario 5: Multi-Device Isolation + Virtual Phone Remote")

            # ===============================================================
            # SCENARIO 6: Strict Zero-Error Assertion
            # ===============================================================
            all_errors: list[str] = []
            for ps in sessions:
                for e in ps.errors():
                    all_errors.append(f"[{ps.name}] {e}")
            with http_5xx_lock:
                for code, path in http_5xx_log:
                    all_errors.append(f"[HTTP {code}] {path}")
            for dev in (tv_dev_id, pc_dev_id):
                _, st_chk = _http_json(lt_port, "GET", f"/api/tv/state?device_id={dev}")
                lerr = ((st_chk.get("client_caps") or {}).get("last_js_error") or "").strip()
                if lerr:
                    all_errors.append(f"[{dev}] last_js_error={lerr}")
            assert not all_errors, "E2E errors detected:\n" + "\n".join(all_errors)
            print("PASS Scenario 6: Strict Zero-Error Assertion (0 console/JS/5xx errors)")

    finally:
        for ps in list(sessions):
            ps.close_target()
        if cdp is not None:
            cdp.close()
        if chrome_proc is not None:
            try:
                chrome_proc.terminate()
                chrome_proc.wait(timeout=5)
            except Exception:
                try:
                    chrome_proc.kill()
                    chrome_proc.wait(timeout=3)
                except Exception:
                    pass
        if lt_httpd is not None:
            lt_httpd.shutdown()
            lt_httpd.server_close()
        if media_httpd is not None:
            media_httpd.shutdown()
            media_httpd.server_close()

        server.close_db()
        server._close_all_ydl_lanes()
        server.DB_PATH = orig_db_path
        server.MANAGED_COOKIES_PATH = orig_cookies_path
        server.ACCOUNT_INFO.clear()
        server.ACCOUNT_INFO.update(orig_account_info)
        server._COOKIE_OPTS.clear()
        server._COOKIE_OPTS.update(orig_cookie_opts)
        with server._tv_lock:
            server._tv_devices.clear()
            server._playback_queue.clear()
        try:
            tmpdir_obj.cleanup()
        except Exception:
            pass


if __name__ == "__main__":
    run_e2e()
