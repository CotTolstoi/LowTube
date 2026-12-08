"""Offline deterministic proxy throughput, disconnect, semaphore, 403-lmt, and SQLite WAL soak benchmark."""

from __future__ import annotations

import http.client
import http.server
import json
import os
import socket
import sqlite3
import struct
import sys
import tempfile
import threading
import time
import tracemalloc
import urllib.parse
from unittest import mock

_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

import server  # noqa: E402


_PATTERN_256 = bytes(((i * 131 + 17) & 0xFF) for i in range(256))
_PATTERN_BUF = _PATTERN_256 * ((2 * 1024 * 1024) // 256 + 2)
_PATTERN_MV = memoryview(_PATTERN_BUF)


def _pattern_slice(start: int, length: int) -> bytes:
    """Return deterministic, fast-to-generate bytes for offset [start, start + length)."""
    lead = start & 0xFF
    if lead + length <= len(_PATTERN_BUF):
        return _PATTERN_BUF[lead : lead + length]
    return (_PATTERN_256[lead:] + _PATTERN_256 * ((length + lead) // 256 + 1))[:length]


def _percentile(sorted_vals: list[float], pct: float) -> float:
    if not sorted_vals:
        return 0.0
    if len(sorted_vals) == 1:
        return sorted_vals[0]
    idx = (len(sorted_vals) - 1) * pct
    lo = int(idx)
    hi = min(lo + 1, len(sorted_vals) - 1)
    frac = idx - lo
    return sorted_vals[lo] * (1.0 - frac) + sorted_vals[hi] * frac


def _wait_thread_count(limit: int, timeout: float = 2.0) -> int:
    deadline = time.monotonic() + timeout
    cur = threading.active_count()
    while cur > limit and time.monotonic() < deadline:
        time.sleep(0.05)
        cur = threading.active_count()
    return cur


class _MockUpstreamState:
    def __init__(self) -> None:
        self.total_size = 64 * 1024 * 1024
        self.barrier_lock = threading.Lock()
        self.barrier_enabled = False
        self.barrier_arrived = 0
        self.barrier_target = 32
        self.barrier_all_entered = threading.Event()
        self.barrier_release = threading.Event()


def _make_mock_upstream_handler(state: _MockUpstreamState):
    class _UpstreamHandler(http.server.BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        disable_nagle_algorithm = True

        def log_message(self, fmt, *args):
            pass

        def handle(self):
            try:
                super().handle()
            except (socket.timeout, TimeoutError, BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                self.close_connection = True

        def finish(self):
            try:
                super().finish()
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                self.close_connection = True

        def do_GET(self):
            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path

            if path == "/expired":
                body = b"Forbidden"
                self.send_response(403)
                self.send_header("Content-Type", "text/plain")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return

            if path == "/hold":
                with state.barrier_lock:
                    state.barrier_arrived += 1
                    if state.barrier_arrived >= state.barrier_target:
                        state.barrier_all_entered.set()
                state.barrier_release.wait(timeout=10.0)
                body = b"OK"
                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                try:
                    self.wfile.write(body)
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    self.close_connection = True
                return

            total = state.total_size
            rng = self.headers.get("Range", "")
            if rng.startswith("bytes="):
                spec = rng[len("bytes="):].split(",", 1)[0].strip()
                s_str, e_str = spec.split("-", 1)
                start = int(s_str) if s_str else 0
                end = int(e_str) if e_str else total - 1
                end = min(end, total - 1)
                if start < 0 or start > end:
                    self.send_response(416)
                    self.send_header("Content-Range", f"bytes */{total}")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                length = end - start + 1
                self.send_response(206)
                self.send_header("Content-Type", "video/mp4")
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
                self.send_header("Content-Length", str(length))
                self.end_headers()
                offset = start
                remaining = length
                try:
                    while remaining > 0:
                        step = min(65536, remaining)
                        lead = offset & 0xFF
                        self.wfile.write(_PATTERN_MV[lead : lead + step])
                        offset += step
                        remaining -= step
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    self.close_connection = True
                return

            # Full stream (used for abrupt disconnect test)
            stream_len = 16 * 1024 * 1024
            self.send_response(200)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(stream_len))
            self.end_headers()
            offset = 0
            try:
                while offset < stream_len:
                    step = min(65536, stream_len - offset)
                    lead = offset & 0xFF
                    self.wfile.write(_PATTERN_MV[lead : lead + step])
                    offset += step
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                self.close_connection = True

    return _UpstreamHandler


class _UpstreamServer(http.server.ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True
    request_queue_size = 64


def run_benchmark() -> dict[str, object]:
    tmpdir_obj = tempfile.TemporaryDirectory()
    tmpdir = tmpdir_obj.name

    orig_db_path = server.DB_PATH
    orig_cookies_path = server.MANAGED_COOKIES_PATH
    orig_account_info = dict(server.ACCOUNT_INFO)
    orig_cookie_opts = dict(server._COOKIE_OPTS)
    orig_sem_timeout = server._REQUEST_SEM_TIMEOUT

    server.close_db()
    server._close_all_ydl_lanes()

    upstream_state = _MockUpstreamState()
    upstream_httpd = None
    lt_httpd = None
    metrics: dict[str, object] = {}

    try:
        upstream_httpd = _UpstreamServer(("127.0.0.1", 0), _make_mock_upstream_handler(upstream_state))
        up_port = upstream_httpd.server_address[1]
        threading.Thread(target=upstream_httpd.serve_forever, daemon=True, name="bench-upstream").start()

        server.MANAGED_COOKIES_PATH = os.path.join(tmpdir, "cookies.txt")
        server._set_account_none()
        server.init_db(os.path.join(tmpdir, "bench_lowtube.db"))
        server._video_cache.evict_where(lambda _k, _v: True)
        server._clear_feed_mem_cache()
        with server._tv_lock:
            server._tv_devices.clear()
            server._playback_queue.clear()

        lt_httpd = server._LowTubeServer(("127.0.0.1", 0), server.LowTubeHandler)
        lt_port = lt_httpd.server_address[1]
        threading.Thread(target=lt_httpd.serve_forever, daemon=True, name="bench-lowtube").start()

        # Warm up handler/pool before taking baseline thread/memory measurements
        conn_w = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=5)
        try:
            conn_w.request("GET", "/api/ping")
            r_w = conn_w.getresponse()
            r_w.read()
            assert r_w.status == 200
        finally:
            conn_w.close()

        # ------------------------------------------------------------------
        # Test 1: Dual-Stream 4K60 Proxy Throughput & Memory/Thread Stability
        # ------------------------------------------------------------------
        tok_v = server.register_proxy_url(f"http://127.0.0.1:{up_port}/media/video.webm?lmt=1000", vid="VBENCH00001")
        tok_a = server.register_proxy_url(f"http://127.0.0.1:{up_port}/media/audio.m4a?lmt=1000", vid="VBENCH00001")

        # Pre-warm urllib3 pool once
        c0 = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=10)
        try:
            c0.request("GET", f"/proxy?k={tok_v}", headers={"Range": "bytes=0-1023"})
            r0 = c0.getresponse()
            assert r0.status == 206
            assert r0.read() == _pattern_slice(0, 1024)
        finally:
            c0.close()

        chunk_size = 2 * 1024 * 1024  # 2 MiB
        chunks_per_client = 16        # 32 MiB per stream * 2 streams = 64 MiB
        baseline_threads = threading.active_count()
        tracemalloc.start()
        snap_before = tracemalloc.get_traced_memory()

        ttfbs_ms: list[float] = []
        ttfb_lock = threading.Lock()
        client_errors: list[str] = []
        total_bytes = [0]

        def _range_worker(tok: str, stream_idx: int) -> None:
            conn = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=15)
            try:
                for i in range(chunks_per_client):
                    start = (stream_idx * chunks_per_client + i) * chunk_size
                    end = start + chunk_size - 1
                    t_req = time.perf_counter()
                    conn.request("GET", f"/proxy?k={tok}", headers={"Range": f"bytes={start}-{end}"})
                    resp = conn.getresponse()
                    first = resp.read(1)
                    ttfb_ms = (time.perf_counter() - t_req) * 1000.0
                    if resp.status != 206:
                        resp.read()
                        client_errors.append(f"Expected 206, got {resp.status}")
                        return
                    if not first or first[0] != _PATTERN_BUF[start & 0xFF]:
                        resp.read()
                        client_errors.append(f"First byte mismatch at offset {start}")
                        return
                    received = 1
                    cur_off = start + 1
                    while received < chunk_size:
                        piece = resp.read(min(65536, chunk_size - received))
                        if not piece:
                            break
                        lead = cur_off & 0xFF
                        if memoryview(piece) != _PATTERN_MV[lead : lead + len(piece)]:
                            client_errors.append(f"Byte mismatch at offset {cur_off} (len={len(piece)})")
                            return
                        received += len(piece)
                        cur_off += len(piece)
                    if received != chunk_size:
                        client_errors.append(f"Truncated chunk at offset {start}: {received} != {chunk_size}")
                        return
                    with ttfb_lock:
                        ttfbs_ms.append(ttfb_ms)
                        total_bytes[0] += received
            except Exception as exc:
                client_errors.append(f"Worker exception: {exc!r}")
            finally:
                conn.close()

        t0 = time.perf_counter()
        tw1 = threading.Thread(target=_range_worker, args=(tok_v, 0))
        tw2 = threading.Thread(target=_range_worker, args=(tok_a, 1))
        tw1.start()
        tw2.start()
        tw1.join(timeout=30.0)
        tw2.join(timeout=30.0)
        elapsed_s = time.perf_counter() - t0

        cur_mem, peak_mem = tracemalloc.get_traced_memory()
        tracemalloc.stop()
        threads_after_1 = _wait_thread_count(baseline_threads + 2, timeout=2.0)

        assert not client_errors, f"Test 1 errors: {client_errors}"
        assert total_bytes[0] == 64 * 1024 * 1024, f"Unexpected byte total: {total_bytes[0]}"
        mb_s = (total_bytes[0] / (1024 * 1024)) / elapsed_s
        mbps = (total_bytes[0] * 8 / 1_000_000) / elapsed_s
        assert mb_s > 15.0, f"Throughput too low: {mb_s:.2f} MB/s"
        assert threads_after_1 <= baseline_threads + 2, (
            f"Leaked threads in Test 1: baseline={baseline_threads}, after={threads_after_1}"
        )

        ttfbs_sorted = sorted(ttfbs_ms)
        t1_metrics = {
            "bytes_mib": round(total_bytes[0] / (1024 * 1024), 2),
            "elapsed_s": round(elapsed_s, 3),
            "mb_s": round(mb_s, 2),
            "mbps": round(mbps, 2),
            "ttfb_p50_ms": round(_percentile(ttfbs_sorted, 0.50), 2),
            "ttfb_p95_ms": round(_percentile(ttfbs_sorted, 0.95), 2),
            "ttfb_p99_ms": round(_percentile(ttfbs_sorted, 0.99), 2),
            "threads_baseline": baseline_threads,
            "threads_after": threads_after_1,
            "tracemalloc_cur_kib": round((cur_mem - snap_before[0]) / 1024.0, 1),
            "tracemalloc_peak_kib": round((peak_mem - snap_before[0]) / 1024.0, 1),
        }
        metrics["test1_throughput"] = t1_metrics
        print(
            f"[PASS] Test 1 Dual-Stream 4K60 Proxy: {t1_metrics['mb_s']} MB/s "
            f"({t1_metrics['mbps']} Mbps), TTFB p50/p95/p99={t1_metrics['ttfb_p50_ms']}/"
            f"{t1_metrics['ttfb_p95_ms']}/{t1_metrics['ttfb_p99_ms']} ms, "
            f"threads={baseline_threads}->{threads_after_1}, "
            f"tracemalloc peak={t1_metrics['tracemalloc_peak_kib']} KiB"
        )

        # ------------------------------------------------------------------
        # Test 2: Abrupt Socket Reset Resilience (20 Hard Disconnects)
        # ------------------------------------------------------------------
        tok_full = server.register_proxy_url(f"http://127.0.0.1:{up_port}/media/full.mp4?lmt=1000", vid="VBENCH00002")
        base_t2 = threading.active_count()
        rst_errors: list[str] = []

        def _hard_disconnect_worker() -> None:
            sock = socket.create_connection(("127.0.0.1", lt_port), timeout=5)
            try:
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
                req = (
                    f"GET /proxy?k={tok_full} HTTP/1.1\r\n"
                    f"Host: 127.0.0.1:{lt_port}\r\n\r\n"
                ).encode("ascii")
                sock.sendall(req)
                received = 0
                while received < 65536:
                    data = sock.recv(16384)
                    if not data:
                        break
                    received += len(data)
            except Exception as exc:
                rst_errors.append(repr(exc))
            finally:
                sock.close()

        rst_threads = [threading.Thread(target=_hard_disconnect_worker) for _ in range(20)]
        for t in rst_threads:
            t.start()
        for t in rst_threads:
            t.join(timeout=10.0)

        assert not rst_errors, f"Test 2 client send errors: {rst_errors}"
        threads_after_2 = _wait_thread_count(base_t2 + 2, timeout=2.5)
        assert threads_after_2 <= base_t2 + 2, (
            f"Leaked threads after 20 hard disconnects: base={base_t2}, after={threads_after_2}"
        )

        # Verify pool health & /api/ping responsiveness
        c_chk = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=5)
        try:
            for i in range(10):
                s_off = i * 4096
                e_off = s_off + 4095
                c_chk.request("GET", f"/proxy?k={tok_v}", headers={"Range": f"bytes={s_off}-{e_off}"})
                r = c_chk.getresponse()
                body = r.read()
                assert r.status == 206, f"Post-reset /proxy status {r.status}"
                assert body == _pattern_slice(s_off, 4096)
            c_chk.request("GET", "/api/ping")
            rp = c_chk.getresponse()
            assert rp.status == 200 and json.loads(rp.read())["app"] == "LowTube_TV"
        finally:
            c_chk.close()

        metrics["test2_disconnects"] = {
            "hard_resets": 20,
            "threads_baseline": base_t2,
            "threads_after": threads_after_2,
            "post_reset_206_ok": 10,
        }
        print(
            f"[PASS] Test 2 Abrupt Disconnects: 20 SO_LINGER resets, "
            f"threads={base_t2}->{threads_after_2}, 10/10 follow-up 206 + /api/ping OK"
        )

        # ------------------------------------------------------------------
        # Test 3: Concurrency Cap (_REQUEST_SEMAPHORE(32)) Saturation & Recovery
        # ------------------------------------------------------------------
        tok_hold = server.register_proxy_url(f"http://127.0.0.1:{up_port}/hold", vid="VBENCH00003")
        server._REQUEST_SEM_TIMEOUT = 0.4
        upstream_state.barrier_arrived = 0
        upstream_state.barrier_target = 32
        upstream_state.barrier_all_entered.clear()
        upstream_state.barrier_release.clear()

        hold_results: list[int] = []
        hold_lock = threading.Lock()

        def _hold_worker() -> None:
            c = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=15)
            try:
                c.request("GET", f"/proxy?k={tok_hold}")
                r = c.getresponse()
                r.read()
                with hold_lock:
                    hold_results.append(r.status)
            finally:
                c.close()

        hold_threads = [threading.Thread(target=_hold_worker) for _ in range(32)]
        for t in hold_threads:
            t.start()

        assert upstream_state.barrier_all_entered.wait(timeout=8.0), (
            f"Only {upstream_state.barrier_arrived}/32 reached upstream barrier"
        )

        # 33rd request must get 503 with Retry-After: 1 and Content-Length: 0
        c33 = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=5)
        try:
            c33.request("GET", f"/proxy?k={tok_hold}")
            r33 = c33.getresponse()
            b33 = r33.read()
            assert r33.status == 503, f"Expected 503, got {r33.status}"
            assert r33.getheader("Retry-After") == "1", r33.getheaders()
            assert r33.getheader("Content-Length") == "0", r33.getheaders()
            assert b33 == b""
        finally:
            c33.close()
            upstream_state.barrier_release.set()

        for t in hold_threads:
            t.join(timeout=10.0)
        assert len(hold_results) == 32 and all(s == 200 for s in hold_results), hold_results

        # 34th request recovers immediately with 200 OK
        c34 = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=5)
        try:
            c34.request("GET", f"/proxy?k={tok_hold}")
            r34 = c34.getresponse()
            b34 = r34.read()
            assert r34.status == 200 and b34 == b"OK"
        finally:
            c34.close()

        metrics["test3_semaphore"] = {"saturated_at": 32, "33rd_status": 503, "34th_status": 200}
        print("[PASS] Test 3 Semaphore(32): 32 held, 33rd->503 (Retry-After:1, CL:0), 34th->200 OK")

        # ------------------------------------------------------------------
        # Test 4: Mid-Stream 403 -> lmt Transparent Recovery Under Active Range Traffic
        # ------------------------------------------------------------------
        expired_a = f"http://127.0.0.1:{up_port}/expired?itag=315&lmt=5555"
        tok_403_a = server.register_proxy_url(expired_a, vid="VB403A00001", itag="315", codec="vp9", format_id="315")
        fresh_same_lmt = f"http://127.0.0.1:{up_port}/media/v.webm?itag=315&lmt=5555"

        with mock.patch.object(
            server,
            "fetch_video_info",
            return_value={"formats": [{"format_id": "315", "url": fresh_same_lmt}]},
        ):
            ca = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=5)
            try:
                ca.request("GET", f"/proxy?k={tok_403_a}", headers={"Range": "bytes=1024-8191"})
                ra = ca.getresponse()
                ba = ra.read()
                assert ra.status == 206, f"Expected 206 on matching lmt recovery, got {ra.status}"
                assert ba == _pattern_slice(1024, 7168)
            finally:
                ca.close()

        expired_b = f"http://127.0.0.1:{up_port}/expired?itag=315&lmt=5555"
        tok_403_b = server.register_proxy_url(expired_b, vid="VB403B00001", itag="315", codec="vp9", format_id="315")
        fresh_diff_lmt = f"http://127.0.0.1:{up_port}/media/v.webm?itag=315&lmt=9999"

        with mock.patch.object(
            server,
            "fetch_video_info",
            return_value={"formats": [{"format_id": "315", "url": fresh_diff_lmt}]},
        ):
            cb = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=5)
            try:
                cb.request("GET", f"/proxy?k={tok_403_b}", headers={"Range": "bytes=1024-8191"})
                rb = cb.getresponse()
                bb = rb.read()
                assert rb.status == 410, f"Expected 410 on mismatched lmt, got {rb.status}"
                assert rb.getheader("X-LowTube-Reinit") == "1"
                assert rb.getheader("Content-Length") == "0"
                assert bb == b""
            finally:
                cb.close()

        metrics["test4_403_lmt"] = {"same_lmt_status": 206, "diff_lmt_status": 410}
        print("[PASS] Test 4 403->lmt Recovery: matching lmt->206 exact bytes, mismatched lmt->410 Reinit")

        # ------------------------------------------------------------------
        # Test 5: Multi-Threaded SQLite WAL Contention Soak (8 workers, 4s)
        # ------------------------------------------------------------------
        server.ACCOUNT_INFO["enabled"] = True
        seed_items = [
            {"id": f"VSOK{i:07d}", "title": f"Soak {i}", "channel": "Lab", "thumb": "", "duration": "1:00", "is_live": False}
            for i in range(40)
        ]
        server.get_db().set_feed_cache("rec", seed_items, 60, fetched_at=time.time())

        wal_errors: list[str] = []
        wal_ops = [0]
        wal_lock = threading.Lock()
        stop_ts = time.monotonic() + 4.0

        def _wal_worker(wid: int) -> None:
            conn = http.client.HTTPConnection("127.0.0.1", lt_port, timeout=10)
            local_ops = 0
            try:
                idx = 0
                while time.monotonic() < stop_ts:
                    vid = f"VWAL{wid:02d}{idx % 12:05d}"
                    op = idx % 5
                    if op == 0:
                        body = json.dumps({
                            "id": vid, "position": float(idx % 90 + 10),
                            "duration": 120, "title": f"Title {vid}", "force": (idx % 4 == 0),
                        }).encode("utf-8")
                        conn.request("POST", "/api/progress", body=body, headers={"Content-Type": "application/json"})
                    elif op == 1:
                        conn.request("GET", "/api/history?limit=50")
                    elif op == 2:
                        body = json.dumps({"action": "toggle", "id": vid, "title": vid}).encode("utf-8")
                        conn.request("POST", "/api/watch_later", body=body, headers={"Content-Type": "application/json"})
                    elif op == 3:
                        conn.request("GET", "/api/progress/map")
                    else:
                        conn.request("GET", "/api/feed?type=rec&max=40")
                    resp = conn.getresponse()
                    raw = resp.read()
                    if resp.status >= 500 or resp.status != 200:
                        wal_errors.append(f"HTTP {resp.status}: {raw[:120]!r}")
                        break
                    local_ops += 1
                    idx += 1
            except Exception as exc:
                wal_errors.append(f"Worker {wid}: {exc!r}")
            finally:
                conn.close()
                with wal_lock:
                    wal_ops[0] += local_ops

        wal_threads = [threading.Thread(target=_wal_worker, args=(i,)) for i in range(8)]
        for t in wal_threads:
            t.start()
        for t in wal_threads:
            t.join(timeout=10.0)

        assert not wal_errors, f"Test 5 WAL soak errors: {wal_errors[:5]}"
        flushed = server.get_db().flush_progress()
        hist_rows = server.get_db().get_history(limit=300)
        assert len(hist_rows) > 0, "Expected flushed history rows after WAL soak"

        metrics["test5_wal_soak"] = {
            "workers": 8,
            "duration_s": 4.0,
            "total_ops": wal_ops[0],
            "history_rows": len(hist_rows),
            "final_flush": flushed,
            "errors_5xx": 0,
        }
        print(
            f"[PASS] Test 5 SQLite WAL Soak: 8 workers, {wal_ops[0]} HTTP ops in 4.0s, "
            f"0 5xx/lock errors, {len(hist_rows)} history rows"
        )
        return metrics
    finally:
        if lt_httpd is not None:
            lt_httpd.shutdown()
            lt_httpd.server_close()
        if upstream_httpd is not None:
            upstream_httpd.shutdown()
            upstream_httpd.server_close()
        server.close_db()
        server._close_all_ydl_lanes()
        server.DB_PATH = orig_db_path
        server.MANAGED_COOKIES_PATH = orig_cookies_path
        server.ACCOUNT_INFO.clear()
        server.ACCOUNT_INFO.update(orig_account_info)
        server._COOKIE_OPTS.clear()
        server._COOKIE_OPTS.update(orig_cookie_opts)
        server._REQUEST_SEM_TIMEOUT = orig_sem_timeout
        server._video_cache.evict_where(lambda _k, _v: True)
        server._clear_feed_mem_cache()
        with server._tv_lock:
            server._tv_devices.clear()
            server._playback_queue.clear()
        tmpdir_obj.cleanup()


if __name__ == "__main__":
    res = run_benchmark()
    print("BENCHMARK_SUMMARY_JSON:", json.dumps(res))
