"""Offline deterministic contract and invariant tests for LowTube_TV server.py."""

from __future__ import annotations

import hashlib
import http.client
import json
import os
import socket
import sqlite3
import sys
import tempfile
import threading
import time
import unittest
import xml.etree.ElementTree as ET
from http import HTTPStatus
from unittest import mock

_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

import server  # noqa: E402


# ---------------------------------------------------------------------------
# Helpers for synthetic EBML / WebM binary construction & server isolation
# ---------------------------------------------------------------------------
def _vint_size(val: int) -> bytes:
    """Encode an integer as a minimal 1..8-byte EBML VINT data size."""
    for n in range(1, 9):
        limit = (1 << (7 * n)) - 1
        if val < limit:
            encoded = val | (1 << (7 * n))
            return encoded.to_bytes(n, "big")
    raise ValueError("Value too large for EBML VINT")


def _ebml_elem(elem_id: int, payload: bytes, id_len: int | None = None) -> bytes:
    if id_len is None:
        id_len = max(1, (elem_id.bit_length() + 7) // 8)
    return elem_id.to_bytes(id_len, "big") + _vint_size(len(payload)) + payload


def _build_seek_entry(target_id: int, target_rel_pos: int) -> bytes:
    id_bytes = target_id.to_bytes(max(1, (target_id.bit_length() + 7) // 8), "big")
    pos_len = max(1, (target_rel_pos.bit_length() + 7) // 8)
    pos_bytes = target_rel_pos.to_bytes(pos_len, "big")
    return _ebml_elem(
        server._EBML_SEEK_ID,
        _ebml_elem(server._EBML_SEEK_ENTRY_ID, id_bytes, 2)
        + _ebml_elem(server._EBML_SEEK_POS_ID, pos_bytes, 2),
        2,
    )


def _build_ebml_header() -> bytes:
    # DocType "webm" inside EBML header
    return _ebml_elem(server._EBML_ID, _ebml_elem(0x4282, b"webm", 2), 4)


def _valid_netscape_cookies(extra_lines: list[str] | None = None) -> str:
    future = int(time.time()) + 86400 * 30
    lines = [
        "# Netscape HTTP Cookie File",
        f".youtube.com\tTRUE\t/\tTRUE\t{future}.75\tSAPISID\tsapi_val_1",
        f".youtube.com\tTRUE\t/\tTRUE\t{future + 10}.25\t__Secure-3PSID\tpsid_val_1",
        f".google.com\tTRUE\t/\tTRUE\t{future + 20}\tSID\tgoogle_sid_1",
    ]
    if extra_lines:
        lines.extend(extra_lines)
    return "\n".join(lines) + "\n"


class _IsolatedServerMixin:
    """Provide isolated temp DB, temp cookies path, and clean global state."""

    def _init_isolated_env(self) -> None:
        self._tmpdir = tempfile.TemporaryDirectory()
        self._orig_db_path = server.DB_PATH
        self._orig_cookies_path = server.MANAGED_COOKIES_PATH
        self._orig_account_info = dict(server.ACCOUNT_INFO)
        self._orig_cookie_opts = dict(server._COOKIE_OPTS)
        self._orig_earliest_expiry = server._cookie_earliest_expiry
        self._orig_auth_err = server._last_auth_error
        self._orig_auth_fails = server._auth_fail_count

        server.close_db()
        server._close_all_ydl_lanes()

        self.db_path = os.path.join(self._tmpdir.name, "test_lowtube.db")
        self.cookies_path = os.path.join(self._tmpdir.name, "cookies.txt")
        server.MANAGED_COOKIES_PATH = self.cookies_path
        server._set_account_none()
        server.init_db(self.db_path)

        server._video_cache.evict_where(lambda _k, _v: True)
        server._sponsorblock_cache.evict_where(lambda _k, _v: True)
        server._subs_cache.evict_where(lambda _k, _v: True)
        server._suggest_cache.evict_where(lambda _k, _v: True)
        server._clear_feed_mem_cache()
        server._MEDIA_PREFETCH_CACHE.clear()
        with server._suggest_lock:
            server._suggest_cooldown_until = 0.0
        with server._rss_state_lock:
            server._rss_fail_streak_channels.clear()
            server._rss_circuit_open_until = 0.0
            server._rss_polling = False
        with server._auth_status_lock:
            server._cookie_earliest_expiry = None
            server._last_auth_error = ""
            server._auth_fail_count = 0
        with server._tv_lock:
            server._tv_devices.clear()
            server._playback_queue.clear()

    def _cleanup_isolated_env(self) -> None:
        server.close_db()
        server._close_all_ydl_lanes()
        server.DB_PATH = self._orig_db_path
        server.MANAGED_COOKIES_PATH = self._orig_cookies_path
        server.ACCOUNT_INFO.clear()
        server.ACCOUNT_INFO.update(self._orig_account_info)
        server._COOKIE_OPTS.clear()
        server._COOKIE_OPTS.update(self._orig_cookie_opts)
        with server._auth_status_lock:
            server._cookie_earliest_expiry = self._orig_earliest_expiry
            server._last_auth_error = self._orig_auth_err
            server._auth_fail_count = self._orig_auth_fails
        server._video_cache.evict_where(lambda _k, _v: True)
        server._sponsorblock_cache.evict_where(lambda _k, _v: True)
        server._subs_cache.evict_where(lambda _k, _v: True)
        server._suggest_cache.evict_where(lambda _k, _v: True)
        server._clear_feed_mem_cache()
        server._MEDIA_PREFETCH_CACHE.clear()
        with server._tv_lock:
            server._tv_devices.clear()
            server._playback_queue.clear()
        self._tmpdir.cleanup()

    def _start_http_server(self) -> tuple[server._LowTubeServer, int]:
        httpd = server._LowTubeServer(("127.0.0.1", 0), server.LowTubeHandler)
        port = httpd.server_address[1]
        th = threading.Thread(target=httpd.serve_forever, daemon=True)
        th.start()
        return httpd, port


# ---------------------------------------------------------------------------
# 1. Cookie Firewall & Headless Cookie Lifecycle
# ---------------------------------------------------------------------------
class TestCookieFirewallAndLifecycle(unittest.TestCase, _IsolatedServerMixin):
    def setUp(self) -> None:
        self._init_isolated_env()
        self.httpd, self.port = self._start_http_server()

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self._cleanup_isolated_env()

    def _request(self, method: str, path: str, body: bytes | None = None, headers: dict | None = None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request(method, path, body=body, headers=headers or {})
            resp = conn.getresponse()
            raw = resp.read()
            return resp.status, dict(resp.getheaders()), raw
        finally:
            conn.close()

    def test_rejects_json_and_missing_required_cookies(self) -> None:
        st, _, raw = self._request(
            "POST",
            "/api/cookies",
            body=json.dumps([{"name": "SAPISID", "value": "x"}]).encode("utf-8"),
            headers={"Content-Type": "text/plain"},
        )
        self.assertEqual(st, 400)
        self.assertIn("JSON cookie exports", json.loads(raw)["error"])

        future = int(time.time()) + 3600
        no_sapisid = f"# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t{future}\tLOGIN_INFO\tabc\n"
        st2, _, raw2 = self._request("POST", "/api/cookies", body=no_sapisid.encode("utf-8"))
        self.assertEqual(st2, 400)
        self.assertIn("SAPISID", json.loads(raw2)["error"])

    def test_strips_non_google_domains_and_truncates_float_expiry(self) -> None:
        future = int(time.time()) + 86400 * 30
        raw_text = (
            "# Netscape HTTP Cookie File\n"
            f".youtube.com\tTRUE\t/\tTRUE\t{future}.75\tSAPISID\tsapi_val_1\n"
            f".youtube.com\tTRUE\t/\tTRUE\t{future + 10}.25\t__Secure-3PSID\tpsid_val_1\n"
            f".google.com\tTRUE\t/\tTRUE\t{future + 20}\tSID\tgoogle_sid_1\n"
            f".example.com\tTRUE\t/\tTRUE\t{future}\tTRACKER\tbad\n"
            f".facebook.com\tTRUE\t/\tTRUE\t{future}\tc_user\tbad2\n"
        )
        res = server._sanitize_and_validate_cookies(raw_text)
        sanitized = res["sanitized_text"]
        self.assertNotIn("example.com", sanitized)
        self.assertNotIn("facebook.com", sanitized)
        self.assertIn(f"\t{future}\tSAPISID\t", sanitized)
        self.assertNotIn(".75", sanitized)
        self.assertEqual(res["cookie_count"], 3)
        self.assertEqual(res["earliest_expiry"], future)

    def test_smoke_test_failure_preserves_existing_file_and_success_swaps(self) -> None:
        sentinel = "# existing valid cookies\n"
        with open(self.cookies_path, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(sentinel)

        payload = _valid_netscape_cookies().encode("utf-8")
        with mock.patch.object(server, "_smoke_test_cookies_file", side_effect=RuntimeError("boom")):
            st, _, raw = self._request("POST", "/api/cookies", body=payload)
        self.assertEqual(st, 422)
        self.assertFalse(json.loads(raw)["ok"])
        with open(self.cookies_path, "r", encoding="utf-8") as fh:
            self.assertEqual(fh.read(), sentinel)

        with mock.patch.object(server, "_smoke_test_cookies_file", return_value=None):
            st2, _, raw2 = self._request("POST", "/api/cookies", body=payload)
        self.assertEqual(st2, 200)
        body2 = json.loads(raw2)
        self.assertTrue(body2["ok"])
        self.assertEqual(body2["cookie_count"], 3)

        st3, _, raw3 = self._request("GET", "/api/auth/status")
        self.assertEqual(st3, 200)
        status_obj = json.loads(raw3)
        self.assertTrue(status_obj["enabled"])
        self.assertEqual(status_obj["source"], "cookies")
        self.assertEqual(status_obj["auth_fail_count"], 0)
        self.assertIsInstance(status_obj["earliest_expiry"], int)

        # Cookie firewall: guest lanes and /proxy never inherit cookiefile/cookiesfrombrowser
        fast_opts, _ = server._guest_fast_opts()
        js_opts, _ = server._guest_js_opts()
        for opts in (fast_opts, js_opts):
            self.assertNotIn("cookiefile", opts)
            self.assertNotIn("cookiesfrombrowser", opts)
        self.assertFalse(server.guest_fast_ydl._is_auth)
        self.assertFalse(server.guest_js_ydl._is_auth)
        self.assertIn("cookiefile", server._auth_opts()[0])

        # /proxy upstream request must carry ZERO Cookie headers
        tok = server.register_proxy_url("https://example.invalid/video.mp4", vid="V1234567890")
        captured_headers: dict[str, str] = {}

        class _FakeResp:
            status = 200
            headers = {"Content-Type": "video/mp4", "Content-Length": "3"}

            def stream(self, *_a, **_kw):
                yield b"abc"

            def release_conn(self):
                pass

        def _fake_pool_req(method, url, headers=None, **_kw):
            captured_headers.update(headers or {})
            return _FakeResp()

        with mock.patch.object(server, "_POOL") as fake_pool:
            fake_pool.request.side_effect = _fake_pool_req
            pst, _, praw = self._request("GET", f"/proxy?k={tok}")
        self.assertEqual(pst, 200)
        self.assertEqual(praw, b"abc")
        self.assertNotIn("Cookie", captured_headers)
        self.assertNotIn("cookie", {k.lower(): v for k, v in captured_headers.items()})


# ---------------------------------------------------------------------------
# 2. Stream Selection, Aspect Ratio, Audio & DASH MPD
# ---------------------------------------------------------------------------
class TestStreamSelectionAndDashMpd(unittest.TestCase):
    def setUp(self) -> None:
        server._video_cache.evict_where(lambda _k, _v: True)

    def _sample_formats(self) -> list[dict]:
        return [
            # 16:9 4K VP9 60fps
            {
                "format_id": "315", "ext": "webm", "vcodec": "vp09.00.51.08",
                "acodec": "none", "width": 3840, "height": 2160, "fps": 60,
                "tbr": 18000, "protocol": "https", "url": "https://cdn.invalid/315",
            },
            # 16:9 4K VP9 30fps
            {
                "format_id": "313", "ext": "webm", "vcodec": "vp09.00.50.08",
                "acodec": "none", "width": 3840, "height": 2160, "fps": 30,
                "tbr": 12000, "protocol": "https", "url": "https://cdn.invalid/313",
            },
            # 16:9 1080p H.264 60fps
            {
                "format_id": "299", "ext": "mp4", "vcodec": "avc1.64002a",
                "acodec": "none", "width": 1920, "height": 1080, "fps": 60,
                "tbr": 4500, "protocol": "https", "url": "https://cdn.invalid/299",
            },
            # 16:9 1080p H.264 30fps
            {
                "format_id": "137", "ext": "mp4", "vcodec": "avc1.640028",
                "acodec": "none", "width": 1920, "height": 1080, "fps": 30,
                "tbr": 3200, "protocol": "https", "url": "https://cdn.invalid/137",
            },
            # HDR10 VP9.2 (must be excluded)
            {
                "format_id": "337", "ext": "webm", "vcodec": "vp9.2",
                "acodec": "none", "width": 3840, "height": 2160, "fps": 60,
                "dynamic_range": "HDR10", "tbr": 25000, "protocol": "https",
                "url": "https://cdn.invalid/337",
            },
            # Audio: Opus higher bitrate vs MP4A AAC lower bitrate
            {
                "format_id": "251", "ext": "webm", "vcodec": "none",
                "acodec": "opus", "abr": 160, "language": "uk",
                "language_preference": 10, "format_note": "Ukrainian original",
                "protocol": "https", "url": "https://cdn.invalid/251",
            },
            {
                "format_id": "140", "ext": "m4a", "vcodec": "none",
                "acodec": "mp4a.40.2", "abr": 128, "language": "uk",
                "language_preference": 10, "format_note": "Ukrainian original",
                "protocol": "https", "url": "https://cdn.invalid/140",
            },
            # English AI auto-dub with higher bitrate (must NOT beat original by default)
            {
                "format_id": "140-d", "ext": "m4a", "vcodec": "none",
                "acodec": "mp4a.40.2", "abr": 256, "language": "en",
                "language_preference": -10, "format_note": "English (auto-dubbed)",
                "protocol": "https", "url": "https://cdn.invalid/140d",
            },
        ]

    def test_pick_streams_aspect_ratios_hdr_codecs_fps_and_audio(self) -> None:
        info = {"id": "V1111111111", "duration": 120, "formats": self._sample_formats()}

        # 16:9 4K VP9 and HDR exclusion
        v, a = server._pick_streams(info, codec="vp9")
        self.assertEqual(v["format_id"], "315")
        self.assertEqual(a["format_id"], "140")  # mp4a AAC preferred over WebM opus; UK orig over EN dub

        # max_fps=30 caps 60fps
        v30, _ = server._pick_streams(info, codec="vp9", max_fps=30)
        self.assertEqual(v30["format_id"], "313")

        # _qs_max_fps validation
        for bad in ("nan", "inf", "-inf", "0", "-5", "abc"):
            self.assertIsNone(server._qs_max_fps({"max_fps": [bad]}))
        self.assertEqual(server._qs_max_fps({"max_fps": ["30"]}), 30.0)

        # Explicit alang selects dubbed track
        _, a_en = server._pick_streams(info, codec="vp9", alang="en")
        self.assertEqual(a_en["format_id"], "140-d")

        # 21:9 4K (3840x1608) & 9:16 Short (1080x1920)
        uw_info = {
            "formats": [
                {
                    "format_id": "uw_vp9", "ext": "webm", "vcodec": "vp09.00.51.08",
                    "acodec": "none", "width": 3840, "height": 1608, "fps": 24,
                    "protocol": "https", "url": "https://cdn.invalid/uw_vp9",
                },
                {
                    "format_id": "uw_h264_too_wide", "ext": "mp4", "vcodec": "avc1.640028",
                    "acodec": "none", "width": 3840, "height": 1608, "fps": 24,
                    "protocol": "https", "url": "https://cdn.invalid/uw_h264",
                },
            ]
        }
        v_uw, _ = server._pick_streams(uw_info, codec="vp9")
        self.assertEqual(v_uw["format_id"], "uw_vp9")
        v_uw_h, _ = server._pick_streams(uw_info, codec="h264")
        self.assertIsNone(v_uw_h)
        self.assertEqual(server._available_qualities(uw_info, codec="vp9"), [1608])
        self.assertEqual(server._available_qualities(uw_info, codec="h264"), [])

        short_info = {
            "formats": [
                {
                    "format_id": "sh_vp9", "ext": "webm", "vcodec": "vp09.00.40.08",
                    "acodec": "none", "width": 1080, "height": 1920, "fps": 30,
                    "protocol": "https", "url": "https://cdn.invalid/sh_vp9",
                },
            ]
        }
        v_sh, _ = server._pick_streams(short_info, codec="vp9")
        self.assertEqual(v_sh["format_id"], "sh_vp9")
        v_sh_h, _ = server._pick_streams(short_info, codec="h264")
        self.assertIsNone(v_sh_h)

        # codec="h264" must NEVER fall back to VP9 on VP9-only format lists
        vp9_only = {"formats": [self._sample_formats()[0], self._sample_formats()[6]]}
        v_h264, _ = server._pick_streams(vp9_only, codec="h264")
        self.assertIsNone(v_h264)

    def test_webm_ebml_seekhead_cues_and_range_security(self) -> None:
        # 1) Head Cues inside first 8 KiB
        ebml_hdr = _build_ebml_header()
        info_el = _ebml_elem(server._EBML_INFO_ID, b"\x00" * 10, 4)
        tracks_el = _ebml_elem(server._EBML_TRACKS_ID, b"\x00" * 16, 4)
        cues_el = _ebml_elem(server._EBML_CUES_ID, b"\xaa" * 24, 4)
        cluster_el = _ebml_elem(server._EBML_CLUSTER_ID, b"\xbb" * 32, 4)
        seg_payload = info_el + tracks_el + cues_el + cluster_el
        webm_head = ebml_hdr + _ebml_elem(server._EBML_SEGMENT_ID, seg_payload, 4)

        with mock.patch.object(server, "_fetch_range_bytes", return_value=webm_head[:8192]):
            res_head = server._probe_webm_init_and_cues("https://cdn.invalid/head.webm")
        self.assertIsNotNone(res_head)
        init_r, idx_r = res_head
        self.assertEqual(init_r[0], 0)
        self.assertEqual(webm_head[idx_r[0] : idx_r[1] + 1], cues_el)

        # 2) Tail Cues via primary SeekHead
        cues_tail_payload = _ebml_elem(server._EBML_CUES_ID, b"\xcc" * 20, 4)
        sh_placeholder = _ebml_elem(server._EBML_SEEKHEAD_ID, _build_seek_entry(server._EBML_CUES_ID, 20000), 4)
        seg_body_head = sh_placeholder + info_el + tracks_el + cluster_el
        seg_hdr = server._EBML_SEGMENT_ID.to_bytes(4, "big") + _vint_size(20000 + len(cues_tail_payload))
        seg_data_off = len(ebml_hdr) + len(seg_hdr)
        # Recompute with exact rel pos 20000
        tail_abs = seg_data_off + 20000
        head_chunk = ebml_hdr + seg_hdr + seg_body_head

        def _fake_range_tail(_url, start, end):
            if start == 0:
                return head_chunk
            if start == tail_abs:
                return cues_tail_payload
            return b""

        with mock.patch.object(server, "_fetch_range_bytes", side_effect=_fake_range_tail):
            res_tail = server._probe_webm_init_and_cues("https://cdn.invalid/tail.webm")
        self.assertEqual(res_tail, ((0, len(head_chunk) - len(cluster_el) - 1), (tail_abs, tail_abs + len(cues_tail_payload) - 1)))

        # 3) Chained secondary SeekHead -> Cues
        sh2_rel = 15000
        cues2_rel = 25000
        sh2_el = _ebml_elem(server._EBML_SEEKHEAD_ID, _build_seek_entry(server._EBML_CUES_ID, cues2_rel), 4)
        sh1_el = _ebml_elem(server._EBML_SEEKHEAD_ID, _build_seek_entry(server._EBML_SEEKHEAD_ID, sh2_rel), 4)
        cues2_el = _ebml_elem(server._EBML_CUES_ID, b"\xdd" * 18, 4)
        seg2_hdr = server._EBML_SEGMENT_ID.to_bytes(4, "big") + _vint_size(cues2_rel + len(cues2_el))
        seg2_data_off = len(ebml_hdr) + len(seg2_hdr)
        head2 = ebml_hdr + seg2_hdr + sh1_el + info_el + tracks_el + cluster_el

        def _fake_range_chained(_url, start, end):
            if start == 0:
                return head2
            if start == seg2_data_off + sh2_rel:
                return sh2_el
            if start == seg2_data_off + cues2_rel:
                return cues2_el
            return b""

        with mock.patch.object(server, "_fetch_range_bytes", side_effect=_fake_range_chained):
            res_chain = server._probe_webm_init_and_cues("https://cdn.invalid/chain.webm")
        self.assertEqual(
            res_chain,
            ((0, len(head2) - len(cluster_el) - 1), (seg2_data_off + cues2_rel, seg2_data_off + cues2_rel + len(cues2_el) - 1)),
        )

        # bool rejected in _extract_fmt_dash_ranges
        self.assertIsNone(
            server._extract_fmt_dash_ranges({
                "initRange": {"start": False, "end": True},
                "indexRange": {"start": 10, "end": 20},
            })
        )

        # _fetch_range_bytes rejects file:// and ftp:// and caps oversized 200 streams
        self.assertEqual(server._fetch_range_bytes("file:///etc/passwd", 0, 100), b"")
        self.assertEqual(server._fetch_range_bytes("ftp://example.com/v.webm", 0, 100), b"")

        oversized = b"Z" * (server._MAX_RANGE_PROBE_BYTES + 4096)

        class _Big200Resp:
            status = 200

            def __init__(self) -> None:
                self._pos = 0
                self.closed = False

            def read(self, n, decode_content=False):
                chunk = oversized[self._pos : self._pos + n]
                self._pos += len(chunk)
                return chunk

            def close(self):
                self.closed = True

            def release_conn(self):
                pass

        with mock.patch.object(server, "_POOL") as fake_pool:
            fake_pool.request.return_value = _Big200Resp()
            got = server._fetch_range_bytes("https://cdn.invalid/big.webm", 0, server._MAX_RANGE_PROBE_BYTES + 1024)
        self.assertEqual(len(got), server._MAX_RANGE_PROBE_BYTES)

    def test_build_mpd_and_framerate(self) -> None:
        self.assertEqual(server._format_dash_framerate(29.97), "30000/1001")
        self.assertEqual(server._format_dash_framerate(23.976), "24000/1001")
        self.assertEqual(server._format_dash_framerate(59.94), "60000/1001")
        self.assertEqual(server._format_dash_framerate(30), "30")
        self.assertEqual(server._format_dash_framerate(60.0), "60")

        mock_info = {
            "id": "VMPD0000001",
            "duration": 100,
            "formats": [
                {
                    "format_id": "315", "ext": "webm", "vcodec": "vp09.00.51.08",
                    "acodec": "none", "width": 3840.0, "height": 2160.0, "fps": 29.97,
                    "tbr": 15000, "protocol": "https", "url": "https://cdn.invalid/v.webm",
                    "initRange": {"start": "0", "end": "299"},
                    "indexRange": {"start": "300", "end": "799"},
                },
                {
                    "format_id": "140", "ext": "m4a", "vcodec": "none",
                    "acodec": "mp4a.40.2", "abr": 128, "tbr": 128, "language": "uk",
                    "language_preference": 10, "protocol": "https",
                    "url": "https://cdn.invalid/a.m4a",
                },
            ],
        }
        with mock.patch.object(server, "fetch_video_info", return_value=mock_info), \
             mock.patch.object(server, "_get_mp4_init_and_index", return_value=(599, 600, 900)):
            mpd_xml = server.build_mpd(
                "VMPD0000001", codec="vp9", host="127.0.0.1:8080", simple_vp9=True
            )

        root = ET.fromstring(mpd_xml)
        ns = {"d": "urn:mpeg:dash:schema:mpd:2011"}
        asets = root.findall("d:Period/d:AdaptationSet", ns)
        self.assertEqual(len(asets), 2)
        mimes = {a.attrib["mimeType"]: a for a in asets}
        self.assertIn("video/webm", mimes)
        self.assertIn("audio/mp4", mimes)

        va = mimes["video/webm"]
        self.assertEqual(va.attrib["codecs"], "vp9")
        self.assertEqual(va.attrib["width"], "3840")
        self.assertEqual(va.attrib["height"], "2160")
        self.assertEqual(va.attrib["frameRate"], "30000/1001")
        vsb = va.find("d:Representation/d:SegmentBase", ns)
        self.assertEqual(vsb.attrib["indexRange"], "300-799")
        self.assertEqual(vsb.attrib["indexRangeExact"], "true")
        self.assertEqual(vsb.find("d:Initialization", ns).attrib["range"], "0-299")

        aa = mimes["audio/mp4"]
        asb = aa.find("d:Representation/d:SegmentBase", ns)
        self.assertEqual(asb.attrib["indexRange"], "600-899")
        self.assertEqual(asb.find("d:Initialization", ns).attrib["range"], "0-599")


# ---------------------------------------------------------------------------
# 3. Subtitles, SponsorBlock & Google Suggest
# ---------------------------------------------------------------------------
class TestSubtitlesSponsorBlockSuggest(unittest.TestCase):
    def setUp(self) -> None:
        server._video_cache.evict_where(lambda _k, _v: True)
        server._subs_cache.evict_where(lambda _k, _v: True)
        server._sponsorblock_cache.evict_where(lambda _k, _v: True)
        server._suggest_cache.evict_where(lambda _k, _v: True)
        with server._suggest_lock:
            server._suggest_cooldown_until = 0.0

    def test_extract_subtitle_tracks_drops_tlang(self) -> None:
        info = {
            "subtitles": {
                "en": [{"ext": "json3", "url": "https://www.youtube.com/api/timedtext?v=X&lang=en", "name": "English"}],
                "live_chat": [{"ext": "json", "url": "https://www.youtube.com/api/live_chat"}],
            },
            "automatic_captions": {
                "uk-orig": [{"ext": "vtt", "url": "https://www.youtube.com/api/timedtext?v=X&lang=uk&xosf=1", "name": "Ukrainian"}],
                "fr": [{"ext": "vtt", "url": "https://www.youtube.com/api/timedtext?v=X&lang=uk&tlang=fr", "name": "French"}],
                "de": [{"ext": "vtt", "url": "https://www.youtube.com/api/timedtext?v=X&lang=uk&tlang=de", "name": "German"}],
            },
        }
        meta, url_map = server._extract_subtitle_tracks(info)
        langs = {(m["lang"], m["auto"]) for m in meta}
        self.assertEqual(langs, {("en", False), ("uk-orig", True)})
        self.assertNotIn(("fr", True), url_map)
        self.assertNotIn(("de", True), url_map)

    def test_fetch_subtitles_xosf_429_no_vtt_retry_and_gtx_fallback(self) -> None:
        base_url = "https://www.youtube.com/api/timedtext?v=VSUB0000001&lang=en&xosf=1"
        built = server._build_subtitle_url(base_url, fmt="json3", lang="en")
        self.assertNotIn("xosf=", built)
        self.assertIn("fmt=json3", built)

        # Base fetch 429 must NOT retry fmt=vtt
        calls: list[str] = []

        def _base_429(url, **_kw):
            calls.append(url)
            return 429, b""

        with mock.patch.object(server, "_lookup_subtitle_url", return_value=base_url), \
             mock.patch.object(server, "_http_get_bytes", side_effect=_base_429):
            st, body = server.fetch_subtitles("VSUB0000001", "en")
        self.assertEqual(st, 429)
        self.assertEqual(len(calls), 1)

        # tlang 429 falls back to base cues + gtx batch translation preserving timestamps
        json3_orig = json.dumps({
            "events": [
                {"tStartMs": 0, "dDurationMs": 2000, "segs": [{"utf8": "Hello"}]},
                {"tStartMs": 2500, "dDurationMs": 2000, "segs": [{"utf8": "World"}]},
            ]
        }).encode("utf-8")
        gtx_ok = json.dumps([[["[[[0]]]\nПривіт\n[[[1]]]\nСвіт", "src"]]]).encode("utf-8")

        def _tlang_429_gtx_ok(url, **_kw):
            if "tlang=uk" in url:
                return 429, b""
            if "translate.googleapis.com" in url:
                return 200, gtx_ok
            return 200, json3_orig

        with mock.patch.object(server, "_lookup_subtitle_url", return_value=base_url), \
             mock.patch.object(server, "_http_get_bytes", side_effect=_tlang_429_gtx_ok):
            st2, body2 = server.fetch_subtitles("VSUB0000001", "en", tlang="uk")
        self.assertEqual(st2, 200)
        self.assertEqual(body2["translated_via"], "gtx")
        self.assertEqual(body2["cues"], [[0, 2000, "Привіт"], [2500, 4500, "Світ"]])

        # If gtx also fails -> fallback_original=True with original cues
        server._subs_cache.evict_where(lambda _k, _v: True)

        def _tlang_429_gtx_fail(url, **_kw):
            if "tlang=de" in url or "translate.googleapis.com" in url:
                return 429, b""
            return 200, json3_orig

        with mock.patch.object(server, "_lookup_subtitle_url", return_value=base_url), \
             mock.patch.object(server, "_http_get_bytes", side_effect=_tlang_429_gtx_fail):
            st3, body3 = server.fetch_subtitles("VSUB0000001", "en", tlang="de")
        self.assertEqual(st3, 200)
        self.assertTrue(body3.get("fallback_original"))
        self.assertEqual(body3["cues"], [[0, 2000, "Hello"], [2500, 4500, "World"]])

    def test_vtt_rolling_dedup_and_overlap_clamp(self) -> None:
        vtt = (
            "WEBVTT\n\n"
            "00:00:01.000 --> 00:00:03.000\n"
            "<c>First line</c>\n\n"
            "00:00:02.500 --> 00:00:05.000\n"
            "First line second part\n\n"
            "00:00:04.000 --> 00:00:06.000\n"
            "First line second part\n"
        )
        cues = server._parse_vtt_subtitles(vtt)
        self.assertEqual(cues[0][2], "First line")
        self.assertEqual(cues[1][2], "second part")
        self.assertLessEqual(cues[0][1], cues[1][0])

    def test_sponsorblock_hash_merge_poi_and_negative_cache(self) -> None:
        vid = "VSBTEST0001"
        expected_prefix = hashlib.sha256(vid.encode("utf-8")).hexdigest()[:4]
        seen_urls: list[str] = []

        sb_payload = json.dumps([
            {
                "videoID": vid,
                "segments": [
                    {"segment": [10.0, 20.0], "category": "sponsor", "actionType": "skip", "UUID": "u1"},
                    {"segment": [20.4, 30.0], "category": "sponsor", "actionType": "skip", "UUID": "u2"},
                    {"segment": [45.0, 45.0], "category": "poi_highlight", "actionType": "poi", "UUID": "p1"},
                ],
            }
        ]).encode("utf-8")

        def _sb_ok(url, **_kw):
            seen_urls.append(url)
            return 200, sb_payload

        with mock.patch.object(server, "_http_get_bytes", side_effect=_sb_ok):
            segs = server.fetch_sponsorblock(vid)
        self.assertIn(f"/skipSegments/{expected_prefix}", seen_urls[0])
        self.assertEqual(len(segs), 2)
        self.assertEqual((segs[0]["start"], segs[0]["end"]), (10.0, 30.0))
        self.assertEqual(segs[1]["actionType"], "poi")

        # 404 negative cache
        vid404 = "VSB40400001"
        calls_404 = 0

        def _sb_404(_url, **_kw):
            nonlocal calls_404
            calls_404 += 1
            return 404, b""

        with mock.patch.object(server, "_http_get_bytes", side_effect=_sb_404):
            self.assertEqual(server.fetch_sponsorblock(vid404), [])
            self.assertEqual(server.fetch_sponsorblock(vid404), [])
        self.assertEqual(calls_404, 1)

    def test_suggest_parsing_and_429_cooldown(self) -> None:
        with mock.patch.object(
            server,
            "_http_get_bytes",
            return_value=(200, json.dumps(["4k", ["4k hdr", "4k nature"]]).encode("utf-8")),
        ):
            res = server.fetch_suggest("4k")
        self.assertEqual(res["suggestions"], ["4k hdr", "4k nature"])

        suggest_calls = 0

        def _sg_429(_url, **_kw):
            nonlocal suggest_calls
            suggest_calls += 1
            return 429, b""

        with mock.patch.object(server, "_http_get_bytes", side_effect=_sg_429):
            r1 = server.fetch_suggest("query_a")
            r2 = server.fetch_suggest("query_b")
        self.assertEqual(r1["suggestions"], [])
        self.assertEqual(r2["suggestions"], [])
        self.assertEqual(suggest_calls, 1)


# ---------------------------------------------------------------------------
# 4. SQLite WAL, SWR Feeds & RSS
# ---------------------------------------------------------------------------
class TestSqliteWalSwrAndRss(unittest.TestCase, _IsolatedServerMixin):
    def setUp(self) -> None:
        self._init_isolated_env()
        self.httpd, self.port = self._start_http_server()

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self._cleanup_isolated_env()

    def _req(self, method: str, path: str, body: bytes | None = None, headers: dict | None = None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request(method, path, body=body, headers=headers or {})
            resp = conn.getresponse()
            return resp.status, dict(resp.getheaders()), resp.read()
        finally:
            conn.close()

    def test_sqlite_wal_pragmas_progress_history_and_watch_later(self) -> None:
        db = server.get_db()
        with db._lock:
            jm = db._conn.execute("PRAGMA journal_mode").fetchone()[0]
            mm = db._conn.execute("PRAGMA mmap_size").fetchone()[0]
            sy = db._conn.execute("PRAGMA synchronous").fetchone()[0]
        self.assertEqual(str(jm).lower(), "wal")
        self.assertEqual(int(mm), 0)
        self.assertEqual(int(sy), 1)  # NORMAL

        # Unflushed RAM progress visible via merged history, not on raw disk until force=true
        st, _, _ = self._req(
            "POST",
            "/api/progress",
            body=json.dumps({"id": "VHIST000001", "position": 42.0, "duration": 100, "title": "Test", "force": False}).encode(),
            headers={"Content-Type": "application/json"},
        )
        self.assertEqual(st, 200)
        disk_conn = sqlite3.connect(self.db_path)
        try:
            cnt = disk_conn.execute("SELECT COUNT(*) FROM history").fetchone()[0]
            self.assertEqual(cnt, 0)
        finally:
            disk_conn.close()

        self.assertEqual(db.get_resume_sec("VHIST000001"), 42.0)

        st_f, _, _ = self._req(
            "POST",
            "/api/progress",
            body=json.dumps({"id": "VHIST000001", "position": 45.0, "duration": 100, "force": True}).encode(),
            headers={"Content-Type": "application/json"},
        )
        self.assertEqual(st_f, 200)
        disk_conn = sqlite3.connect(self.db_path)
        try:
            pos = disk_conn.execute("SELECT position_sec FROM history WHERE video_id='VHIST000001'").fetchone()[0]
            self.assertEqual(pos, 45.0)
        finally:
            disk_conn.close()

        # Resume thresholds: <5s -> 0, >95% -> 0
        db.record_progress("VHIST_LOW01", 4.5, duration=100, force=True)
        db.record_progress("VHIST_END01", 96.0, duration=100, force=True)
        self.assertEqual(db.get_resume_sec("VHIST_LOW01"), 0.0)
        self.assertEqual(db.get_resume_sec("VHIST_END01"), 0.0)

        # History remove / clear
        self._req("POST", "/api/history/remove", body=json.dumps({"id": "VHIST_LOW01"}).encode())
        ids = {it["id"] for it in db.get_history()}
        self.assertNotIn("VHIST_LOW01", ids)
        self._req("POST", "/api/history/clear", body=b"{}")
        self.assertEqual(db.get_history(), [])

        # Watch Later toggle
        st_w1, _, raw_w1 = self._req("POST", "/api/watch_later", body=json.dumps({"action": "toggle", "id": "VWL00000001", "title": "WL"}).encode())
        self.assertEqual(st_w1, 200)
        self.assertTrue(json.loads(raw_w1)["in_watch_later"])
        st_w2, _, raw_w2 = self._req("POST", "/api/watch_later", body=json.dumps({"action": "toggle", "id": "VWL00000001"}).encode())
        self.assertEqual(st_w2, 200)
        self.assertFalse(json.loads(raw_w2)["in_watch_later"])

    def test_swr_feed_cache_and_singleflight_bg_refresh(self) -> None:
        server.ACCOUNT_INFO["enabled"] = True
        stale_items = [{"id": f"VOLD{i:07d}", "title": f"Old {i}", "channel": "Ch", "thumb": "", "duration": "1:00", "is_live": False} for i in range(60)]
        fresh_items = [{"id": f"VNEW{i:07d}", "title": f"New {i}", "channel": "Ch", "thumb": "", "duration": "2:00", "is_live": False} for i in range(60)]
        server.get_db().set_feed_cache("rec", stale_items, 60, fetched_at=time.time() - 5000.0)

        refresh_done = threading.Event()
        sync_calls = 0

        def _fake_sync(feed_type, max_items):
            nonlocal sync_calls
            sync_calls += 1
            time.sleep(0.05)
            server.get_db().set_feed_cache(feed_type, fresh_items, max_items, fetched_at=time.time())
            with server._feed_cache_lock:
                server._feed_mem_cache[feed_type] = (time.time(), max_items, fresh_items)
            refresh_done.set()
            return fresh_items

        with mock.patch.object(server, "_sync_fetch_feed", side_effect=_fake_sync):
            r1 = server.fetch_feed("rec")
            r2 = server.fetch_feed("rec")
            self.assertTrue(r1["stale"])
            self.assertTrue(r1["refreshing"])
            self.assertEqual(r1["items"][0]["id"], "VOLD0000000")
            self.assertEqual(r2["items"][0]["id"], "VOLD0000000")
            self.assertTrue(refresh_done.wait(timeout=3.0))

        self.assertEqual(sync_calls, 1)
        r3 = server.fetch_feed("rec")
        self.assertFalse(r3["stale"])
        self.assertEqual(r3["items"][0]["id"], "VNEW0000000")

    def test_rss_import_atom_shorts_filter_uulf_fallback_304_and_circuit(self) -> None:
        cid1 = "UC1111111111111111111111"
        cid2 = "UC2222222222222222222222"
        cid3 = "UC3333333333333333333333"

        # XXE / DOCTYPE rejected with 400
        bad_xml = '<!DOCTYPE foo [<!ENTITY xxe "bar">]><opml><body><outline xmlUrl="https://www.youtube.com/feeds/videos.xml?channel_id=' + cid1 + '"/></body></opml>'
        st_bad, _, _ = self._req("POST", "/api/rss/import", body=bad_xml.encode("utf-8"))
        self.assertEqual(st_bad, 400)

        # OPML + localized non-English Takeout CSV + idempotency
        opml = f'<opml version="1.1"><body><outline text="Chan One" title="Chan One" xmlUrl="https://www.youtube.com/feeds/videos.xml?channel_id={cid1}"/></body></opml>'
        with mock.patch.object(server, "_trigger_rss_bg_poll", return_value=False):
            st1, _, raw1 = self._req("POST", "/api/rss/import", body=opml.encode("utf-8"))
            st2, _, raw2 = self._req("POST", "/api/rss/import", body=opml.encode("utf-8"))
        self.assertEqual(st1, 200)
        self.assertEqual(json.loads(raw1)["added"], 1)
        self.assertEqual(st2, 200)
        self.assertEqual(json.loads(raw2)["added"], 0)

        csv_localized = (
            "Ідентифікатор каналу,URL-адреса каналу,Назва каналу\n"
            f"{cid2},https://www.youtube.com/channel/{cid2},Другий канал\n"
        )
        parsed_csv = server._parse_subscriptions_import(csv_localized)
        self.assertEqual(parsed_csv["channels"], [(cid2, "Другий канал")])

        # Atom Shorts filter (/shorts/ and #shorts)
        atom_xml = f"""<?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom" xmlns:yt="http://www.youtube.com/xml/schemas/2015">
          <title>Chan One</title>
          <entry>
            <yt:videoId>VREG0000001</yt:videoId>
            <title>Regular Video</title>
            <link rel="alternate" href="https://www.youtube.com/watch?v=VREG0000001"/>
            <published>2026-10-01T12:00:00+00:00</published>
          </entry>
          <entry>
            <yt:videoId>VSHRT000001</yt:videoId>
            <title>Vertical Clip</title>
            <link rel="alternate" href="https://www.youtube.com/shorts/VSHRT000001"/>
            <published>2026-10-01T13:00:00+00:00</published>
          </entry>
          <entry>
            <yt:videoId>VSHRT000002</yt:videoId>
            <title>Cool trick #Shorts</title>
            <link rel="alternate" href="https://www.youtube.com/watch?v=VSHRT000002"/>
            <published>2026-10-01T14:00:00+00:00</published>
          </entry>
        </feed>""".encode("utf-8")

        # UULF -> UC 404 fallback sets use_uulf=0
        seen_urls: list[str] = []

        def _uulf_404_then_uc(url, headers=None, **_kw):
            seen_urls.append(url)
            if "playlist_id=UULF" in url:
                return 404, {}, b""
            return 200, {"etag": '"e1"', "last-modified": "Mon, 01 Oct 2026 00:00:00 GMT"}, atom_xml

        ch1 = server.get_db().rss_get_channel(cid1)
        with mock.patch.object(server, "_http_get", side_effect=_uulf_404_then_uc):
            res_fetch = server._fetch_single_rss_channel(ch1)
        self.assertEqual(res_fetch["videos"], 1)
        self.assertTrue(any("playlist_id=UULF" in u for u in seen_urls))
        self.assertTrue(any(f"channel_id={cid1}" in u for u in seen_urls))
        ch1_after = server.get_db().rss_get_channel(cid1)
        self.assertEqual(ch1_after["use_uulf"], 0)
        self.assertEqual([v["id"] for v in server.get_db().rss_get_feed()], ["VREG0000001"])

        # 304 Not Modified preserves existing videos
        with mock.patch.object(server, "_http_get", return_value=(304, {"etag": '"e1"'}, b"")):
            res_304 = server._fetch_single_rss_channel(ch1_after)
        self.assertEqual(res_304["status"], 304)
        self.assertEqual([v["id"] for v in server.get_db().rss_get_feed()], ["VREG0000001"])

        # Global circuit breaker opens after 3 distinct channel 404/500s without deleting channels
        server.get_db().rss_add_channels([(cid2, "Ch2"), (cid3, "Ch3")])
        for cid_fail in (cid1, cid2, cid3):
            ch_row = server.get_db().rss_get_channel(cid_fail)
            with mock.patch.object(server, "_http_get", return_value=(500, {}, b"")):
                server._fetch_single_rss_channel(ch_row)
        c_open, retry_s = server._rss_circuit_status()
        self.assertTrue(c_open)
        self.assertGreater(retry_s, 0)
        self.assertEqual(server.get_db().rss_channel_count(), 3)


# ---------------------------------------------------------------------------
# 5. HTTP Framing, Legacy UA Routing & Proxy Recovery
# ---------------------------------------------------------------------------
class TestHttpFramingRoutingAndRecovery(unittest.TestCase, _IsolatedServerMixin):
    def setUp(self) -> None:
        self._init_isolated_env()
        self.httpd, self.port = self._start_http_server()

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self._cleanup_isolated_env()

    def test_resolve_dash_js_and_head_content_length(self) -> None:
        static_root = os.path.realpath(server._STATIC_DIR)

        class _FakeHandler:
            def __init__(self, ua: str) -> None:
                self.headers = {"User-Agent": ua}

            _resolve_dash_js = server.LowTubeHandler._resolve_dash_js

        for leg_ua in (
            "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4) AppleWebKit/538.1 (KHTML, like Gecko) TV Safari/538.1",
            "Mozilla/5.0 (X11; Linux) AppleWebKit/537.36 Chrome/47.0.2526.69 Safari/537.36",
            "Mozilla/5.0 (X11; Linux) AppleWebKit/537.36 Chrome/89.0.4389.82 Safari/537.36",
        ):
            chosen = _FakeHandler(leg_ua)._resolve_dash_js(static_root)
            self.assertTrue(chosen.endswith("dash.legacy.min.js"), leg_ua)

        for mod_ua in (
            "Mozilla/5.0 (X11; Linux) AppleWebKit/537.36 Chrome/90.0.4430.93 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36",
        ):
            chosen = _FakeHandler(mod_ua)._resolve_dash_js(static_root)
            self.assertTrue(chosen.endswith("dash.modern.min.js"), mod_ua)

        # HEAD /static/dash.js over HTTP/1.1
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request("HEAD", "/static/dash.js", headers={"User-Agent": "Tizen 2.4 AppleWebKit/538.1"})
            r_leg = conn.getresponse()
            r_leg.read()
            cl_leg = int(r_leg.getheader("Content-Length") or "0")

            conn.request("HEAD", "/static/dash.js", headers={"User-Agent": "Chrome/120.0.0.0"})
            r_mod = conn.getresponse()
            r_mod.read()
            cl_mod = int(r_mod.getheader("Content-Length") or "0")
        finally:
            conn.close()

        self.assertGreater(cl_leg, 0)
        self.assertGreater(cl_mod, 0)
        self.assertNotEqual(cl_leg, cl_mod)

    def test_413_closes_connection_on_cookies_and_rss_import(self) -> None:
        for path, limit in (
            ("/api/cookies", server._MAX_COOKIES_UPLOAD_BYTES),
            ("/api/rss/import", server._MAX_IMPORT_BYTES),
        ):
            sock = socket.create_connection(("127.0.0.1", self.port), timeout=5)
            try:
                req = (
                    f"POST {path} HTTP/1.1\r\n"
                    f"Host: 127.0.0.1:{self.port}\r\n"
                    f"Content-Length: {limit + 1}\r\n"
                    "\r\n"
                ).encode("ascii")
                sock.sendall(req)
                buf = b""
                while b"\r\n\r\n" not in buf:
                    chunk = sock.recv(4096)
                    if not chunk:
                        break
                    buf += chunk
                hdr_block = buf.split(b"\r\n\r\n", 1)[0].decode("latin-1")
                self.assertIn("413", hdr_block.splitlines()[0])
                self.assertIn("connection: close", hdr_block.lower())
            finally:
                sock.close()

    def test_recover_proxy_url_ok_reinit_and_retry(self) -> None:
        class _DummyHandler:
            _recover_proxy_url = server.LowTubeHandler._recover_proxy_url

        h = _DummyHandler()
        old_url = "https://cdn.invalid/videoplayback?itag=315&lmt=1000&expire=9999999999"
        tok = server.register_proxy_url(old_url, vid="VREC0000001", itag="315", codec="vp9", format_id="315")

        # 1) Matching lmt -> ok + token updated
        new_same_lmt = "https://cdn2.invalid/videoplayback?itag=315&lmt=1000&expire=9999999999"
        with mock.patch.object(server, "fetch_video_info", return_value={"formats": [{"format_id": "315", "url": new_same_lmt}]}):
            u1, st1 = h._recover_proxy_url(tok, old_url)
        self.assertEqual((u1, st1), (new_same_lmt, "ok"))
        self.assertEqual(server.resolve_proxy_token(tok), new_same_lmt)

        # 2) Changed lmt -> reinit
        new_diff_lmt = "https://cdn2.invalid/videoplayback?itag=315&lmt=2000&expire=9999999999"
        with mock.patch.object(server, "fetch_video_info", return_value={"formats": [{"format_id": "315", "url": new_diff_lmt}]}):
            u2, st2 = h._recover_proxy_url(tok, new_same_lmt)
        self.assertEqual((u2, st2), (None, "reinit"))

        # 3) Extraction error -> retry
        with mock.patch.object(server, "fetch_video_info", side_effect=RuntimeError("yt-dlp timeout")):
            u3, st3 = h._recover_proxy_url(tok, new_same_lmt)
        self.assertEqual((u3, st3), (None, "retry"))

    def test_ssrf_and_url_boundary_guards(self) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            # 1) /hls_proxy rejects unsigned, non-http, localhost, LAN IP, and non-YT hosts
            for bad_url in (
                "http://127.0.0.1:8080/api/ping",
                "http://192.168.1.10/secret",
                "https://evil.example.com/playlist.m3u8",
                "file:///etc/passwd",
            ):
                u_b64 = server._b64u_enc(bad_url)
                # Unsigned
                conn.request("GET", f"/hls_proxy?u={u_b64}")
                r_u = conn.getresponse()
                r_u.read()
                self.assertIn(r_u.status, (400, 403), bad_url)
                # Even if someone forged/obtained a signature for disallowed host, host allowlist blocks it
                sig = server._hls_sig(bad_url)
                conn.request("GET", f"/hls_proxy?u={u_b64}&s={sig}")
                r_s = conn.getresponse()
                r_s.read()
                self.assertIn(r_s.status, (400, 403), bad_url)

            # Signed googlevideo.com URL is rejected if missing signature, accepted if signed
            gv_url = "https://manifest.googlevideo.com/api/manifest/hls_variant/index.m3u8"
            gv_b64 = server._b64u_enc(gv_url)
            conn.request("GET", f"/hls_proxy?u={gv_b64}")
            r_nosig = conn.getresponse()
            r_nosig.read()
            self.assertEqual(r_nosig.status, 403)

            class _FakeHlsResp:
                def __init__(self, status: int, headers: dict, body: bytes = b"") -> None:
                    self.status = status
                    self.headers = headers
                    self.data = body

                def stream(self, *_a, **_kw):
                    if self.data:
                        yield self.data

                def close(self) -> None:
                    pass

                def release_conn(self) -> None:
                    pass

            # 302 redirect to localhost must be blocked with 403
            gv_sig = server._hls_sig(gv_url)
            with mock.patch.object(server, "_POOL") as fake_pool:
                fake_pool.request.return_value = _FakeHlsResp(
                    302, {"Location": "http://127.0.0.1:8080/api/ping"}
                )
                conn.request("GET", f"/hls_proxy?u={gv_b64}&s={gv_sig}")
                r_redir = conn.getresponse()
                r_redir.read()
                self.assertEqual(r_redir.status, 403)

            # Signed googlevideo.com returning 200 m3u8 rewrites segments with signed /hls_proxy
            m3u8_body = b"#EXTM3U\n#EXTINF:5.0,\nhttps://rr1---sn.googlevideo.com/seg1.ts\nhttp://127.0.0.1/evil.ts\n"
            with mock.patch.object(server, "_POOL") as fake_pool:
                fake_pool.request.return_value = _FakeHlsResp(
                    200, {"Content-Type": "application/vnd.apple.mpegurl"}, m3u8_body
                )
                conn.request("GET", f"/hls_proxy?u={gv_b64}&s={gv_sig}")
                r_ok = conn.getresponse()
                body_ok = r_ok.read().decode("utf-8")
                self.assertEqual(r_ok.status, 200)
                self.assertIn("/hls_proxy?u=", body_ok)
                self.assertIn("&s=", body_ok)
                self.assertNotIn("127.0.0.1", body_ok)
        finally:
            conn.close()

        # 2) _resolve_channel_id rejects LAN/localhost/non-YT hosts and non-YT redirects
        for bad_ch in (
            "http://127.0.0.1:8080/@test",
            "http://192.168.1.1/channel",
            "file:///etc/passwd",
            "https://youtube.com.evil.com/@test",
            "https://www.youtube.com:8443/@test",
        ):
            with self.assertRaises(ValueError, msg=bad_ch):
                server._resolve_channel_id(bad_ch)

        with mock.patch.object(server, "_POOL") as fake_pool:
            class _FakeRedir:
                status = 302
                headers = {"Location": "http://127.0.0.1:8080/internal"}
                data = b""

                def read(self):
                    return b""

                def close(self):
                    pass

                def release_conn(self):
                    pass

            fake_pool.request.return_value = _FakeRedir()
            with self.assertRaises(ValueError):
                server._resolve_channel_id("@handle_redir")

        # 3) _fetch_header_bytes & _pick_subtitle_track_url reject unsafe URLs
        self.assertEqual(server._fetch_header_bytes("file:///etc/passwd"), b"")
        self.assertEqual(server._fetch_header_bytes("ftp://example.com/a.mp4"), b"")
        bad_sub_tracks = [
            {"ext": "json3", "url": "file:///etc/timedtext"},
            {"ext": "json3", "url": "http://127.0.0.1:8080/timedtext"},
        ]
        self.assertEqual(server._pick_subtitle_track_url(bad_sub_tracks), ("", ""))


# ---------------------------------------------------------------------------
# 6. Multi-Device TV State & Command Isolation
# ---------------------------------------------------------------------------
class TestMultiDeviceIsolation(unittest.TestCase, _IsolatedServerMixin):
    def setUp(self) -> None:
        self._init_isolated_env()
        self.httpd, self.port = self._start_http_server()

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self._cleanup_isolated_env()

    def _req(self, method: str, path: str, obj: dict | None = None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            body = json.dumps(obj).encode("utf-8") if obj is not None else None
            hdrs = {"Content-Type": "application/json"} if obj is not None else {}
            conn.request(method, path, body=body, headers=hdrs)
            resp = conn.getresponse()
            return resp.status, json.loads(resp.read().decode("utf-8"))
        finally:
            conn.close()

    def test_state_and_command_isolation_plus_legacy_fallback(self) -> None:
        # PC posts first, then Samsung TV posts second
        st1, _ = self._req("POST", "/api/tv/state", {
            "device_id": "pc_firefox",
            "device_name": "Firefox PC",
            "video_id": None,
            "playing": False,
            "codec": "auto",
            "client_caps": {"is_legacy_tv": False, "ua": "Firefox/161.0"},
        })
        self.assertEqual(st1, 200)

        st2, _ = self._req("POST", "/api/tv/state", {
            "device_id": "tv_samsung",
            "device_name": "Samsung TV (Tizen)",
            "video_id": "VTV00000001",
            "title": "Samsung Playback",
            "playing": True,
            "codec": "vp9",
            "client_caps": {"is_legacy_tv": True, "ua": "Tizen 3.0"},
        })
        self.assertEqual(st2, 200)

        # Even if PC posts again afterwards, Samsung TV telemetry & state remain isolated
        self._req("POST", "/api/tv/state", {
            "device_id": "pc_firefox",
            "device_name": "Firefox PC",
            "video_id": None,
            "playing": False,
            "codec": "av1",
            "client_caps": {"is_legacy_tv": False, "ua": "Firefox/161.0"},
        })

        _, s_tv = self._req("GET", "/api/tv/state?device_id=tv_samsung")
        _, s_pc = self._req("GET", "/api/tv/state?device_id=pc_firefox")
        self.assertEqual(s_tv["video_id"], "VTV00000001")
        self.assertEqual(s_tv["codec"], "vp9")
        self.assertTrue(s_tv["client_caps"]["is_legacy_tv"])
        self.assertIsNone(s_pc["video_id"])
        self.assertEqual(s_pc["codec"], "av1")
        self.assertFalse(s_pc["client_caps"]["is_legacy_tv"])

        # Default GET /api/tv/state prioritizes online legacy TV
        _, s_def = self._req("GET", "/api/tv/state")
        self.assertEqual(s_def["active_device_id"], "tv_samsung")
        self.assertEqual([d["device_id"] for d in s_def["devices"]], ["tv_samsung", "pc_firefox"])

        # Command targeted at tv_samsung is NOT delivered to pc_firefox
        st_c1, r_c1 = self._req("POST", "/api/tv/cmd", {"device_id": "tv_samsung", "type": "pause"})
        st_c2, r_c2 = self._req("POST", "/api/tv/commands", {"device_id": "tv_samsung", "type": "codec", "value": "h264"})
        self.assertEqual(st_c1, 200)
        self.assertEqual(st_c2, 200)
        self.assertEqual(r_c1["device_id"], "tv_samsung")
        self.assertEqual(r_c2["device_id"], "tv_samsung")

        _, pc_cmds = self._req("GET", "/api/tv/commands?device_id=pc_firefox")
        self.assertEqual(pc_cmds["commands"], [])

        # Pop semantics when 'after' is omitted
        _, tv_cmds = self._req("GET", "/api/tv/commands?device_id=tv_samsung")
        self.assertEqual([c["type"] for c in tv_cmds["commands"]], ["pause", "codec"])
        _, tv_cmds2 = self._req("GET", "/api/tv/commands?device_id=tv_samsung")
        self.assertEqual(tv_cmds2["commands"], [])

        # Backward-compatible no-device_id calls use default device
        with server._tv_lock:
            server._tv_devices.clear()
        self._req("POST", "/api/tv/state", {"playing": True, "title": "LegacySingle"})
        _, s_single = self._req("GET", "/api/tv/state")
        self.assertEqual(s_single["device_id"], "default")
        self.assertEqual(s_single["title"], "LegacySingle")
        self._req("POST", "/api/tv/cmd", {"type": "stop"})
        _, cmds_single = self._req("GET", "/api/tv/commands")
        self.assertEqual([c["type"] for c in cmds_single["commands"]], ["stop"])

    def test_max_16_device_lru_eviction(self) -> None:
        for i in range(18):
            st, _ = self._req("POST", "/api/tv/state", {"device_id": f"dev_{i:02d}", "playing": False})
            self.assertEqual(st, 200)
        _, s = self._req("GET", "/api/tv/state")
        self.assertEqual(len(s["devices"]), server._MAX_TV_DEVICES)
        ids = {d["device_id"] for d in s["devices"]}
        self.assertNotIn("dev_00", ids)
        self.assertNotIn("dev_01", ids)
        self.assertIn("dev_17", ids)

    def test_max_fps_state_command_validation_and_isolation(self) -> None:
        # Default max_fps is 60
        _, s_empty = self._req("GET", "/api/tv/state")
        self.assertEqual(s_empty["max_fps"], 60)

        # Register two devices with isolated max_fps state
        self._req("POST", "/api/tv/state", {
            "device_id": "tv_living",
            "playing": False,
            "max_fps": 60,
        })
        self._req("POST", "/api/tv/state", {
            "device_id": "pc_desk",
            "playing": False,
            "max_fps": 60,
        })

        # Valid max_fps commands (int and numeric string, normalized to int)
        for valid_val, expected_int in ((30, 30), ("0", 0), (60, 60), ("30", 30)):
            st_ok, resp_ok = self._req("POST", "/api/tv/cmd", {
                "device_id": "tv_living",
                "type": "max_fps",
                "value": valid_val,
            })
            self.assertEqual(st_ok, 200, valid_val)
            self.assertEqual(resp_ok["device_id"], "tv_living")
            _, st_tv = self._req("GET", "/api/tv/state?device_id=tv_living")
            self.assertEqual(st_tv["max_fps"], expected_int)
            self.assertIs(type(st_tv["max_fps"]), int)

        # pc_desk remained isolated at 60 and received no max_fps commands
        _, st_pc = self._req("GET", "/api/tv/state?device_id=pc_desk")
        self.assertEqual(st_pc["max_fps"], 60)
        _, pc_cmds = self._req("GET", "/api/tv/commands?device_id=pc_desk")
        self.assertEqual(pc_cmds["commands"], [])
        _, tv_cmds = self._req("GET", "/api/tv/commands?device_id=tv_living")
        self.assertEqual([c["value"] for c in tv_cmds["commands"]], [30, 0, 60, 30])

        # Reject invalid max_fps command values with 400
        for bad_val in (-1, 15, 24, 120, 30.5, True, False, "bad", "", None, "inf", "nan"):
            st_bad, _ = self._req("POST", "/api/tv/cmd", {
                "device_id": "tv_living",
                "type": "max_fps",
                "value": bad_val,
            })
            self.assertEqual(st_bad, 400, f"Expected 400 for max_fps={bad_val!r}")


# ---------------------------------------------------------------------------
# 6. Bounded 250 MB Read-Ahead Media Prefetch Cache
# ---------------------------------------------------------------------------
class TestMediaPrefetchCache(unittest.TestCase):
    def _make_mock_upstream(self, payload: bytes):
        calls: list[tuple[int, int]] = []
        calls_lock = threading.Lock()

        def _fetch(url: str, start: int, end: int, cancel_ev: threading.Event):
            if cancel_ev.is_set():
                return None
            with calls_lock:
                calls.append((start, end))
            slice_bytes = payload[start : end + 1]
            actual_end = start + len(slice_bytes) - 1
            hdrs = {
                "content-type": "video/mp4",
                "content-range": f"bytes {start}-{actual_end}/{len(payload)}",
            }
            return 206, hdrs, slice_bytes

        return _fetch, calls, calls_lock

    def test_sequential_range_cache_hit(self) -> None:
        total = 512 * 1024
        payload = bytes((i % 251) for i in range(total))
        fetch_fn, calls, calls_lock = self._make_mock_upstream(payload)
        cache = server._MediaPrefetchCache(
            max_bytes=2 * 1024 * 1024,
            chunk_bytes=64 * 1024,
            max_ahead_chunks=4,
            fetch_fn=fetch_fn,
        )
        try:
            url = "https://rr1.googlevideo.com/videoplayback?itag=18"
            # Initial upstream miss served [0..65535], schedule read-ahead from 65536
            cache.on_request_start("tok1", "vidA", url, 0, 65535)
            cache.record_upstream_and_schedule("tok1", "vidA", url, 65536, "video/mp4", total)

            deadline = time.monotonic() + 3.0
            hit = None
            while time.monotonic() < deadline:
                hit = cache.get_cached_range("tok1", 65536, 131071)
                if hit is not None:
                    break
                time.sleep(0.02)

            self.assertIsNotNone(hit, "Expected prefetched sequential range hit")
            assert hit is not None
            data, ct, sz = hit
            self.assertEqual(data, payload[65536:131072])
            self.assertEqual(ct, "video/mp4")
            self.assertEqual(sz, total)

            with calls_lock:
                calls_before = len(calls)
            # Subsequent sub-range inside already-prefetched chunk hits memory with 0 upstream calls
            hit2 = cache.get_cached_range("tok1", 131072, 163839)
            if hit2 is None:
                deadline2 = time.monotonic() + 2.0
                while time.monotonic() < deadline2:
                    hit2 = cache.get_cached_range("tok1", 131072, 163839)
                    if hit2 is not None:
                        break
                    time.sleep(0.02)
            self.assertIsNotNone(hit2)
            assert hit2 is not None
            self.assertEqual(hit2[0], payload[131072:163840])
            self.assertGreaterEqual(calls_before, 1)
        finally:
            cache.clear()

    def test_memory_cap_enforced_under_heavy_stream(self) -> None:
        chunk_sz = 256 * 1024
        max_cap = 2 * 1024 * 1024
        total = 6 * 1024 * 1024
        payload = b"A" * total
        max_observed = 0
        obs_lock = threading.Lock()

        def _fetch(url: str, start: int, end: int, cancel_ev: threading.Event):
            if cancel_ev.is_set():
                return None
            return 206, {
                "content-type": "video/mp4",
                "content-range": f"bytes {start}-{end}/{total}",
            }, payload[start : end + 1]

        cache = server._MediaPrefetchCache(
            max_bytes=max_cap,
            chunk_bytes=chunk_sz,
            max_ahead_chunks=16,
            fetch_fn=_fetch,
        )
        try:
            url = "https://rr1.googlevideo.com/videoplayback?itag=22"
            for step in range(0, total, chunk_sz):
                cache.on_request_start("tok_cap", "vidCap", url, step, min(total - 1, step + chunk_sz - 1))
                cache.record_upstream_and_schedule(
                    "tok_cap", "vidCap", url, min(total, step + chunk_sz), "video/mp4", total
                )
                time.sleep(0.01)
                cur_bytes = cache.total_bytes
                with obs_lock:
                    if cur_bytes > max_observed:
                        max_observed = cur_bytes
                self.assertLessEqual(cur_bytes, max_cap)
            self.assertLessEqual(max_observed, max_cap)
        finally:
            cache.clear()

    def test_cleanup_on_seek_video_switch_and_disconnect(self) -> None:
        total = 4 * 1024 * 1024
        payload = b"B" * total
        fetch_fn, _calls, _ = self._make_mock_upstream(payload)
        cache = server._MediaPrefetchCache(
            max_bytes=2 * 1024 * 1024,
            chunk_bytes=64 * 1024,
            max_ahead_chunks=4,
            fetch_fn=fetch_fn,
        )
        try:
            url_a = "https://rr1.googlevideo.com/videoplayback?id=a"
            url_b = "https://rr1.googlevideo.com/videoplayback?id=b"
            cache.on_request_start("tokA", "vidA", url_a, 0, 65535)
            cache.record_upstream_and_schedule("tokA", "vidA", url_a, 65536, "video/mp4", total)
            deadline = time.monotonic() + 2.0
            while time.monotonic() < deadline and cache.total_bytes == 0:
                time.sleep(0.02)
            self.assertGreater(cache.total_bytes, 0)

            # 1. Distant seek cancels and clears cached chunks
            cache.on_request_start("tokA", "vidA", url_a, 2 * 1024 * 1024, 2 * 1024 * 1024 + 65535)
            self.assertEqual(cache.total_bytes, 0)

            # Refill and test video switch
            cache.record_upstream_and_schedule("tokA", "vidA", url_a, 2 * 1024 * 1024 + 65536, "video/mp4", total)
            deadline = time.monotonic() + 2.0
            while time.monotonic() < deadline and cache.total_bytes == 0:
                time.sleep(0.02)
            self.assertGreater(cache.total_bytes, 0)

            # 2. Video switch evicts tokA buffers
            cache.on_request_start("tokB", "vidB", url_b, 0, 65535)
            self.assertEqual(cache.total_bytes, 0)

            # 3. Client disconnect cleanup
            cache.record_upstream_and_schedule("tokB", "vidB", url_b, 65536, "video/mp4", total)
            deadline = time.monotonic() + 2.0
            while time.monotonic() < deadline and cache.total_bytes == 0:
                time.sleep(0.02)
            self.assertGreater(cache.total_bytes, 0)
            cache.cancel_stream("tokB")
            self.assertEqual(cache.total_bytes, 0)
        finally:
            cache.clear()

    def test_zero_cap_disables_prefetch(self) -> None:
        cache = server._MediaPrefetchCache(max_bytes=0)
        try:
            self.assertFalse(cache.enabled)
            cache.on_request_start("t0", "v0", "https://example.com/v.mp4", 0, 1023)
            cache.record_upstream_and_schedule("t0", "v0", "https://example.com/v.mp4", 1024, "video/mp4", 4096)
            self.assertEqual(cache.total_bytes, 0)
            self.assertIsNone(cache.get_cached_range("t0", 0, 1023))
        finally:
            cache.clear()


# ---------------------------------------------------------------------------
# 7. LAN IP Detection & Startup Banner Formatting
# ---------------------------------------------------------------------------
class TestLanIpStartupBanner(unittest.TestCase):
    def test_get_local_lan_ip_returns_valid_non_wildcard_ipv4(self) -> None:
        import ipaddress
        ip = server.get_local_lan_ip()
        addr = ipaddress.IPv4Address(ip)
        self.assertNotEqual(str(addr), "0.0.0.0")

    def test_get_local_lan_ip_offline_fallback_picks_private_ipv4(self) -> None:
        fake_sock = mock.MagicMock()
        fake_sock.connect.side_effect = OSError("network unreachable")
        fake_infos = [
            (socket.AF_INET, socket.SOCK_STREAM, 0, "", ("127.0.0.1", 0)),
            (socket.AF_INET, socket.SOCK_STREAM, 0, "", ("169.254.10.20", 0)),
            (socket.AF_INET, socket.SOCK_STREAM, 0, "", ("192.168.50.25", 0)),
        ]
        with mock.patch("socket.socket", return_value=fake_sock), \
                mock.patch("socket.getaddrinfo", return_value=fake_infos):
            self.assertEqual(server.get_local_lan_ip(), "192.168.50.25")
        fake_sock.close.assert_called_once()

    def test_get_local_lan_ip_final_loopback_fallback(self) -> None:
        fake_sock = mock.MagicMock()
        fake_sock.connect.side_effect = OSError("network unreachable")
        with mock.patch("socket.socket", return_value=fake_sock), \
                mock.patch("socket.getaddrinfo", return_value=[]):
            self.assertEqual(server.get_local_lan_ip(), "127.0.0.1")

    def test_format_startup_banner_never_exposes_wildcard_host(self) -> None:
        with mock.patch.object(server, "get_local_lan_ip", return_value="192.168.1.42"):
            for bind_host in ("0.0.0.0", "", "::"):
                lines = server.format_startup_banner(bind_host, 8080)
                joined = "\n".join(lines)
                self.assertNotIn("0.0.0.0", joined)
                self.assertIn("http://192.168.1.42:8080/tv", joined)
                self.assertIn("http://192.168.1.42:8080/remote", joined)
                self.assertIn("http://127.0.0.1:8080/tv", joined)
                self.assertIn("http://192.168.1.42:8080/api/", joined)

    def test_format_startup_banner_respects_explicit_host(self) -> None:
        lines = server.format_startup_banner("192.168.1.50", 9090)
        joined = "\n".join(lines)
        self.assertIn("http://192.168.1.50:9090/tv", joined)
        self.assertIn("http://192.168.1.50:9090/remote", joined)


if __name__ == "__main__":
    unittest.main()
