"""Offline tests for the lazy persistent warm Node.js JSC provider in yt-dlp-worker.py.

Runs 100% offline with zero tools/ requirement on CI. When local tools/js/node22/node.exe
and tools/yt-dlp/packages are present, additional real-runtime checks also execute
(otherwise printing INFO lines, never Skipped).
"""
import importlib.util
import io
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
import types
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WORKER_PATH = ROOT / "yt-dlp-worker.py"
NODE_EXE = ROOT / "tools" / "js" / "node22" / "node.exe"


def node_installed():
    # Other suites, running at the same time, put an empty file here for a moment.
    try:
        return NODE_EXE.stat().st_size > 0
    except OSError:
        return False

YTDLP_PACKAGES = ROOT / "tools" / "yt-dlp" / "packages"

PASS_COUNT = 0


def check(cond, label):
    global PASS_COUNT
    if not cond:
        raise AssertionError(f"FAIL: {label}")
    PASS_COUNT += 1
    print(f"PASS: {label}")


def _install_fake_ytdlp(*, missing_attr=None, script_version="0.8.0"):
    for key in list(sys.modules):
        if key == "yt_dlp" or key.startswith("yt_dlp."):
            del sys.modules[key]

    yt_dlp = types.ModuleType("yt_dlp")
    yt_dlp.YoutubeDL = lambda params: None
    yt_dlp.parse_options = lambda args: types.SimpleNamespace(ydl_opts={})

    registry_mod = types.ModuleType("yt_dlp.extractor.youtube.jsc._registry")
    registry_mod._jsc_providers = types.SimpleNamespace(value={})
    registry_mod._jsc_preferences = types.SimpleNamespace(value=set())

    provider_mod = types.ModuleType("yt_dlp.extractor.youtube.jsc.provider")

    class JsChallengeType:
        def __init__(self, value):
            self.value = value

    JsChallengeType.N = JsChallengeType("n")
    JsChallengeType.SIG = JsChallengeType("sig")

    class JsChallengeProviderError(Exception):
        pass

    class JsChallengeProviderRejectedRequest(Exception):
        pass

    class JsChallengeProviderResponse:
        def __init__(self, request, response=None, error=None):
            self.request = request
            self.response = response
            self.error = error

    class JsChallengeResponse:
        def __init__(self, ctype, output):
            self.type = ctype
            self.output = output

    class NChallengeOutput:
        def __init__(self, data):
            self.results = data

    class SigChallengeOutput:
        def __init__(self, data):
            self.results = data

    def register_provider(cls):
        key = cls.__name__[:-3] if cls.__name__.endswith("JCP") else cls.__name__
        registry_mod._jsc_providers.value[key] = cls
        return cls

    def register_preference(*providers):
        def outer(fn):
            def inner(provider, requests):
                if not providers or isinstance(provider, providers):
                    return fn(provider, requests)
                return 0
            registry_mod._jsc_preferences.value.add(inner)
            return fn
        return outer

    provider_mod.JsChallengeProviderError = JsChallengeProviderError
    provider_mod.JsChallengeProviderRejectedRequest = JsChallengeProviderRejectedRequest
    provider_mod.JsChallengeProviderResponse = JsChallengeProviderResponse
    provider_mod.JsChallengeResponse = JsChallengeResponse
    provider_mod.JsChallengeType = JsChallengeType
    provider_mod.NChallengeOutput = NChallengeOutput
    provider_mod.SigChallengeOutput = SigChallengeOutput
    provider_mod.register_provider = register_provider
    provider_mod.register_preference = register_preference

    pot_provider_mod = types.ModuleType("yt_dlp.extractor.youtube.pot._provider")

    class BuiltinIEContentProvider:
        pass

    pot_provider_mod.BuiltinIEContentProvider = BuiltinIEContentProvider

    ejs_mod = types.ModuleType("yt_dlp.extractor.youtube.jsc._builtin.ejs")

    class EJSBaseJCP:
        _SCRIPT_VERSION = script_version
        JS_RUNTIME_NAME = "node"

        def __init__(self, ie=None, logger=None, settings=None):
            self.ie = ie
            self.logger = logger
            self.settings = settings or {}
            self._available = True

        @property
        def runtime_info(self):
            return types.SimpleNamespace(
                path=str(NODE_EXE),
                version_tuple=(22, 23, 4),
                supported=True,
            )

        @property
        def _lib_script(self):
            return types.SimpleNamespace(code="const lib = {};", hash="libhash1", version=self._SCRIPT_VERSION)

        @property
        def _core_script(self):
            return types.SimpleNamespace(code="function jsc() {}", hash="corehash1", version=self._SCRIPT_VERSION)

        def ejs_setting(self, key, default=None):
            return default if default is not None else []

        def _get_player(self, video_id, player_url):
            return "player-code"

        def _real_bulk_solve(self, requests):
            return iter(())

        def is_available(self):
            return bool(self._available and self.runtime_info)

    if missing_attr and hasattr(EJSBaseJCP, missing_attr):
        delattr(EJSBaseJCP, missing_attr)

    ejs_mod.EJSBaseJCP = EJSBaseJCP

    node_mod = types.ModuleType("yt_dlp.extractor.youtube.jsc._builtin.node")

    class NodeJCP(EJSBaseJCP, BuiltinIEContentProvider):
        PROVIDER_NAME = "node"
        JS_RUNTIME_NAME = "node"

    node_mod.NodeJCP = NodeJCP

    for name, mod in (
        ("yt_dlp", yt_dlp),
        ("yt_dlp.extractor", types.ModuleType("yt_dlp.extractor")),
        ("yt_dlp.extractor.youtube", types.ModuleType("yt_dlp.extractor.youtube")),
        ("yt_dlp.extractor.youtube.jsc", types.ModuleType("yt_dlp.extractor.youtube.jsc")),
        ("yt_dlp.extractor.youtube.jsc._registry", registry_mod),
        ("yt_dlp.extractor.youtube.jsc.provider", provider_mod),
        ("yt_dlp.extractor.youtube.jsc._builtin", types.ModuleType("yt_dlp.extractor.youtube.jsc._builtin")),
        ("yt_dlp.extractor.youtube.jsc._builtin.ejs", ejs_mod),
        ("yt_dlp.extractor.youtube.jsc._builtin.node", node_mod),
        ("yt_dlp.extractor.youtube.pot", types.ModuleType("yt_dlp.extractor.youtube.pot")),
        ("yt_dlp.extractor.youtube.pot._provider", pot_provider_mod),
    ):
        sys.modules[name] = mod

    return registry_mod, provider_mod, ejs_mod, node_mod


def _load_worker():
    spec = importlib.util.spec_from_file_location("lowtube_worker_under_test", WORKER_PATH)
    mod = importlib.util.module_from_spec(spec)
    # Verify explicit UTF-8 source readability on Windows cp1252.
    _ = WORKER_PATH.read_text(encoding="utf-8")
    spec.loader.exec_module(mod)
    return mod


class FakeSession:
    def __init__(self, handler, *, alive=True):
        self.handler = handler
        self.alive = alive
        self.started = 0
        self.killed = 0
        self.closed = 0
        self.calls = []
        self.script_hash = None

    def start(self):
        self.started += 1
        self.alive = True

    def is_alive(self):
        return self.alive

    def request(self, payload, timeout):
        self.calls.append(dict(payload))
        return self.handler(payload, self)

    def kill(self):
        self.killed += 1
        self.alive = False

    def close(self):
        self.closed += 1
        self.alive = False


def test_args_and_guards():
    os.environ.pop("LOWTUBE_WARM_NODE", None)
    reg, prov, ejs, node_mod = _install_fake_ytdlp()
    w = _load_worker()

    # build_node_args checks
    a22 = w.build_node_args((22, 23, 4), jitless=False)
    check("--experimental-permission" in a22 and "--no-warnings=ExperimentalWarning" in a22,
          "build_node_args uses --experimental-permission on Node < 23.5.0")
    check("--permission" not in a22, "build_node_args omits --permission on Node < 23.5.0")
    check("--v8-flags=--jitless" not in a22, "build_node_args omits jitless by default")
    check(any(a.startswith("--max-old-space-size=") for a in a22), "build_node_args sets --max-old-space-size")
    check(not any(a.startswith("--allow-") for a in a22), "build_node_args sets zero --allow-* flags on Node 22")

    a23 = w.build_node_args((23, 5, 0), jitless=True)
    check("--permission" in a23 and "--experimental-permission" not in a23,
          "build_node_args uses --permission on Node >= 23.5.0")
    check("--v8-flags=--jitless" in a23, "build_node_args enables jitless when requested")
    check(not any(a.startswith("--allow-") for a in a23), "build_node_args sets zero --allow-* flags on Node 23.5+")

    # Lazy registration & preference
    spawns = []
    mgr = w.WarmNodeManager(session_factory=lambda cmd: spawns.append(cmd) or FakeSession(lambda p, s: {}))
    ok1 = w.register_warm_node_provider(manager=mgr)
    ok2 = w.register_warm_node_provider(manager=mgr)
    check(ok1 and ok2, "register_warm_node_provider succeeds and is idempotent")
    check("WarmNode" in reg._jsc_providers.value, "WarmNode key registered in _jsc_providers")
    warm_cls = reg._jsc_providers.value["WarmNode"]
    warm_inst = warm_cls()
    node_inst = node_mod.NodeJCP()
    check(warm_inst.is_available(), "WarmNodeJCP reports available before spawning Node")
    check(len(spawns) == 0, "registration/ctor/is_available spawn zero Node processes")

    warm_pref = sum(fn(warm_inst, []) for fn in reg._jsc_preferences.value)
    node_pref = sum(fn(node_inst, []) for fn in reg._jsc_preferences.value)
    check(warm_pref == 950 and warm_pref > 900 and node_pref == 0,
          "WarmNodeJCP preference is 950 (> 900) and zero for other providers")

    # Kill-switch
    os.environ["LOWTUBE_WARM_NODE"] = "0"
    try:
        check(not warm_inst.is_available(), "LOWTUBE_WARM_NODE=0 disables WarmNodeJCP.is_available()")
        check(not w.register_warm_node_provider(manager=mgr), "LOWTUBE_WARM_NODE=0 skips registration")
    finally:
        os.environ.pop("LOWTUBE_WARM_NODE", None)

    # Defensive guard on missing EJSBaseJCP attribute
    reg2, _, _, _ = _install_fake_ytdlp(missing_attr="_core_script")
    w2 = _load_worker()
    check(w2.register_warm_node_provider() is False and "WarmNode" not in reg2._jsc_providers.value,
          "missing EJSBaseJCP._core_script returns False without raising")

    # Defensive guard on unsupported major _SCRIPT_VERSION
    reg3, _, _, _ = _install_fake_ytdlp(script_version="2.0.0")
    w3 = _load_worker()
    check(w3.register_warm_node_provider() is False and "WarmNode" not in reg3._jsc_providers.value,
          "incompatible _SCRIPT_VERSION major returns False without raising")


def test_manager_protocol_breaker_and_reinit():
    _install_fake_ytdlp()
    w = _load_worker()

    # Successful miss -> need_player -> cached hit -> re-init on script hash change
    created = []
    cache = set()
    get_player_calls = []

    def handler(payload, session):
        op = payload["op"]
        if op == "init":
            cache.clear()
            return {"id": 1, "ok": True, "node": "v22.23.4"}
        if op == "solve":
            key = payload["key"]
            if key not in cache and "player" not in payload:
                return {"id": 2, "ok": True, "status": "need_player"}
            cached = key in cache
            cache.add(key)
            return {
                "id": 3, "ok": True, "status": "solved", "cached": cached,
                "responses": [{"type": "result", "data": {"abc": "xyz"}}],
            }
        return {"id": 4, "ok": True, "status": "bye"}

    def factory(cmd):
        s = FakeSession(handler)
        created.append(s)
        return s

    mgr = w.WarmNodeManager(session_factory=factory)
    r1 = mgr.solve_group(
        exe_path="node.exe", version_tuple=(22, 23, 4), jitless=False,
        lib_code="L", core_code="C", script_hash="h1",
        player_url="https://youtube.com/p1.js",
        requests_payload=[{"type": "n", "challenges": ["abc"]}],
        get_player_fn=lambda: (get_player_calls.append(1) or "PLAYER1"),
    )
    check(r1 == [{"type": "result", "data": {"abc": "xyz"}}] and len(get_player_calls) == 1,
          "first solve fetches player on need_player and returns result")

    r2 = mgr.solve_group(
        exe_path="node.exe", version_tuple=(22, 23, 4), jitless=False,
        lib_code="L", core_code="C", script_hash="h1",
        player_url="https://youtube.com/p1.js",
        requests_payload=[{"type": "n", "challenges": ["abc"]}],
        get_player_fn=lambda: (get_player_calls.append(2) or "PLAYER1"),
    )
    check(r2 == [{"type": "result", "data": {"abc": "xyz"}}] and len(get_player_calls) == 1 and len(created) == 1,
          "warm cache hit reuses session without calling get_player_fn")

    # Script hash change re-inits same live session
    mgr.solve_group(
        exe_path="node.exe", version_tuple=(22, 23, 4), jitless=False,
        lib_code="L2", core_code="C2", script_hash="h2",
        player_url="https://youtube.com/p1.js",
        requests_payload=[{"type": "n", "challenges": ["abc"]}],
        get_player_fn=lambda: (get_player_calls.append(3) or "PLAYER1"),
    )
    init_calls = [c for c in created[0].calls if c["op"] == "init"]
    check(len(created) == 1 and len(init_calls) == 2 and len(get_player_calls) == 2,
          "script hash change re-inits same process and clears cache")

    # Idle exit restarts once without tripping breaker
    attempt_box = [0]

    def idle_handler(payload, session):
        if payload["op"] == "init":
            return {"ok": True}
        if attempt_box[0] == 0:
            attempt_box[0] += 1
            raise w._WarmNodeIdleExit("idle")
        if "player" not in payload:
            return {"ok": True, "status": "need_player"}
        return {"ok": True, "status": "solved", "cached": False,
                "responses": [{"type": "result", "data": {"abc": "ok"}}]}

    idle_mgr = w.WarmNodeManager(session_factory=lambda cmd: FakeSession(idle_handler))
    res = idle_mgr.solve_group(
        exe_path="node.exe", version_tuple=(22, 23, 4), jitless=False,
        lib_code="L", core_code="C", script_hash="h1",
        player_url="p", requests_payload=[{"type": "n", "challenges": ["abc"]}],
        get_player_fn=lambda: "P",
    )
    check(res[0]["data"]["abc"] == "ok" and not idle_mgr.is_disabled()
          and idle_mgr._breaker.consecutive_failures == 0,
          "clean idle bye restarts transparently without incrementing breaker")

    # JS error and get_player_fn error do not kill session or trip breaker
    js_sessions = []

    def js_err_handler(payload, session):
        if payload["op"] == "init":
            return {"ok": True}
        if payload.get("key") == w._make_cache_key("bad", "h1"):
            return {"ok": False, "error": "boom"}
        if "player" not in payload:
            return {"ok": True, "status": "need_player"}
        return {"ok": True, "status": "solved", "cached": False,
                "responses": [{"type": "result", "data": {"a": "b"}}]}

    js_mgr = w.WarmNodeManager(session_factory=lambda cmd: (s := FakeSession(js_err_handler)) and (js_sessions.append(s) or s))
    try:
        js_mgr.solve_group(
            exe_path="node.exe", version_tuple=(22, 23, 4), jitless=False,
            lib_code="L", core_code="C", script_hash="h1",
            player_url="bad", requests_payload=[{"type": "n", "challenges": ["a"]}],
            get_player_fn=lambda: "P",
        )
        raise AssertionError("expected WarmNodeJsError")
    except w.WarmNodeJsError:
        pass
    try:
        js_mgr.solve_group(
            exe_path="node.exe", version_tuple=(22, 23, 4), jitless=False,
            lib_code="L", core_code="C", script_hash="h1",
            player_url="fetchfail", requests_payload=[{"type": "n", "challenges": ["a"]}],
            get_player_fn=lambda: (_ for _ in ()).throw(RuntimeError("http 429")),
        )
        raise AssertionError("expected WarmNodeJsError on player fetch")
    except w.WarmNodeJsError:
        pass
    check(len(js_sessions) == 1 and js_sessions[0].killed == 0 and js_mgr._breaker.consecutive_failures == 0,
          "JS error and player-fetch failure keep Node alive and do not trip breaker")

    # Circuit breaker: failure -> success resets -> 2 consecutive failures disable
    fail_flag = [True]

    def flaky_handler(payload, session):
        if fail_flag[0]:
            raise w.WarmNodeTimeoutError("timeout")
        if payload["op"] == "init":
            return {"ok": True}
        if "player" not in payload:
            return {"ok": True, "status": "need_player"}
        return {"ok": True, "status": "solved", "cached": False,
                "responses": [{"type": "result", "data": {"a": "b"}}]}

    flaky_mgr = w.WarmNodeManager(breaker_limit=2, session_factory=lambda cmd: FakeSession(flaky_handler))

    def _call():
        return flaky_mgr.solve_group(
            exe_path="node.exe", version_tuple=(22, 23, 4), jitless=False,
            lib_code="L", core_code="C", script_hash="h1",
            player_url="p", requests_payload=[{"type": "n", "challenges": ["a"]}],
            get_player_fn=lambda: "P",
        )

    for _ in range(1):
        try:
            _call()
        except w.WarmNodeTimeoutError:
            pass
    check(flaky_mgr._breaker.consecutive_failures == 1 and not flaky_mgr.is_disabled(),
          "single failure does not open breaker")
    fail_flag[0] = False
    _call()
    check(flaky_mgr._breaker.consecutive_failures == 0 and not flaky_mgr.is_disabled(),
          "success resets breaker failure counter")
    fail_flag[0] = True
    for _ in range(2):
        try:
            _call()
        except w.WarmNodeTimeoutError:
            pass
    check(flaky_mgr.is_disabled(), "two consecutive infra failures open circuit breaker")


class MockPopen:
    def __init__(self, stdout_data=b"", stderr_data=b"", *, hang_on_read=False, exit_code=None):
        self._r_in, self._w_in = os.pipe()
        self.stdin = os.fdopen(self._w_in, "wb", buffering=0)
        self.stdout = io.BytesIO(stdout_data) if not hang_on_read else _BlockingStream()
        self.stderr = io.BytesIO(stderr_data)
        self.returncode = exit_code
        self.killed = False

    def poll(self):
        return self.returncode

    def wait(self, timeout=None):
        if self.returncode is None:
            self.returncode = -9 if self.killed else 0
        return self.returncode

    def kill(self):
        self.killed = True
        self.returncode = -9
        if isinstance(self.stdout, _BlockingStream):
            self.stdout.unblock()
        try:
            os.close(self._r_in)
        except OSError:
            pass


class _BlockingStream:
    def __init__(self):
        self._ev = threading.Event()

    def readline(self, size=-1):
        self._ev.wait(5.0)
        return b""

    def unblock(self):
        self._ev.set()

    def close(self):
        self.unblock()


def test_session_protocol_errors_and_shutdown():
    _install_fake_ytdlp()
    w = _load_worker()

    cases = [
        ("invalid JSON", b"not-json\n", w.WarmNodeProtocolError),
        ("unexpected EOF", b"", w.WarmNodeProtocolError),
        ("wrong response ID", b'{"id":999,"ok":true}\n', w.WarmNodeProtocolError),
        ("oversized stdout line", (b"x" * 200) + b"\n", w.WarmNodeProtocolError),
    ]
    for label, payload, exc_type in cases:
        holder = []

        def popen_factory(*args, **kwargs):
            p = MockPopen(stdout_data=payload)
            holder.append(p)
            return p

        sess = w.WarmNodeSession(["node"], popen_cls=popen_factory, max_stdout_line=64)
        sess.start()
        try:
            sess.request({"op": "init"}, timeout=2.0)
            raise AssertionError(f"expected {exc_type.__name__} for {label}")
        except exc_type:
            pass
        check(holder[0].killed or holder[0].poll() is not None, f"session kills process on {label}")

    # Timeout kills hung session
    hung = []
    sess_t = w.WarmNodeSession(["node"], popen_cls=lambda *a, **k: (p := MockPopen(hang_on_read=True)) and (hung.append(p) or p))
    sess_t.start()
    try:
        sess_t.request({"op": "solve"}, timeout=0.1)
        raise AssertionError("expected WarmNodeTimeoutError")
    except w.WarmNodeTimeoutError:
        pass
    check(hung[0].killed, "session kills process on timeout")

    # Stderr tail cap
    big_err = (b"A" * 500) + (b"B" * 20)
    sess_e = w.WarmNodeSession(["node"], popen_cls=lambda *a, **k: MockPopen(stderr_data=big_err), max_stderr_tail=32)
    sess_e.start()
    time.sleep(0.05)
    tail = sess_e.stderr_summary()
    sess_e.kill()
    check(len(tail) == 32 and tail.endswith("B" * 20), "stderr tail buffer is bounded")

    # main() calls warm_node_shutdown() in finally
    shutdown_called = []
    orig_shutdown = w.warm_node_shutdown
    orig_stdin, orig_stdout = sys.stdin, sys.stdout
    try:
        w.warm_node_shutdown = lambda: shutdown_called.append(1)
        fake_in = io.StringIO("")
        fake_in.reconfigure = lambda **kwargs: None
        fake_out = io.StringIO()
        fake_out.reconfigure = lambda **kwargs: None
        sys.stdin = fake_in
        sys.stdout = fake_out
        w.main()
    finally:
        sys.stdin, sys.stdout = orig_stdin, orig_stdout
        w.warm_node_shutdown = orig_shutdown
    check(len(shutdown_called) == 1, "main() invokes warm_node_shutdown() in finally")


def test_prepared_player_store():
    _install_fake_ytdlp()
    w = _load_worker()
    with tempfile.TemporaryDirectory() as root:
        folder = os.path.join(root, "player-cache")
        store = w.PreparedPlayerStore(folder)
        check(store.load("a") is None and not os.path.exists(folder), "an empty store answers nothing and creates nothing")
        text = "код \r\n\u2028 '\"" * 9
        store.save("a", text)
        check(store.load("a") == text, "the prepared player is returned exactly as it was saved")
        with open(store._path("a"), "r+b") as file:
            file.seek(80)
            file.write(b"#")
        check(store.load("a") is None and not os.path.exists(store._path("a")), "a damaged file is refused and removed")
        for index, key in enumerate("abcd"):
            store.save(key, "code " + key)
            os.utime(store._path(key), (1000 + index, 1000 + index)) if os.path.exists(store._path(key)) else None
        store.save("e", "code e")
        left = [key for key in "abcde" if store.load(key)]
        check(left == ["c", "d", "e"] and len(os.listdir(folder)) == 3, "only the three newest players stay")
        ahead = w.PreparedPlayerStore(os.path.join(root, "ahead"))
        later = time.time() + 60
        for key in "cde":
            ahead.save(key, "code " + key)
            os.utime(ahead._path(key), (later, later))
        ahead.save("f", "code f")
        check(ahead.load("f") == "code f" and len(os.listdir(os.path.join(root, "ahead"))) == 3,
              "the player just saved stays even when the clock makes the others look newer")
        off = w.PreparedPlayerStore("")
        off.save("a", "x")
        check(off.load("a") is None, "without a folder nothing is kept")
        blocked = w.PreparedPlayerStore(os.path.join(store._path("c"), "x"))
        blocked.save("a", "x")
        check(blocked.load("a") is None, "a folder that cannot be created is not an error")

        sent = []
        stale = [False]

        def handler(payload, session):
            if payload["op"] != "solve":
                return {"ok": True}
            sent.append(next((name for name in ("player", "prepared") if name in payload), "key"))
            if sent[-1] == "key" or (sent[-1] == "prepared" and stale[0]):
                return {"ok": True, "status": "need_player"}
            answer = {"ok": True, "status": "solved", "cached": False, "responses": [{"type": "result", "data": {}}]}
            if payload.get("keep"):
                answer["prepared"] = "prepared code"
            return answer

        def solve(url="https://youtube.com/p.js"):
            sent.clear()
            manager = w.WarmNodeManager(session_factory=lambda cmd: FakeSession(handler), store=store)
            manager.solve_group(exe_path="node.exe", version_tuple=(22, 23, 4), jitless=False, lib_code="L", core_code="C",
                                script_hash="h", player_url=url, requests_payload=[{"type": "n", "challenges": ["a"]}],
                                get_player_fn=lambda: "PLAYER")
            return ",".join(sent)

        check(solve() == "key,player", "a new player is prepared from its code")
        check(solve() == "key,prepared", "the next run of the program uses the saved form and does not ask for the code")
        check(solve("https://youtube.com/other.js") == "key,player", "another player version is prepared anew")
        stale[0] = True
        check(solve() == "key,prepared,player", "a saved player that no longer solves is replaced")
        stale[0] = False
        check(solve() == "key,prepared", "and the replacement is used afterwards")


def test_real_node_if_present():
    if not node_installed():
        print("INFO: tools/js/node22/node.exe not present; skipping optional local Node runtime checks")
        return

    _install_fake_ytdlp()
    w = _load_worker()

    # Fake solver lib/core to verify real Node driver protocol, LRU, stripping preprocessed_player, and re-init.
    fake_lib = "const lib = { tag: 'fake' };"
    fake_core = r"""
    var jsc = function(input) {
      if (input.type === 'player') {
        const pp = 'PP:' + input.player;
        return {
          type: 'result',
          preprocessed_player: pp,
          responses: input.requests.map((r) => ({ type: 'result', data: Object.fromEntries(r.challenges.map((c) => [c, pp + ':' + c])) }))
        };
      }
      return {
        type: 'result',
        responses: input.requests.map((r) => ({ type: 'result', data: Object.fromEntries(r.challenges.map((c) => [c, input.preprocessed_player + ':' + c])) }))
      };
    };
    """

    cmd = [str(NODE_EXE), *w.build_node_args((22, 23, 4)), "-e", w._node_driver_eval_arg()]
    sess = w.WarmNodeSession(cmd)
    try:
        sess.start()
        init_r = sess.request({
            "op": "init", "lib": fake_lib, "core": fake_core, "hash": "h1",
            "maxEntries": 2, "maxBytes": 40,
        }, timeout=10.0)
        check(init_r.get("ok") is True and str(init_r.get("node", "")).startswith("v"),
              "real Node driver initializes cleanly")

        # Miss -> need_player
        miss = sess.request({"op": "solve", "key": "k1", "requests": [{"type": "n", "challenges": ["c1"]}]}, timeout=10.0)
        check(miss.get("ok") is True and miss.get("status") == "need_player", "real Node reports need_player on miss")

        # Solve with player -> caches & strips preprocessed_player
        s1 = sess.request({"op": "solve", "key": "k1", "player": "P1", "requests": [{"type": "n", "challenges": ["c1"]}]}, timeout=10.0)
        check(s1.get("ok") and s1.get("cached") is False and "preprocessed_player" not in s1
              and s1["responses"][0]["data"]["c1"] == "PP:P1:c1",
              "real Node solves cold player and strips preprocessed_player from stdout")

        # Hit -> cached: true
        s2 = sess.request({"op": "solve", "key": "k1", "requests": [{"type": "n", "challenges": ["c2"]}]}, timeout=10.0)
        check(s2.get("ok") and s2.get("cached") is True and "preprocessed_player" not in s2
              and s2["responses"][0]["data"]["c2"] == "PP:P1:c2",
              "real Node serves warm LRU cache hit without player payload")

        # LRU entry eviction (maxEntries=2): add k2 and k3 -> k1 evicted
        sess.request({"op": "solve", "key": "k2", "player": "P2", "requests": [{"type": "n", "challenges": ["c"]}]}, timeout=10.0)
        sess.request({"op": "solve", "key": "k3", "player": "P3", "requests": [{"type": "n", "challenges": ["c"]}]}, timeout=10.0)
        k1_again = sess.request({"op": "solve", "key": "k1", "requests": [{"type": "n", "challenges": ["c"]}]}, timeout=10.0)
        check(k1_again.get("status") == "need_player", "real Node evicts oldest LRU entry at maxEntries")

        # LRU byte cap (maxBytes=40): oversized entry is not cached
        big = "X" * 50
        sess.request({"op": "solve", "key": "kbig", "player": big, "requests": [{"type": "n", "challenges": ["c"]}]}, timeout=10.0)
        kbig_again = sess.request({"op": "solve", "key": "kbig", "requests": [{"type": "n", "challenges": ["c"]}]}, timeout=10.0)
        check(kbig_again.get("status") == "need_player", "real Node skips caching entry exceeding byte cap")

        # Re-init in same process clears LRU cache
        init_r2 = sess.request({"op": "init", "lib": fake_lib, "core": fake_core, "hash": "h2"}, timeout=10.0)
        k3_after = sess.request({"op": "solve", "key": "k3", "requests": [{"type": "n", "challenges": ["c"]}]}, timeout=10.0)
        check(init_r2.get("ok") is True and k3_after.get("status") == "need_player",
              "real Node re-init succeeds in same process and clears LRU")

        # Sandbox denies fs.read
        sb_core = r"""
        var jsc = function() {
          const has = Boolean(process.permission && process.permission.has('fs.read'));
          let denied = false;
          try { process.getBuiltinModule('fs').readFileSync('C:\\Windows\\win.ini'); } catch (e) { denied = (e && e.code === 'ERR_ACCESS_DENIED'); }
          return { type: 'result', responses: [{ type: 'result', data: { has: String(has), denied: String(denied) } }] };
        };
        """
        sess.request({"op": "init", "lib": fake_lib, "core": sb_core, "hash": "hsb"}, timeout=10.0)
        sb = sess.request({"op": "solve", "key": "ksb", "player": "x", "requests": [{"type": "n", "challenges": ["c"]}]}, timeout=10.0)
        check(sb["responses"][0]["data"] == {"has": "false", "denied": "true"},
              "real Node permission sandbox denies fs.read")

        # yt-dlp-ejs 0.9 format: the core calls require() for its libraries and exports jsc.default.
        new_lib = "var lib = { lib: { meriyah: { tag: 'bundled' } } };"
        new_core = """var jsc = { default: (input) => ({ type: 'result', responses: input.requests.map((r) => (
            { type: 'result', data: { tag: require('meriyah').tag } })) }) };"""
        init_new = sess.request({"op": "init", "lib": new_lib, "core": new_core, "hash": "h09"}, timeout=10.0)
        solved = sess.request({"op": "solve", "key": "k", "player": "p",
                               "requests": [{"type": "n", "challenges": ["c"]}]}, timeout=10.0)
        check(init_new.get("ok") is True and solved.get("ok") is True
              and solved["responses"][0]["data"] == {"tag": "bundled"},
              "real Node runs the yt-dlp-ejs 0.9 solver format")
        bad_core = "var jsc = { default: require('fs') };"
        init_bad = sess.request({"op": "init", "lib": new_lib, "core": bad_core, "hash": "hbad"}, timeout=10.0)
        check(init_bad.get("ok") is False and "Missing library: fs" in init_bad.get("error", ""),
              "solver require() never reaches Node.js modules")

        # Clean quit
        sess.close()
        check(sess._proc.returncode == 0, "real Node exits with code 0 on quit")
    finally:
        sess.kill()

    # Idle self-exit test (short override)
    sess_idle = w.WarmNodeSession(cmd)
    try:
        sess_idle.start()
        sess_idle.request({"op": "init", "lib": fake_lib, "core": fake_core, "hash": "hidle", "idleMs": 120}, timeout=10.0)
        time.sleep(0.35)
        try:
            sess_idle.request({"op": "solve", "key": "k1", "requests": []}, timeout=2.0)
            raise AssertionError("expected _WarmNodeIdleExit")
        except w._WarmNodeIdleExit:
            pass
        check(True, "real Node idle timer emits bye and exits cleanly")
    finally:
        sess_idle.kill()

    # Real yt_dlp_ejs solver + bad player keeps Node alive
    ejs_lib_path = YTDLP_PACKAGES / "yt_dlp_ejs" / "yt" / "solver" / "lib.min.js"
    ejs_core_path = YTDLP_PACKAGES / "yt_dlp_ejs" / "yt" / "solver" / "core.min.js"
    if ejs_lib_path.is_file() and ejs_core_path.is_file():
        real_lib = ejs_lib_path.read_text(encoding="utf-8")
        real_core = ejs_core_path.read_text(encoding="utf-8")
        sess_ejs = w.WarmNodeSession(cmd)
        try:
            sess_ejs.start()
            ir = sess_ejs.request({"op": "init", "lib": real_lib, "core": real_core, "hash": "real"}, timeout=15.0)
            bad = sess_ejs.request({"op": "solve", "key": "bad", "player": "not a player",
                                    "requests": [{"type": "n", "challenges": ["abc"]}]}, timeout=15.0)
            check(ir.get("ok") is True and bad.get("ok") is False and sess_ejs.is_alive(),
                  "real yt_dlp_ejs returns structured error on garbage player and stays alive")
        finally:
            sess_ejs.kill()


def test_real_node_prepared_player():
    if not node_installed():
        return
    _install_fake_ytdlp()
    w = _load_worker()
    core = r"""
    var jsc = function(input) {
      const prepared = input.type === 'player' ? 'PP:' + input.player : input.preprocessed_player;
      if (prepared === 'throws') throw new Error('broken');
      const type = prepared === 'fails' ? 'error' : 'result';
      return { type: 'result', preprocessed_player: prepared, responses: input.requests.map((r) => ({ type, data: { from: prepared }, error: 'x' })) };
    };
    """
    session = w.WarmNodeSession([str(NODE_EXE), *w.build_node_args((22, 23, 4)), "-e", w._node_driver_eval_arg()])
    try:
        session.start()
        session.request({"op": "init", "lib": "const lib = {};", "core": core, "hash": "h"}, timeout=10.0)
        requests = [{"type": "n", "challenges": ["a"]}]

        def solve(key, **extra):
            return session.request({"op": "solve", "key": key, "requests": requests, **extra}, timeout=20.0)

        big = "x" * (5 * 1024 * 1024)
        check(solve("a", player=big, keep=True).get("prepared") == "PP:" + big, "real Node driver hands out a prepared player of 5 MB")
        check("prepared" not in solve("b", player="p"), "real Node driver keeps it to itself unless asked")
        check(solve("c", prepared="PP:saved")["responses"][0]["data"] == {"from": "PP:saved"} and solve("c")["cached"] is True,
              "real Node driver solves with a saved player and remembers it")
        check(solve("d", prepared="throws").get("status") == "need_player" and solve("d", prepared="fails").get("status") == "need_player"
              and solve("d").get("status") == "need_player", "real Node driver asks for the code when a saved player fails, and does not remember it")
    finally:
        session.close()


def test_real_ytdlp_registration_if_present():
    if not YTDLP_PACKAGES.is_dir():
        print("INFO: tools/yt-dlp/packages not present; skipping optional real yt_dlp registration check")
        return

    code = (
        "import importlib.util, sys, types; "
        f"sys.path.insert(0, {str(YTDLP_PACKAGES)!r}); "
        f"spec = importlib.util.spec_from_file_location('w', {str(WORKER_PATH)!r}); "
        "w = importlib.util.module_from_spec(spec); spec.loader.exec_module(w); "
        "ok = w.register_warm_node_provider(); "
        "from yt_dlp.extractor.youtube.jsc._registry import _jsc_providers, _jsc_preferences; "
        "assert ok and 'WarmNode' in _jsc_providers.value; "
        "wcls = _jsc_providers.value['WarmNode']; ncls = _jsc_providers.value['Node']; "
        "ie = types.SimpleNamespace(get_param=lambda k, d=None: {} if d is None else d); "
        "wscore = sum(p(wcls(ie, None, {}), []) for p in _jsc_preferences.value); "
        "nscore = sum(p(ncls(ie, None, {}), []) for p in _jsc_preferences.value); "
        "assert wscore > nscore, (wscore, nscore); "
        "print(f'{wscore}>{nscore}')"
    )
    proc = subprocess.run([sys.executable, "-I", "-B", "-c", code],
                          capture_output=True, text=True, encoding="utf-8", timeout=20)
    check(proc.returncode == 0 and proc.stdout.strip() == "950>900",
          f"real yt_dlp registers WarmNode above Node ({proc.stdout.strip()} {proc.stderr.strip()})")


def test_extractor_session_follows_system_proxy():
    _install_fake_ytdlp()
    created = []

    class FakeYoutubeDL:
        def __init__(self, params):
            self.closed = False
            created.append(self)

        def close(self):
            self.closed = True

    parsed = []
    fake = sys.modules["yt_dlp"]
    fake.YoutubeDL = FakeYoutubeDL
    fake.parse_options = lambda args: parsed.append(list(args)) or types.SimpleNamespace(ydl_opts={})
    w = _load_worker()
    proxies = {"https": "http://127.0.0.1:18080", "http": "http://127.0.0.1:18080"}
    original = urllib.request.getproxies
    urllib.request.getproxies = lambda: dict(proxies)
    fast_args = ["--no-playlist"]
    node_args = ["--js-runtimes", "node:x", "--no-playlist"]
    try:
        fast = w.extractor(fast_args)
        node = w.extractor(node_args)
        check(fast is not node and w.sessions[False][1] is fast and w.sessions[True][1] is node,
              "no-JS and Node.js requests keep separate extractor sessions")
        check(w.extractor([*fast_args, "--verbose"]) is fast and w.extractor(node_args) is node and len(created) == 2,
              "unchanged system proxy reuses warm extractor sessions")
        proxies.clear()
        fast2 = w.extractor(fast_args)
        node2 = w.extractor(node_args)
        check(fast2 is not fast and node2 is not node and fast.closed and node.closed,
              "system proxy change rebuilds both extractor sessions")
        check(w.sessions[False][1] is fast2 and w.sessions[True][1] is node2 and len(created) == 4,
              "rebuilt sessions stay in their own no-JS and Node.js slots")
        check(parsed[-1] == [*node_args, "--verbose"], "rebuilt session keeps plain extractor options")
    finally:
        urllib.request.getproxies = original


def test_worker_process_accepts_bom():
    # A console with a UTF-8 input code page makes .NET Framework write a BOM first.
    with tempfile.TemporaryDirectory() as folder:
        package = Path(folder) / "yt_dlp"
        package.mkdir()
        (package / "__init__.py").write_text(
            "import types\n"
            "class YoutubeDL:\n"
            "    def __init__(self, params): pass\n"
            "    def close(self): pass\n"
            "def parse_options(args): return types.SimpleNamespace(ydl_opts={})\n", encoding="utf-8")
        env = dict(os.environ, PYTHONPATH=folder)
        for name, prefix in (("without a BOM", b""), ("with a UTF-8 BOM", b"\xef\xbb\xbf")):
            proc = subprocess.run([sys.executable, "-B", str(WORKER_PATH)],
                                  input=prefix + b'{"fast":[],"node":[]}\n',
                                  capture_output=True, env=env, timeout=30)
            check(proc.returncode == 0 and proc.stdout.strip() == b"ready 1",
                  f"worker process starts when stdin begins {name}")


def test_worker_forgets_refused_visitor():
    # Every fake session has its own number, as every real one has its own anonymous visitor.
    with tempfile.TemporaryDirectory() as folder:
        package = Path(folder) / "yt_dlp"
        package.mkdir()
        (package / "__init__.py").write_text(
            "import sys, types\n"
            "class YoutubeDL:\n"
            "    count = 0\n"
            "    def __init__(self, params): YoutubeDL.count += 1; self.visitor = YoutubeDL.count\n"
            "    def extract_info(self, url, download): return {'visitor': self.visitor}\n"
            "    def sanitize_info(self, data): return data\n"
            "    def close(self): sys.stderr.write('closed %d\\n' % self.visitor)\n"
            "def parse_options(args): return types.SimpleNamespace(ydl_opts={})\n", encoding="utf-8")
        url = ["--", "https://www.youtube.com/watch?v=rMW2sfAWIJU"]
        requests = [{"fast": [], "node": []}]
        for number, fresh in enumerate((False, False, True, False)):
            requests.append({"id": number, "args": url, "new_visitor": fresh})
        proc = subprocess.run([sys.executable, "-B", str(WORKER_PATH)],
                              input="".join(json.dumps(r) + "\n" for r in requests).encode(),
                              capture_output=True, env=dict(os.environ, PYTHONPATH=folder), timeout=30)
        replies = [json.loads(line) for line in proc.stdout.splitlines()[1:]]
        check([json.loads(r["output"])["visitor"] for r in replies] == [1, 1, 2, 2],
              "worker keeps its visitor until the host asks for a new one")
        check(proc.returncode == 0 and proc.stderr.split() == [b"closed", b"1", b"closed", b"2"],
              "session of the refused visitor is closed")
    _install_fake_ytdlp()
    w = _load_worker()
    closed = []
    for mode in (False, True):
        w.sessions[mode] = ("key", types.SimpleNamespace(close=lambda mode=mode: closed.append(mode)))
    w.forget_visitor(["--js-runtimes", "node:x", *url])
    w.forget_visitor(["--js-runtimes", "node:x", *url])
    check(closed == [True] and list(w.sessions) == [False], "a refused Node.js visitor leaves the no-JS one alone")


def main():
    test_args_and_guards()
    test_manager_protocol_breaker_and_reinit()
    test_session_protocol_errors_and_shutdown()
    test_prepared_player_store()
    test_extractor_session_follows_system_proxy()
    test_worker_process_accepts_bom()
    test_worker_forgets_refused_visitor()
    test_real_node_if_present()
    test_real_node_prepared_player()
    test_real_ytdlp_registration_if_present()
    print(f"Warm Node JSC offline checks complete: {PASS_COUNT} passed.")


if __name__ == "__main__":
    main()
