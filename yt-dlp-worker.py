import atexit
import base64
import collections
import hashlib
import io
import json
import os
import subprocess
import sys
import threading
import urllib.request
from urllib.parse import urlsplit

from yt_dlp import YoutubeDL, parse_options

MAX_OUTPUT = 32 * 1024 * 1024
WARM_NODE_PREFERENCE = 950
WARM_NODE_MAX_HEAP_MIB = 256
WARM_NODE_CACHE_MAX_ENTRIES = 3
WARM_NODE_CACHE_MAX_BYTES = 12 * 1024 * 1024
WARM_NODE_IDLE_EXIT_MS = 300000
WARM_NODE_INIT_TIMEOUT = 20.0
WARM_NODE_SOLVE_TIMEOUT = 60.0
WARM_NODE_QUIT_TIMEOUT = 2.0
WARM_NODE_MAX_STDOUT_LINE = 24 * 1024 * 1024
WARM_NODE_MAX_STDERR_TAIL = 16 * 1024
WARM_NODE_MAX_NODE_LINE = 32 * 1024 * 1024
WARM_NODE_BREAKER_LIMIT = 2
WARM_NODE_PROVIDER_KEY = "WarmNode"

NODE_DRIVER_JS = r"""
'use strict';
const DEFAULT_MAX_ENTRIES = 3;
const DEFAULT_MAX_BYTES = 12 * 1024 * 1024;
const DEFAULT_IDLE_MS = 300000;
const MAX_LINE_BYTES = 32 * 1024 * 1024;
const MAX_KEPT_LENGTH = 8 * 1024 * 1024; // one answer has to fit into the line limit of the worker

let maxEntries = DEFAULT_MAX_ENTRIES;
let maxBytes = DEFAULT_MAX_BYTES;
let idleMs = DEFAULT_IDLE_MS;
let idleTimer = null;
let jsc = null;
let cacheBytes = 0;
const cache = new Map();

function writeMsg(obj) {
  process.stdout.write(JSON.stringify(obj) + '\n');
}

function clearIdle() {
  if (idleTimer !== null) {
    clearTimeout(idleTimer);
    idleTimer = null;
  }
}

function armIdle() {
  clearIdle();
  idleTimer = setTimeout(() => {
    try {
      writeMsg({ op: 'bye', reason: 'idle' });
    } finally {
      process.exit(0);
    }
  }, idleMs);
}

function cacheGet(key) {
  const entry = cache.get(key);
  if (!entry) return null;
  cache.delete(key);
  cache.set(key, entry);
  return entry;
}

function cacheSet(key, code) {
  const bytes = Buffer.byteLength(code, 'utf8');
  const existing = cache.get(key);
  if (existing) {
    cacheBytes -= existing.bytes;
    cache.delete(key);
  }
  if (bytes > maxBytes) return;
  while (cache.size > 0 && (cache.size >= maxEntries || cacheBytes + bytes > maxBytes)) {
    const oldestKey = cache.keys().next().value;
    const oldest = cache.get(oldestKey);
    cacheBytes -= oldest.bytes;
    cache.delete(oldestKey);
  }
  cache.set(key, { code, bytes });
  cacheBytes += bytes;
}

function handleMessage(msg) {
  if (!msg || typeof msg !== 'object') {
    writeMsg({ id: null, ok: false, error: 'Invalid message' });
    return;
  }
  const id = msg.id;
  if (msg.op === 'quit') {
    clearIdle();
    process.stdout.write(JSON.stringify({ id, ok: true, status: 'bye' }) + '\n', () => {
      process.exit(0);
    });
    return;
  }
  if (msg.op === 'init') {
    if (typeof msg.lib !== 'string' || typeof msg.core !== 'string' || typeof msg.hash !== 'string') {
      writeMsg({ id, ok: false, error: 'Invalid init payload' });
      return;
    }
    try {
      // yt-dlp-ejs 0.8 reads its libraries from globals; 0.9 calls require() and exports jsc.default.
      const compiled = Function(msg.lib + '\nObject.assign(globalThis, lib);\n'
        + 'function require(name) { const found = (lib.lib ?? lib)[name];'
        + ' if (!found) throw new Error("Missing library: " + name); return found; }\n'
        + msg.core + '\nreturn jsc.default ?? jsc;')();
      if (typeof compiled !== 'function') {
        writeMsg({ id, ok: false, error: 'Solver core did not return a function' });
        return;
      }
      jsc = compiled;
      cache.clear();
      cacheBytes = 0;
      if (Number.isInteger(msg.maxEntries) && msg.maxEntries >= 1 && msg.maxEntries <= DEFAULT_MAX_ENTRIES) {
        maxEntries = msg.maxEntries;
      }
      if (Number.isInteger(msg.maxBytes) && msg.maxBytes >= 1 && msg.maxBytes <= DEFAULT_MAX_BYTES) {
        maxBytes = msg.maxBytes;
      }
      if (Number.isInteger(msg.idleMs) && msg.idleMs >= 50 && msg.idleMs <= DEFAULT_IDLE_MS) {
        idleMs = msg.idleMs;
      }
      writeMsg({ id, ok: true, node: process.version });
    } catch (err) {
      writeMsg({ id, ok: false, error: String(err && err.message ? err.message : err).slice(0, 2000) });
    }
    return;
  }
  if (msg.op === 'solve') {
    if (!jsc) {
      writeMsg({ id, ok: false, error: 'Driver not initialized' });
      return;
    }
    if (typeof msg.key !== 'string' || !msg.key || !Array.isArray(msg.requests)) {
      writeMsg({ id, ok: false, error: 'Invalid solve payload' });
      return;
    }
    const cached = cacheGet(msg.key);
    const prepared = cached ? cached.code : typeof msg.prepared === 'string' ? msg.prepared : null;
    if (prepared === null && typeof msg.player !== 'string') {
      writeMsg({ id, ok: true, status: 'need_player' });
      return;
    }
    try {
      const input = prepared !== null
        ? { type: 'preprocessed', preprocessed_player: prepared, requests: msg.requests }
        : { type: 'player', player: msg.player, requests: msg.requests, output_preprocessed: true };
      let out;
      try {
        out = jsc(input);
      } catch (err) {
        if (cached || prepared === null) throw err;
      }
      const complete = !!out && out.type === 'result' && Array.isArray(out.responses)
        && out.responses.length > 0 && out.responses.every((r) => r && r.type === 'result');
      if (!cached && prepared !== null && !complete) {
        writeMsg({ id, ok: true, status: 'need_player' }); // A saved player that fails is prepared anew.
        return;
      }
      if (!out || typeof out !== 'object' || typeof out.type !== 'string') {
        writeMsg({ id, ok: false, error: 'Unexpected jsc output shape' });
        return;
      }
      if (out.type === 'error') {
        writeMsg({ id, ok: false, error: String(out.error || 'jsc error').slice(0, 2000) });
        return;
      }
      if (out.type !== 'result' || !Array.isArray(out.responses)) {
        writeMsg({ id, ok: false, error: 'Unexpected jsc result shape' });
        return;
      }
      const fresh = prepared === null && complete && typeof out.preprocessed_player === 'string' ? out.preprocessed_player : null;
      if (!cached && complete && (fresh !== null || prepared !== null)) cacheSet(msg.key, fresh !== null ? fresh : prepared);
      const answer = { id, ok: true, status: 'solved', cached: !!cached, responses: out.responses };
      if (msg.keep === true && fresh !== null && fresh.length <= MAX_KEPT_LENGTH) answer.prepared = fresh;
      writeMsg(answer);
    } catch (err) {
      writeMsg({ id, ok: false, error: String(err && err.message ? err.message : err).slice(0, 2000) });
    }
    return;
  }
  writeMsg({ id, ok: false, error: 'Unknown op' });
}

let chunks = [];
let buffered = 0;

function processLine(lineBuf) {
  if (lineBuf.length === 0) return;
  clearIdle();
  let msg;
  try {
    msg = JSON.parse(lineBuf.toString('utf8'));
  } catch (err) {
    writeMsg({ id: null, ok: false, error: 'Invalid JSON input' });
    process.exit(1);
  }
  handleMessage(msg);
  armIdle();
}

armIdle();
process.stdin.on('data', (chunk) => {
  let offset = 0;
  while (offset < chunk.length) {
    const nl = chunk.indexOf(0x0a, offset);
    if (nl === -1) {
      const part = chunk.subarray(offset);
      buffered += part.length;
      if (buffered > MAX_LINE_BYTES) {
        writeMsg({ id: null, ok: false, error: 'Input line exceeds limit' });
        process.exit(1);
      }
      chunks.push(part);
      return;
    }
    const part = chunk.subarray(offset, nl);
    buffered += part.length;
    if (buffered > MAX_LINE_BYTES) {
      writeMsg({ id: null, ok: false, error: 'Input line exceeds limit' });
      process.exit(1);
    }
    let lineBuf;
    if (chunks.length === 0) {
      lineBuf = part;
    } else {
      chunks.push(part);
      lineBuf = Buffer.concat(chunks, buffered);
      chunks = [];
    }
    buffered = 0;
    processLine(lineBuf);
    offset = nl + 1;
  }
});

process.stdin.on('end', () => {
  clearIdle();
  process.exit(0);
});
"""

sessions = {}
messages = []


class WarmNodeError(Exception):
    pass


class WarmNodeSpawnError(WarmNodeError):
    pass


class WarmNodeTimeoutError(WarmNodeError):
    pass


class WarmNodeProtocolError(WarmNodeError):
    pass


class WarmNodeJsError(WarmNodeError):
    pass


class _WarmNodeIdleExit(WarmNodeError):
    pass


def _warm_node_enabled():
    return os.environ.get("LOWTUBE_WARM_NODE", "1").strip() != "0"


def build_node_args(version_tuple, jitless=False, max_heap_mib=WARM_NODE_MAX_HEAP_MIB):
    args = []
    if jitless:
        args.append("--v8-flags=--jitless")
    # Node permission flag changed from experimental to stable in v23.5.0
    if tuple(version_tuple) < (23, 5, 0):
        args.append("--experimental-permission")
        args.append("--no-warnings=ExperimentalWarning")
    else:
        args.append("--permission")
    args.append(f"--max-old-space-size={int(max_heap_mib)}")
    return args


def _node_driver_eval_arg(driver_js=NODE_DRIVER_JS):
    b64 = base64.b64encode(driver_js.encode("utf-8")).decode("ascii")
    return f"eval(Buffer.from('{b64}','base64').toString('utf8'))"


def _make_cache_key(player_url, script_hash):
    raw = f"{player_url}\0{script_hash}".encode("utf-8")
    return hashlib.sha256(raw).hexdigest()


class CircuitBreaker:
    def __init__(self, limit=WARM_NODE_BREAKER_LIMIT):
        self.limit = int(limit)
        self.consecutive_failures = 0
        self.disabled = False

    def record_success(self):
        self.consecutive_failures = 0

    def record_failure(self):
        self.consecutive_failures += 1
        if self.consecutive_failures >= self.limit:
            self.disabled = True


class WarmNodeSession:
    def __init__(self, cmd, *, popen_cls=None,
                 max_stdout_line=WARM_NODE_MAX_STDOUT_LINE,
                 max_stderr_tail=WARM_NODE_MAX_STDERR_TAIL,
                 quit_timeout=WARM_NODE_QUIT_TIMEOUT):
        self.cmd = list(cmd)
        self._popen_cls = popen_cls or subprocess.Popen
        self._max_stdout_line = max_stdout_line
        self._max_stderr_tail = max_stderr_tail
        self._quit_timeout = quit_timeout
        self._lock = threading.Lock()
        self._proc = None
        self._next_id = 0
        self._closed = False
        self._idle_exited = False
        self._stderr_tail = bytearray()
        self._stderr_thread = None
        self._stdout_reader = None
        self._stdout_thread = None
        self._pending_event = None
        self._pending_result = None
        self._pending_error = None
        self._fatal_error = None
        self.script_hash = None

    def start(self):
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        try:
            self._proc = self._popen_cls(
                self.cmd,
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                bufsize=0,
                creationflags=creationflags,
            )
        except Exception as exc:
            raise WarmNodeSpawnError(f"Failed to start node: {exc}") from exc
        raw_stdout = self._proc.stdout
        if isinstance(raw_stdout, io.RawIOBase) and not isinstance(raw_stdout, io.BufferedIOBase):
            self._stdout_reader = io.BufferedReader(raw_stdout, buffer_size=65536)
        else:
            self._stdout_reader = raw_stdout
        self._stderr_thread = threading.Thread(target=self._drain_stderr, daemon=True)
        self._stdout_thread = threading.Thread(target=self._read_stdout, daemon=True)
        self._stderr_thread.start()
        self._stdout_thread.start()

    def is_alive(self):
        return (self._proc is not None and not self._closed
                and not self._idle_exited and self._proc.poll() is None)

    def stderr_summary(self):
        with self._lock:
            return bytes(self._stderr_tail).decode("utf-8", errors="replace").strip()

    def _drain_stderr(self):
        stream = self._proc.stderr if self._proc is not None else None
        if stream is None:
            return
        try:
            while True:
                chunk = stream.read(4096)
                if not chunk:
                    break
                if isinstance(chunk, str):
                    chunk = chunk.encode("utf-8", errors="replace")
                with self._lock:
                    self._stderr_tail.extend(chunk)
                    if len(self._stderr_tail) > self._max_stderr_tail:
                        del self._stderr_tail[:-self._max_stderr_tail]
        except Exception:
            pass

    def _fail_pending(self, error, *, fatal=True):
        with self._lock:
            if fatal and self._fatal_error is None:
                self._fatal_error = error
            self._pending_error = error
            ev = self._pending_event
        if ev is not None:
            ev.set()

    def _read_stdout(self):
        stream = self._stdout_reader
        if stream is None:
            return
        try:
            while True:
                raw = stream.readline(self._max_stdout_line + 1)
                if not raw:
                    with self._lock:
                        idle = self._idle_exited
                    if idle:
                        self._fail_pending(_WarmNodeIdleExit("Warm node exited while idle."))
                    else:
                        self._fail_pending(WarmNodeProtocolError("Warm node closed stdout unexpectedly."))
                    break
                if isinstance(raw, str):
                    raw_bytes = raw.encode("utf-8")
                else:
                    raw_bytes = raw
                if len(raw_bytes) > self._max_stdout_line or (
                        len(raw_bytes) == self._max_stdout_line and not raw_bytes.endswith(b"\n")):
                    self._fail_pending(WarmNodeProtocolError("Warm node stdout line exceeded limit."))
                    self.kill()
                    break
                try:
                    msg = json.loads(raw_bytes.decode("utf-8"))
                except Exception as exc:
                    self._fail_pending(WarmNodeProtocolError(f"Warm node emitted invalid JSON: {exc}"))
                    self.kill()
                    break
                if not isinstance(msg, dict):
                    self._fail_pending(WarmNodeProtocolError("Warm node emitted non-object JSON."))
                    self.kill()
                    break
                if msg.get("op") == "bye" and msg.get("reason") == "idle":
                    with self._lock:
                        self._idle_exited = True
                    self._fail_pending(_WarmNodeIdleExit("Warm node exited while idle."))
                    break
                with self._lock:
                    ev = self._pending_event
                    if ev is None:
                        err = WarmNodeProtocolError("Warm node emitted unexpected output.")
                        if self._fatal_error is None:
                            self._fatal_error = err
                        self._pending_error = err
                        should_kill = True
                    else:
                        self._pending_result = msg
                        should_kill = False
                if should_kill:
                    self.kill()
                    break
                ev.set()
        except Exception as exc:
            self._fail_pending(WarmNodeProtocolError(f"Warm node stdout read failed: {exc}"))

    def request(self, payload, timeout):
        if self._proc is None or self._closed:
            raise WarmNodeProtocolError("Warm node session is closed.")
        fatal = None
        with self._lock:
            if self._idle_exited:
                raise _WarmNodeIdleExit("Warm node exited while idle.")
            if self._fatal_error is not None:
                fatal = self._fatal_error
            elif self._proc.poll() is not None:
                fatal = WarmNodeProtocolError("Warm node process exited.")
            else:
                self._next_id += 1
                req_id = self._next_id
                ev = threading.Event()
                self._pending_event = ev
                self._pending_result = None
                self._pending_error = None
        if fatal is not None:
            if not isinstance(fatal, _WarmNodeIdleExit):
                self.kill()
            raise fatal

        frame = dict(payload)
        frame["id"] = req_id
        data = (json.dumps(frame, ensure_ascii=True, separators=(",", ":")) + "\n").encode("utf-8")
        write_error = [None]

        def _write():
            try:
                stdin = self._proc.stdin
                if stdin is None:
                    raise OSError("stdin closed")
                stdin.write(data)
                stdin.flush()
            except Exception as exc:
                write_error[0] = exc
                with self._lock:
                    if self._pending_error is None:
                        self._pending_error = (
                            _WarmNodeIdleExit("Warm node exited while idle.")
                            if self._idle_exited
                            else WarmNodeProtocolError(f"Warm node stdin write failed: {exc}")
                        )
                ev.set()

        writer = threading.Thread(target=_write, daemon=True)
        writer.start()

        signaled = ev.wait(timeout)
        with self._lock:
            self._pending_event = None
            result = self._pending_result
            error = self._pending_error
            self._pending_result = None
            self._pending_error = None

        if not signaled:
            self.kill()
            raise WarmNodeTimeoutError(f"Warm node request timed out after {timeout:.1f}s.")
        if error is not None:
            if not isinstance(error, _WarmNodeIdleExit):
                self.kill()
            raise error
        if not isinstance(result, dict) or result.get("id") != req_id:
            self.kill()
            raise WarmNodeProtocolError("Warm node returned unexpected response ID.")
        return result

    def close(self):
        proc = self._proc
        if proc is None:
            self._closed = True
            return
        with self._lock:
            if self._closed:
                return
            already_idle = self._idle_exited
        try:
            if not already_idle and proc.poll() is None:
                try:
                    self.request({"op": "quit"}, timeout=self._quit_timeout)
                except Exception:
                    pass
                try:
                    proc.wait(timeout=self._quit_timeout)
                except Exception:
                    self.kill()
        finally:
            self.kill()

    def kill(self):
        with self._lock:
            if self._closed:
                return
            self._closed = True
            proc = self._proc
        if proc is None:
            return
        try:
            if proc.poll() is None:
                proc.kill()
                try:
                    proc.wait(timeout=1.0)
                except Exception:
                    pass
        except Exception:
            pass
        for stream in (proc.stdin, self._stdout_reader or proc.stdout, proc.stderr):
            if stream is not None:
                try:
                    stream.close()
                except Exception:
                    pass


class PreparedPlayerStore:
    """Prepared player code of earlier runs. Preparing it is most of the work of the first slow extraction."""

    LIMIT = 3

    def __init__(self, folder):
        self._folder = folder

    def _path(self, key):
        return os.path.join(self._folder, hashlib.sha256(key.encode("utf-8")).hexdigest() + ".player")

    def load(self, key):
        if not self._folder:
            return None
        try:
            path = self._path(key)
            with open(path, "rb") as file:
                checksum, body = file.readline().strip(), file.read()
            if hashlib.sha256(body).hexdigest().encode("ascii") != checksum:
                raise ValueError("damaged")
            text = body.decode("utf-8")
            os.utime(path)
            return text
        except FileNotFoundError:
            return None
        except (OSError, ValueError):
            self.drop(key)
            return None

    def save(self, key, code):
        if not self._folder or not isinstance(code, str) or not code:
            return
        temporary = None
        try:
            os.makedirs(self._folder, exist_ok=True)
            body = code.encode("utf-8")
            temporary = self._path(key) + f".{os.getpid()}.tmp"
            with open(temporary, "wb") as file:
                file.write(hashlib.sha256(body).hexdigest().encode("ascii") + b"\n" + body)
            os.replace(temporary, self._path(key))
            temporary = None
            # The new file is not compared: its time can be slightly behind the time of a file that was just read.
            own = os.path.basename(self._path(key))
            files = [entry for entry in os.scandir(self._folder) if entry.name.endswith(".player") and entry.name != own]
            for entry in sorted(files, key=lambda item: item.stat().st_mtime, reverse=True)[self.LIMIT - 1:]:
                os.remove(entry.path)
        except (OSError, ValueError):
            pass
        finally:
            if temporary:
                try:
                    os.remove(temporary)
                except OSError:
                    pass

    def drop(self, key):
        try:
            os.remove(self._path(key))
        except OSError:
            pass


class WarmNodeManager:
    def __init__(self, *, breaker_limit=WARM_NODE_BREAKER_LIMIT,
                 init_timeout=WARM_NODE_INIT_TIMEOUT,
                 solve_timeout=WARM_NODE_SOLVE_TIMEOUT,
                 session_factory=None,
                 driver_js=NODE_DRIVER_JS,
                 store=None):
        self._store = store if store is not None else PreparedPlayerStore(os.environ.get("LOWTUBE_PLAYER_CACHE", ""))
        self._lock = threading.Lock()
        self._breaker = CircuitBreaker(breaker_limit)
        self._init_timeout = init_timeout
        self._solve_timeout = solve_timeout
        self._session_factory = session_factory
        self._driver_js = driver_js
        self._session = None
        self._session_key = None

    def is_disabled(self):
        with self._lock:
            return self._breaker.disabled

    def _build_session(self, exe_path, version_tuple, jitless):
        args = build_node_args(version_tuple, jitless=jitless)
        cmd = [exe_path, *args, "-e", _node_driver_eval_arg(self._driver_js)]
        if self._session_factory is not None:
            return self._session_factory(cmd)
        return WarmNodeSession(cmd)

    def _ensure_session(self, exe_path, version_tuple, jitless, lib_code, core_code, script_hash):
        key = (exe_path, tuple(version_tuple), bool(jitless))
        session = self._session
        if session is not None and (self._session_key != key or not session.is_alive()):
            session.close()
            self._session = None
            self._session_key = None
            session = None
        if session is None:
            session = self._build_session(exe_path, version_tuple, jitless)
            session.start()
            self._session = session
            self._session_key = key
        if session.script_hash != script_hash:
            resp = session.request({
                "op": "init",
                "lib": lib_code,
                "core": core_code,
                "hash": script_hash,
            }, timeout=self._init_timeout)
            if not resp.get("ok"):
                raise WarmNodeProtocolError(str(resp.get("error") or "Warm node init failed."))
            session.script_hash = script_hash
        return session

    def solve_group(self, *, exe_path, version_tuple, jitless,
                    lib_code, core_code, script_hash,
                    player_url, requests_payload, get_player_fn):
        with self._lock:
            if self._breaker.disabled:
                raise WarmNodeError("Warm node circuit breaker is open.")
            cache_key = _make_cache_key(player_url, script_hash)
            for attempt in range(2):
                try:
                    session = self._ensure_session(
                        exe_path, version_tuple, jitless, lib_code, core_code, script_hash)
                    resp = session.request({
                        "op": "solve",
                        "key": cache_key,
                        "requests": requests_payload,
                    }, timeout=self._solve_timeout)
                    if resp.get("ok") and resp.get("status") == "need_player":
                        prepared = self._store.load(cache_key)
                        if prepared is not None:
                            resp = session.request({
                                "op": "solve",
                                "key": cache_key,
                                "prepared": prepared,
                                "requests": requests_payload,
                            }, timeout=self._solve_timeout)
                            if resp.get("status") != "solved":
                                self._store.drop(cache_key)
                    if resp.get("ok") and resp.get("status") == "need_player":
                        try:
                            player_code = get_player_fn()
                        except Exception as exc:
                            # Player fetch error is not a Node.js failure; keep Node warm and do not trip breaker.
                            raise WarmNodeJsError(f"Failed to load player: {exc}") from exc
                        resp = session.request({
                            "op": "solve",
                            "key": cache_key,
                            "player": player_code,
                            "requests": requests_payload,
                            "keep": True,
                        }, timeout=self._solve_timeout)
                        if resp.get("ok"):
                            self._store.save(cache_key, resp.pop("prepared", None))
                    if not resp.get("ok"):
                        raise WarmNodeJsError(str(resp.get("error") or "Warm node solve error."))
                    if resp.get("status") != "solved":
                        raise WarmNodeProtocolError(f"Unexpected warm node status: {resp.get('status')!r}")
                    responses = resp.get("responses")
                    if not isinstance(responses, list) or len(responses) != len(requests_payload):
                        raise WarmNodeProtocolError("Warm node response count mismatch.")
                    for item in responses:
                        if not isinstance(item, dict) or item.get("type") not in ("result", "error"):
                            raise WarmNodeProtocolError("Warm node returned malformed challenge response.")
                    self._breaker.record_success()
                    return responses
                except _WarmNodeIdleExit:
                    if self._session is not None:
                        self._session.close()
                        self._session = None
                        self._session_key = None
                    if attempt == 0:
                        continue
                    self._breaker.record_failure()
                    raise
                except WarmNodeJsError:
                    # JS-level failure is handled by fallback without tripping the process breaker.
                    raise
                except Exception:
                    if self._session is not None:
                        self._session.kill()
                        self._session = None
                        self._session_key = None
                    self._breaker.record_failure()
                    raise

    def shutdown(self):
        with self._lock:
            session = self._session
            self._session = None
            self._session_key = None
        if session is not None:
            try:
                session.close()
            except Exception:
                pass


_warm_node_manager = WarmNodeManager()


def warm_node_shutdown():
    _warm_node_manager.shutdown()


def register_warm_node_provider(manager=None):
    if not _warm_node_enabled():
        return False
    active_manager = manager if manager is not None else _warm_node_manager
    try:
        from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
        from yt_dlp.extractor.youtube.jsc._builtin.node import NodeJCP
        from yt_dlp.extractor.youtube.jsc._registry import _jsc_providers
        from yt_dlp.extractor.youtube.jsc.provider import (
            JsChallengeProviderError,
            JsChallengeProviderRejectedRequest,
            JsChallengeProviderResponse,
            JsChallengeResponse,
            JsChallengeType,
            NChallengeOutput,
            SigChallengeOutput,
            register_preference,
            register_provider,
        )
        from yt_dlp.extractor.youtube.pot._provider import BuiltinIEContentProvider

        for attr in ("_real_bulk_solve", "_lib_script", "_core_script", "_get_player",
                     "runtime_info", "ejs_setting", "is_available", "_SCRIPT_VERSION"):
            if not hasattr(EJSBaseJCP, attr):
                return False
        if not issubclass(NodeJCP, EJSBaseJCP):
            return False
        major = str(getattr(EJSBaseJCP, "_SCRIPT_VERSION", "")).split(".", 1)[0]
        if major != "0":
            return False

        if WARM_NODE_PROVIDER_KEY in _jsc_providers.value:
            return True

        class WarmNodeJCP(EJSBaseJCP, BuiltinIEContentProvider):
            PROVIDER_NAME = "warm-node"
            JS_RUNTIME_NAME = "node"

            def is_available(self):
                if not _warm_node_enabled() or active_manager.is_disabled():
                    return False
                return super().is_available()

            def close(self):
                # Shared persistent Node session lives for the worker lifetime.
                pass

            def _real_bulk_solve(self, requests):
                info = self.runtime_info
                if not info:
                    raise JsChallengeProviderRejectedRequest("Node.js runtime unavailable")
                jitless = self.ejs_setting("jitless", ["false"]) != ["false"]
                lib_script = self._lib_script
                core_script = self._core_script
                script_hash = f"{lib_script.hash}:{core_script.hash}"

                grouped = collections.defaultdict(list)
                for request in requests:
                    grouped[request.input.player_url].append(request)

                for player_url, grouped_requests in grouped.items():
                    video_id = next((r.video_id for r in grouped_requests), None)
                    requests_payload = [{
                        "type": r.type.value,
                        "challenges": r.input.challenges,
                    } for r in grouped_requests]
                    try:
                        responses = active_manager.solve_group(
                            exe_path=info.path,
                            version_tuple=info.version_tuple,
                            jitless=jitless,
                            lib_code=lib_script.code,
                            core_code=core_script.code,
                            script_hash=script_hash,
                            player_url=player_url,
                            requests_payload=requests_payload,
                            get_player_fn=lambda vid=video_id, purl=player_url: self._get_player(vid, purl),
                        )
                    except (WarmNodeError, JsChallengeProviderError) as err:
                        raise JsChallengeProviderRejectedRequest(f"warm-node fallback: {err}") from err
                    except Exception as err:
                        raise JsChallengeProviderRejectedRequest(f"warm-node fallback: {err}") from err

                    for request, response_data in zip(grouped_requests, responses):
                        if response_data["type"] == "error":
                            yield JsChallengeProviderResponse(
                                request, None,
                                JsChallengeProviderRejectedRequest(
                                    str(response_data.get("error") or "warm-node challenge error")))
                        else:
                            output = (
                                NChallengeOutput(response_data["data"])
                                if request.type is JsChallengeType.N
                                else SigChallengeOutput(response_data["data"])
                            )
                            yield JsChallengeProviderResponse(
                                request, JsChallengeResponse(request.type, output))

        register_provider(WarmNodeJCP)

        @register_preference(WarmNodeJCP)
        def _warm_node_preference(provider, requests):
            return WARM_NODE_PREFERENCE

        return True
    except Exception:
        return False


atexit.register(warm_node_shutdown)


class Quiet:
    def debug(self, message):
        if "signature solving failed" in message.lower():
            self.warning(message)

    def warning(self, message):
        if len(messages) < 16:
            messages.append(message[:1000])

    error = warning


def reply(request_id, code, output="", error=""):
    print(json.dumps({"id": request_id, "code": code, "output": output, "error": error},
                     ensure_ascii=True, separators=(",", ":")), flush=True)


def validate_guest_options(options):
    if not isinstance(options, list):
        raise ValueError("Expected extractor argument list.")
    if any(isinstance(arg, str) and arg.startswith("--cookies") for arg in options):
        raise ValueError("Cookies are unavailable in the guest worker.")


def extractor(options):
    validate_guest_options(options)
    key = tuple(arg for arg in options if arg != "--verbose")
    mode = "--js-runtimes" in key
    # YoutubeDL reads the system proxy once, so a changed proxy needs a new session.
    identity = (key, tuple(sorted(urllib.request.getproxies().items())))
    session = sessions.get(mode)
    if session is None or session[0] != identity:
        if session is not None:
            sessions.pop(mode)
            session[1].close()
        if mode:
            register_warm_node_provider()
        params = parse_options([*key, "--verbose"]).ydl_opts
        params.update(logger=Quiet(), forcejson=False, dump_single_json=False, quiet=True)
        session = (identity, YoutubeDL(params))
        sessions[mode] = session
    return session[1]


def forget_visitor(args):
    # A session keeps its anonymous visitor. YouTube can refuse every link of one visitor.
    session = sessions.pop("--js-runtimes" in args, None)
    if session is not None:
        session[1].close()


def extract(args):
    if not isinstance(args, list) or len(args) < 2 or args[-2] != "--":
        raise ValueError("Invalid guest extraction request.")
    url = args[-1]
    parsed = urlsplit(url)
    host = parsed.hostname or ""
    if (parsed.scheme != "https" or parsed.username is not None or parsed.port not in (None, 443)
            or not (host in ("youtube.com", "youtu.be") or host.endswith(".youtube.com"))):
        raise ValueError("Expected a YouTube video URL.")
    ydl = extractor(args[:-2])
    data = ydl.sanitize_info(ydl.extract_info(url, download=False))
    if data is None:
        raise ValueError("yt-dlp returned no metadata.")
    output = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
    if len(output.encode("utf-8")) > MAX_OUTPUT:
        raise ValueError("Extractor response exceeds 32 MB.")
    return output


def main():
    # .NET Framework may prefix redirected stdin with a BOM (UTF-8 console code page).
    sys.stdin.reconfigure(encoding="utf-8-sig")
    sys.stdout.reconfigure(encoding="utf-8")
    try:
        line = sys.stdin.readline()
        if not line:
            return
        options = json.loads(line)
        extractor(options["fast"])
        validate_guest_options(options["node"])
        print("ready 1", flush=True)
        for line in sys.stdin:
            request = json.loads(line)
            messages.clear()
            try:
                if request.get("new_visitor") is True:
                    forget_visitor(request["args"])
                output = extract(request["args"])
                reply(request["id"], 0, output, "\n".join(messages))
            except Exception as error:
                reply(request["id"], 1, error="\n".join([*messages, str(error)[:2000]]))
    finally:
        try:
            for _, ydl in sessions.values():
                ydl.close()
        finally:
            warm_node_shutdown()


if __name__ == "__main__":
    main()
