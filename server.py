"""
LowTube TV - Minimal local YouTube 4K LAN server.
Stdlib + yt_dlp ONLY. No transcoding (ffmpeg -c copy remux only).
"""

from __future__ import annotations

import argparse
import atexit
import base64
import configparser
import csv
import email.utils
import hashlib
import hmac
import html
import http.cookiejar
import http.server
import io
import ipaddress
import itertools
import json
import math
import mimetypes
import os
import random
import re
import shutil
import socket
import sqlite3
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from collections import OrderedDict
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from http import HTTPStatus
from typing import Any

# ---------------------------------------------------------------------------
# Bootstrap: prepend ./bin so qjs.exe / ffmpeg.exe are found first
# ---------------------------------------------------------------------------
_HERE = os.path.dirname(os.path.abspath(__file__))
_BIN  = os.path.join(_HERE, "bin")
os.environ["PATH"] = _BIN + os.pathsep + os.environ.get("PATH", "")

_IS_WIN = os.name == "nt"

# ---------------------------------------------------------------------------
# urllib3 keep-alive connection pool (Change 2)
# ---------------------------------------------------------------------------
try:
    import urllib3  # type: ignore
    _POOL: urllib3.PoolManager | None = urllib3.PoolManager(
        num_pools=16,
        maxsize=16,
        retries=False,
        timeout=urllib3.Timeout(connect=5.0, read=15.0),
        source_address=("0.0.0.0", 0),
    )
    _PREFETCH_POOL: urllib3.PoolManager | None = urllib3.PoolManager(
        num_pools=4,
        maxsize=4,
        retries=False,
        timeout=urllib3.Timeout(connect=4.0, read=10.0),
        source_address=("0.0.0.0", 0),
    )
    _URLLIB3_AVAILABLE = True
except Exception:
    _POOL = None
    _PREFETCH_POOL = None
    _URLLIB3_AVAILABLE = False


def _resolve_bin(name: str) -> str | None:
    """Locate *name* in ./bin first (with .exe on Windows), else on PATH."""
    cands = [name + ".exe", name] if _IS_WIN else [name, name + ".exe"]
    for c in cands:
        p = os.path.join(_BIN, c)
        if os.path.isfile(p):
            return p
    return shutil.which(name)


def _detect_js_runtime() -> dict[str, dict[str, str]] | None:
    """Detect available JS runtime in priority order: node -> deno -> qjs (quickjs)."""
    for bin_name, rt_name in (("node", "node"), ("deno", "deno"), ("qjs", "quickjs")):
        path = _resolve_bin(bin_name)
        if path:
            return {rt_name: {"path": path}}
    return None


_FALLBACK_JS_RUNTIME: dict[str, dict[str, str]] | None = _detect_js_runtime()
_JS_ALWAYS = False
_JS_MODE = (
    f"fast/fallback: {next(iter(_FALLBACK_JS_RUNTIME))}"
    if _FALLBACK_JS_RUNTIME
    else "fast/fallback: none"
)
_FFMPEG_PATH = _resolve_bin("ffmpeg")
_FFMPEG_DIR  = os.path.dirname(_FFMPEG_PATH) if _FFMPEG_PATH else _BIN

# Optional: tell yt-dlp where ffmpeg lives (before first import)
os.environ.setdefault("FFMPEG_LOCATION", _FFMPEG_DIR)

import yt_dlp  # noqa: E402  (must come after PATH tweak)

# ---------------------------------------------------------------------------
# Config
# ---------------------------------------------------------------------------
PORT          = int(sys.argv[1]) if (len(sys.argv) > 1 and sys.argv[1].isdigit()) else int(os.environ.get("PORT", 8080))
CACHE_TTL     = 600          # seconds
FEED_CACHE_TTL = 600         # seconds (10 minutes)
_FEED_TTLS    = {"subs": 1200.0, "rec": 2700.0}
PROXY_CHUNK   = 1 << 16      # 64 KiB
BASE_DIR      = _HERE
DB_PATH       = os.path.join(_HERE, "lowtube.db")
MANAGED_COOKIES_PATH = os.path.join(BASE_DIR, "cookies.txt")
_MAX_COOKIES_UPLOAD_BYTES = 2 * 1024 * 1024
_MAX_IMPORT_BYTES = 8 * 1024 * 1024
_PROGRESS_FLUSH_INTERVAL = 30.0

# static/ directory next to server.py (Change 6)
_STATIC_DIR = os.path.join(_HERE, "static")

# HTTP request concurrency & socket bounds
_REQUEST_SEMAPHORE = threading.Semaphore(32)
_REQUEST_SEM_TIMEOUT = 10.0
_IDLE_SOCKET_TIMEOUT = 20.0


def _parse_prefetch_mb(raw: str | None) -> int:
    if raw is None or not str(raw).strip():
        return 250
    try:
        return max(0, int(str(raw).strip()))
    except (TypeError, ValueError):
        return 250


PREFETCH_MAX_BYTES = _parse_prefetch_mb(os.environ.get("LOWTUBE_PREFETCH_MB")) * 1024 * 1024
PREFETCH_CHUNK_BYTES = 1024 * 1024  # 1 MiB read-ahead chunks

# Shared secret for proxy tokens (process-lifetime, not persisted)
_TOKEN_SECRET = hashlib.sha256(os.urandom(32)).hexdigest()


# ---------------------------------------------------------------------------
# SQLite WAL persistence + batched progress writer
# ---------------------------------------------------------------------------
class _LowTubeDB:
    """Thread-safe SQLite WAL store for history, watch later, and feed cache."""

    def __init__(self, db_path: str) -> None:
        self.db_path = db_path
        self._lock = threading.Lock()
        self._dirty_lock = threading.Lock()
        self._dirty_progress: dict[str, dict[str, Any]] = {}
        self._stop_event = threading.Event()
        self._closed = False

        db_dir = os.path.dirname(os.path.abspath(db_path))
        if db_dir and not os.path.isdir(db_dir):
            os.makedirs(db_dir, exist_ok=True)

        self._conn = sqlite3.connect(
            self.db_path,
            isolation_level=None,
            check_same_thread=False,
        )
        self._conn.row_factory = sqlite3.Row
        self._init_pragmas_and_schema()

        self._flusher = threading.Thread(
            target=self._flush_loop,
            daemon=True,
            name="lowtube-db-flusher",
        )
        self._flusher.start()

    def _init_pragmas_and_schema(self) -> None:
        pragmas = (
            "PRAGMA journal_mode = WAL;",
            "PRAGMA synchronous = NORMAL;",
            "PRAGMA busy_timeout = 5000;",
            "PRAGMA temp_store = MEMORY;",
            "PRAGMA cache_size = -8000;",
            "PRAGMA mmap_size = 0;",
            "PRAGMA wal_autocheckpoint = 256;",
            "PRAGMA journal_size_limit = 4194304;",
        )
        with self._lock:
            for p in pragmas:
                self._conn.execute(p)
            self._conn.execute("BEGIN IMMEDIATE")
            try:
                self._conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS history (
                        video_id TEXT PRIMARY KEY,
                        title TEXT,
                        channel TEXT,
                        thumb TEXT,
                        duration INTEGER DEFAULT 0,
                        position_sec REAL DEFAULT 0,
                        watched_at INTEGER NOT NULL
                    )
                    """
                )
                self._conn.execute(
                    "CREATE INDEX IF NOT EXISTS idx_history_watched_at ON history(watched_at DESC)"
                )
                self._conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS watch_later (
                        video_id TEXT PRIMARY KEY,
                        title TEXT,
                        channel TEXT,
                        thumb TEXT,
                        duration INTEGER DEFAULT 0,
                        added_at INTEGER NOT NULL
                    )
                    """
                )
                self._conn.execute(
                    "CREATE INDEX IF NOT EXISTS idx_watch_later_added_at ON watch_later(added_at DESC)"
                )
                self._conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS feed_cache (
                        feed_key TEXT PRIMARY KEY,
                        payload_json TEXT NOT NULL,
                        fetched_at REAL NOT NULL
                    )
                    """
                )
                self._conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS rss_channels (
                        channel_id TEXT PRIMARY KEY,
                        title TEXT DEFAULT '',
                        etag TEXT DEFAULT '',
                        last_modified TEXT DEFAULT '',
                        last_fetched_at REAL DEFAULT 0,
                        last_video_at INTEGER DEFAULT 0,
                        use_uulf INTEGER DEFAULT 1,
                        fail_count INTEGER DEFAULT 0,
                        added_at INTEGER NOT NULL
                    )
                    """
                )
                self._conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS rss_videos (
                        video_id TEXT PRIMARY KEY,
                        channel_id TEXT NOT NULL,
                        title TEXT DEFAULT '',
                        channel TEXT DEFAULT '',
                        thumb TEXT DEFAULT '',
                        published_at INTEGER NOT NULL
                    )
                    """
                )
                self._conn.execute(
                    "CREATE INDEX IF NOT EXISTS idx_rss_videos_pub ON rss_videos(published_at DESC)"
                )
                self._conn.execute(
                    "CREATE INDEX IF NOT EXISTS idx_rss_videos_ch ON rss_videos(channel_id)"
                )
                self._conn.execute("COMMIT")
            except Exception:
                try:
                    self._conn.execute("ROLLBACK")
                except Exception:
                    pass
                raise

    def _write_tx(self, fn):
        with self._lock:
            if self._closed:
                return None
            self._conn.execute("BEGIN IMMEDIATE")
            try:
                res = fn(self._conn)
                self._conn.execute("COMMIT")
                return res
            except Exception:
                try:
                    self._conn.execute("ROLLBACK")
                except Exception:
                    pass
                raise

    def _flush_loop(self) -> None:
        while not self._stop_event.wait(_PROGRESS_FLUSH_INTERVAL):
            try:
                self.flush_progress()
            except Exception:
                pass

    def record_progress(
        self,
        video_id: str,
        position: float,
        *,
        title: str = "",
        channel: str = "",
        thumb: str = "",
        duration: int = 0,
        force: bool = False,
    ) -> None:
        vid = extract_video_id(video_id)
        if not vid:
            return
        pos = max(0.0, float(position))
        dur = max(0, int(duration or 0))
        now_ts = int(time.time())
        with self._dirty_lock:
            prev = self._dirty_progress.get(vid) or {}
            self._dirty_progress[vid] = {
                "id": vid,
                "title": title or prev.get("title") or "",
                "channel": channel or prev.get("channel") or "",
                "thumb": thumb or prev.get("thumb") or "",
                "duration": dur if dur > 0 else int(prev.get("duration") or 0),
                "position_sec": pos,
                "watched_at": now_ts,
            }
        if force:
            self.flush_progress()

    def flush_progress(self) -> int:
        with self._dirty_lock:
            if not self._dirty_progress:
                return 0
            batch = self._dirty_progress
            self._dirty_progress = {}

        rows = [
            (
                item["id"],
                item["title"],
                item["channel"],
                item["thumb"],
                item["duration"],
                item["position_sec"],
                item["watched_at"],
            )
            for item in batch.values()
        ]
        try:
            def _do(conn: sqlite3.Connection) -> None:
                conn.executemany(
                    """
                    INSERT INTO history (video_id, title, channel, thumb, duration, position_sec, watched_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(video_id) DO UPDATE SET
                        title = COALESCE(NULLIF(excluded.title, ''), history.title),
                        channel = COALESCE(NULLIF(excluded.channel, ''), history.channel),
                        thumb = COALESCE(NULLIF(excluded.thumb, ''), history.thumb),
                        duration = CASE WHEN excluded.duration > 0 THEN excluded.duration ELSE history.duration END,
                        position_sec = excluded.position_sec,
                        watched_at = excluded.watched_at
                    """,
                    rows,
                )

            self._write_tx(_do)
            return len(rows)
        except Exception:
            with self._dirty_lock:
                for vid, item in batch.items():
                    if vid not in self._dirty_progress:
                        self._dirty_progress[vid] = item
            raise

    def _merged_history_rows(self, limit: int) -> list[dict[str, Any]]:
        limit = max(1, min(300, int(limit)))
        with self._dirty_lock:
            dirty = {k: dict(v) for k, v in self._dirty_progress.items()}

        fetch_limit = min(300 + len(dirty), limit + len(dirty) + 50)
        with self._lock:
            if self._closed:
                db_rows = []
            else:
                cur = self._conn.execute(
                    """
                    SELECT video_id, title, channel, thumb, duration, position_sec, watched_at
                    FROM history
                    ORDER BY watched_at DESC
                    LIMIT ?
                    """,
                    (fetch_limit,),
                )
                db_rows = cur.fetchall()

        merged: dict[str, dict[str, Any]] = {}
        for r in db_rows:
            vid = r["video_id"]
            merged[vid] = {
                "id": vid,
                "title": r["title"] or "",
                "channel": r["channel"] or "",
                "thumb": r["thumb"] or "",
                "duration": int(r["duration"] or 0),
                "position_sec": float(r["position_sec"] or 0.0),
                "watched_at": int(r["watched_at"]),
            }

        for vid, d in dirty.items():
            existing = merged.get(vid)
            if existing is None:
                merged[vid] = d
            else:
                merged[vid] = {
                    "id": vid,
                    "title": d["title"] or existing["title"],
                    "channel": d["channel"] or existing["channel"],
                    "thumb": d["thumb"] or existing["thumb"],
                    "duration": d["duration"] if d["duration"] > 0 else existing["duration"],
                    "position_sec": float(d["position_sec"]),
                    "watched_at": int(d["watched_at"]),
                }

        items = sorted(merged.values(), key=lambda x: x["watched_at"], reverse=True)
        return items[:limit]

    def get_history(self, limit: int = 100) -> list[dict[str, Any]]:
        return self._merged_history_rows(limit)

    def get_progress_map(self, limit: int = 300) -> dict[str, dict[str, Any]]:
        rows = self._merged_history_rows(limit)
        return {
            r["id"]: {
                "pos": float(r["position_sec"]),
                "dur": int(r["duration"]),
            }
            for r in rows
        }

    def get_resume_sec(self, video_id: str, duration_hint: int | float | None = None) -> float:
        vid = extract_video_id(video_id)
        if not vid:
            return 0.0
        pos: float | None = None
        dur = int(duration_hint or 0)
        with self._dirty_lock:
            d = self._dirty_progress.get(vid)
            if d is not None:
                pos = float(d.get("position_sec") or 0.0)
                if dur <= 0:
                    dur = int(d.get("duration") or 0)

        if pos is None:
            with self._lock:
                if self._closed:
                    return 0.0
                row = self._conn.execute(
                    "SELECT position_sec, duration FROM history WHERE video_id = ?",
                    (vid,),
                ).fetchone()
            if row is None:
                return 0.0
            pos = float(row["position_sec"] or 0.0)
            if dur <= 0:
                dur = int(row["duration"] or 0)

        if pos < 5.0:
            return 0.0
        if dur > 0 and ((dur - pos) < 15.0 or (pos / dur) > 0.95):
            return 0.0
        return float(pos)

    def remove_history(self, video_id: str) -> None:
        vid = extract_video_id(video_id)
        if not vid:
            return
        with self._dirty_lock:
            self._dirty_progress.pop(vid, None)
        self._write_tx(
            lambda conn: conn.execute("DELETE FROM history WHERE video_id = ?", (vid,))
        )

    def clear_history(self) -> None:
        with self._dirty_lock:
            self._dirty_progress.clear()
        self._write_tx(lambda conn: conn.execute("DELETE FROM history"))

    def get_watch_later(self) -> list[dict[str, Any]]:
        with self._lock:
            if self._closed:
                return []
            rows = self._conn.execute(
                """
                SELECT video_id, title, channel, thumb, duration, added_at
                FROM watch_later
                ORDER BY added_at DESC
                """
            ).fetchall()
        return [
            {
                "id": r["video_id"],
                "title": r["title"] or "",
                "channel": r["channel"] or "",
                "thumb": r["thumb"] or "",
                "duration": int(r["duration"] or 0),
                "added_at": int(r["added_at"]),
            }
            for r in rows
        ]

    def is_in_watch_later(self, video_id: str) -> bool:
        vid = extract_video_id(video_id)
        if not vid:
            return False
        with self._lock:
            if self._closed:
                return False
            row = self._conn.execute(
                "SELECT 1 FROM watch_later WHERE video_id = ?",
                (vid,),
            ).fetchone()
        return row is not None

    def mutate_watch_later(
        self,
        action: str,
        video_id: str,
        *,
        title: str = "",
        channel: str = "",
        thumb: str = "",
        duration: int = 0,
    ) -> tuple[bool, int]:
        vid = extract_video_id(video_id)
        if not vid:
            raise ValueError("id required")
        act = action.strip().lower()
        if act not in ("add", "remove", "toggle"):
            raise ValueError("action must be add, remove, or toggle")
        dur = max(0, int(duration or 0))
        now_ts = int(time.time())

        def _do(conn: sqlite3.Connection) -> tuple[bool, int]:
            exists = conn.execute(
                "SELECT 1 FROM watch_later WHERE video_id = ?",
                (vid,),
            ).fetchone() is not None

            target_add = (not exists) if act == "toggle" else (act == "add")
            if target_add:
                conn.execute(
                    """
                    INSERT INTO watch_later (video_id, title, channel, thumb, duration, added_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(video_id) DO UPDATE SET
                        title = COALESCE(NULLIF(excluded.title, ''), watch_later.title),
                        channel = COALESCE(NULLIF(excluded.channel, ''), watch_later.channel),
                        thumb = COALESCE(NULLIF(excluded.thumb, ''), watch_later.thumb),
                        duration = CASE WHEN excluded.duration > 0 THEN excluded.duration ELSE watch_later.duration END,
                        added_at = excluded.added_at
                    """,
                    (vid, title, channel, thumb, dur, now_ts),
                )
            else:
                conn.execute("DELETE FROM watch_later WHERE video_id = ?", (vid,))
            cnt_row = conn.execute("SELECT COUNT(*) FROM watch_later").fetchone()
            return target_add, int(cnt_row[0] if cnt_row else 0)

        res = self._write_tx(_do)
        return res if res is not None else (False, 0)

    def get_feed_cache(self, feed_key: str) -> tuple[float, int, list[dict]] | None:
        with self._lock:
            if self._closed:
                return None
            row = self._conn.execute(
                "SELECT payload_json, fetched_at FROM feed_cache WHERE feed_key = ?",
                (feed_key,),
            ).fetchone()
        if row is None:
            return None
        try:
            payload = json.loads(row["payload_json"])
            if isinstance(payload, list):
                items = payload
                max_items = max(60, len(items))
            elif isinstance(payload, dict):
                items = payload.get("items") or []
                max_items = int(payload.get("max_items") or len(items) or 60)
            else:
                return None
            return float(row["fetched_at"]), max_items, list(items)
        except Exception:
            return None

    def set_feed_cache(
        self,
        feed_key: str,
        items: list[dict],
        max_items: int,
        fetched_at: float | None = None,
    ) -> None:
        ts = float(fetched_at if fetched_at is not None else time.time())
        payload_json = json.dumps(
            {"max_items": int(max_items), "items": items},
            ensure_ascii=False,
        )
        self._write_tx(
            lambda conn: conn.execute(
                """
                INSERT INTO feed_cache (feed_key, payload_json, fetched_at)
                VALUES (?, ?, ?)
                ON CONFLICT(feed_key) DO UPDATE SET
                    payload_json = excluded.payload_json,
                    fetched_at = excluded.fetched_at
                """,
                (feed_key, payload_json, ts),
            )
        )

    @staticmethod
    def _row_to_rss_channel(r: sqlite3.Row) -> dict[str, Any]:
        return {
            "channel_id": str(r["channel_id"]),
            "title": str(r["title"] or ""),
            "etag": str(r["etag"] or ""),
            "last_modified": str(r["last_modified"] or ""),
            "last_fetched_at": float(r["last_fetched_at"] or 0.0),
            "last_video_at": int(r["last_video_at"] or 0),
            "use_uulf": int(r["use_uulf"] if r["use_uulf"] is not None else 1),
            "fail_count": int(r["fail_count"] or 0),
            "added_at": int(r["added_at"] or 0),
        }

    def rss_list_channels(self) -> list[dict[str, Any]]:
        """Return all subscribed RSS channels ordered by addition time desc."""
        with self._lock:
            if self._closed:
                return []
            rows = self._conn.execute(
                """
                SELECT channel_id, title, etag, last_modified, last_fetched_at,
                       last_video_at, use_uulf, fail_count, added_at
                FROM rss_channels
                ORDER BY added_at DESC, channel_id ASC
                """
            ).fetchall()
        return [self._row_to_rss_channel(r) for r in rows]

    def rss_get_channel(self, channel_id: str) -> dict[str, Any] | None:
        """Return a single RSS channel row dict or None."""
        cid = (channel_id or "").strip()
        if not cid:
            return None
        with self._lock:
            if self._closed:
                return None
            row = self._conn.execute(
                """
                SELECT channel_id, title, etag, last_modified, last_fetched_at,
                       last_video_at, use_uulf, fail_count, added_at
                FROM rss_channels
                WHERE channel_id = ?
                """,
                (cid,),
            ).fetchone()
        return self._row_to_rss_channel(row) if row is not None else None

    def rss_channel_count(self) -> int:
        """Return the number of subscribed RSS channels."""
        with self._lock:
            if self._closed:
                return 0
            row = self._conn.execute("SELECT COUNT(*) FROM rss_channels").fetchone()
        return int(row[0] if row else 0)

    def rss_add_channels(self, channels: list[tuple[str, str]]) -> dict[str, int]:
        """Idempotently insert (channel_id, title) pairs into rss_channels."""
        now_ts = int(time.time())
        cleaned: list[tuple[str, str]] = []
        seen: set[str] = set()
        for cid, title in channels:
            c = str(cid or "").strip()
            if not c or c in seen:
                continue
            seen.add(c)
            cleaned.append((c, str(title or "").strip()))

        if not cleaned:
            return {"added": 0, "skipped": 0}

        def _do(conn: sqlite3.Connection) -> dict[str, int]:
            added = 0
            skipped = 0
            for cid, title in cleaned:
                cur = conn.execute(
                    """
                    INSERT OR IGNORE INTO rss_channels (channel_id, title, added_at)
                    VALUES (?, ?, ?)
                    """,
                    (cid, title, now_ts),
                )
                if cur.rowcount == 1:
                    added += 1
                else:
                    skipped += 1
                    if title:
                        conn.execute(
                            """
                            UPDATE rss_channels
                            SET title = ?
                            WHERE channel_id = ? AND (title IS NULL OR title = '')
                            """,
                            (title, cid),
                        )
            return {"added": added, "skipped": skipped}

        res = self._write_tx(_do)
        return res if res is not None else {"added": 0, "skipped": 0}

    def rss_remove_channel(self, channel_id: str) -> bool:
        """Delete an RSS channel and all its cached rss_videos."""
        cid = (channel_id or "").strip()
        if not cid:
            return False

        def _do(conn: sqlite3.Connection) -> bool:
            conn.execute("DELETE FROM rss_videos WHERE channel_id = ?", (cid,))
            cur = conn.execute("DELETE FROM rss_channels WHERE channel_id = ?", (cid,))
            return cur.rowcount > 0

        res = self._write_tx(_do)
        return bool(res)

    def rss_upsert_videos(
        self,
        channel_id: str,
        videos: list[dict[str, Any]] | None,
        etag: str,
        last_modified: str,
        fetched_at: float,
        use_uulf: int | bool,
        *,
        not_modified: bool = False,
        channel_title: str = "",
    ) -> None:
        """Update channel fetch metadata and upsert parsed videos (preserving videos on 304)."""
        cid = (channel_id or "").strip()
        if not cid:
            return
        uulf_val = 1 if use_uulf else 0
        fetched = float(fetched_at)
        etag_s = str(etag or "")
        lm_s = str(last_modified or "")
        ch_title_s = str(channel_title or "").strip()

        def _do(conn: sqlite3.Connection) -> None:
            if not_modified or videos is None:
                conn.execute(
                    """
                    UPDATE rss_channels
                    SET last_fetched_at = ?,
                        etag = COALESCE(NULLIF(?, ''), etag),
                        last_modified = COALESCE(NULLIF(?, ''), last_modified),
                        use_uulf = ?,
                        fail_count = 0
                    WHERE channel_id = ?
                    """,
                    (fetched, etag_s, lm_s, uulf_val, cid),
                )
                return

            max_pub = 0
            resolved_title = ch_title_s
            rows: list[tuple[str, str, str, str, str, int]] = []
            for v in videos:
                vid = str(v.get("id") or v.get("video_id") or "").strip()
                if not vid:
                    continue
                v_title = str(v.get("title") or "")
                v_ch = str(v.get("channel") or resolved_title or "")
                if not resolved_title and v_ch:
                    resolved_title = v_ch
                v_thumb = str(v.get("thumb") or f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg")
                pub = int(v.get("published_at") or 0)
                if pub > max_pub:
                    max_pub = pub
                rows.append((vid, cid, v_title, v_ch, v_thumb, pub))

            if rows:
                conn.executemany(
                    """
                    INSERT INTO rss_videos (video_id, channel_id, title, channel, thumb, published_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(video_id) DO UPDATE SET
                        channel_id = excluded.channel_id,
                        title = excluded.title,
                        channel = COALESCE(NULLIF(excluded.channel, ''), rss_videos.channel),
                        thumb = COALESCE(NULLIF(excluded.thumb, ''), rss_videos.thumb),
                        published_at = excluded.published_at
                    """,
                    rows,
                )

            conn.execute(
                """
                UPDATE rss_channels
                SET title = COALESCE(NULLIF(?, ''), title),
                    etag = ?,
                    last_modified = ?,
                    last_fetched_at = ?,
                    last_video_at = MAX(last_video_at, ?),
                    use_uulf = ?,
                    fail_count = 0
                WHERE channel_id = ?
                """,
                (resolved_title, etag_s, lm_s, fetched, max_pub, uulf_val, cid),
            )

        self._write_tx(_do)

    def rss_record_channel_failure(self, channel_id: str) -> None:
        """Increment fail_count for an RSS channel without deleting or disabling it."""
        cid = (channel_id or "").strip()
        if not cid:
            return
        self._write_tx(
            lambda conn: conn.execute(
                "UPDATE rss_channels SET fail_count = fail_count + 1 WHERE channel_id = ?",
                (cid,),
            )
        )

    def rss_get_feed(self, limit: int = 60) -> list[dict[str, Any]]:
        """Return cached RSS videos normalized to feed card schema ordered by published_at DESC."""
        lim = max(1, min(500, int(limit)))
        with self._lock:
            if self._closed:
                return []
            rows = self._conn.execute(
                """
                SELECT v.video_id, v.title, COALESCE(NULLIF(v.channel, ''), c.title, '') AS channel_name,
                       v.thumb, v.published_at
                FROM rss_videos v
                LEFT JOIN rss_channels c ON c.channel_id = v.channel_id
                ORDER BY v.published_at DESC, v.video_id ASC
                LIMIT ?
                """,
                (lim,),
            ).fetchall()
        return [
            {
                "id": str(r["video_id"]),
                "title": str(r["title"] or ""),
                "channel": str(r["channel_name"] or ""),
                "thumb": str(r["thumb"] or f"https://i.ytimg.com/vi/{r['video_id']}/mqdefault.jpg"),
                "duration": "",
                "is_live": False,
                "published_at": int(r["published_at"] or 0),
            }
            for r in rows
        ]

    def close(self) -> None:
        with self._lock:
            if self._closed:
                return
        self._stop_event.set()
        if self._flusher.is_alive() and threading.current_thread() is not self._flusher:
            self._flusher.join(timeout=2.0)
        try:
            self.flush_progress()
        except Exception:
            pass
        with self._lock:
            if self._closed:
                return
            self._closed = True
            try:
                self._conn.execute("PRAGMA wal_checkpoint(PASSIVE)")
            except Exception:
                pass
            try:
                self._conn.close()
            except Exception:
                pass


_db_init_lock = threading.Lock()
_db: _LowTubeDB | None = None


def get_db() -> _LowTubeDB:
    """Return the active _LowTubeDB singleton, initializing DB_PATH lazily."""
    global _db
    if _db is not None:
        return _db
    with _db_init_lock:
        if _db is None:
            _db = _LowTubeDB(DB_PATH)
    return _db


def init_db(db_path: str | None = None) -> _LowTubeDB:
    """Initialize (or re-initialize) the global SQLite WAL store at *db_path*."""
    global _db, DB_PATH
    with _db_init_lock:
        if _db is not None:
            _db.close()
            _db = None
        if db_path is not None:
            DB_PATH = db_path
        _db = _LowTubeDB(DB_PATH)
        return _db


def close_db() -> None:
    """Flush dirty progress, checkpoint WAL, and close the DB singleton."""
    global _db
    with _db_init_lock:
        if _db is not None:
            _db.close()
            _db = None


atexit.register(close_db)

# ---------------------------------------------------------------------------
# In-memory TTL cache + expire-aware LRU cache
# ---------------------------------------------------------------------------
_cache: dict[str, tuple[float, Any]] = {}
_cache_lock = threading.Lock()


def cache_get(key: str, ttl: float = CACHE_TTL) -> Any | None:
    with _cache_lock:
        entry = _cache.get(key)
    if entry is None:
        return None
    ts, val = entry
    if time.monotonic() - ts > ttl:
        with _cache_lock:
            _cache.pop(key, None)
        return None
    return val


def cache_set(key: str, val: Any) -> None:
    with _cache_lock:
        _cache[key] = (time.monotonic(), val)


def cache_evict(key: str) -> None:
    with _cache_lock:
        _cache.pop(key, None)


class _LRUCache:
    """Thread-safe OrderedDict LRU cache with per-entry TTL."""

    def __init__(self, maxsize: int = 64) -> None:
        self._maxsize = maxsize
        self._data: OrderedDict[Any, tuple[float, Any]] = OrderedDict()
        self._lock = threading.Lock()

    def get(self, key: Any) -> Any | None:
        now = time.monotonic()
        with self._lock:
            entry = self._data.get(key)
            if entry is None:
                return None
            expires_at, val = entry
            if now >= expires_at:
                self._data.pop(key, None)
                return None
            self._data.move_to_end(key)
            return val

    def set(self, key: Any, val: Any, ttl: float) -> None:
        expires_at = time.monotonic() + max(float(ttl), 1.0)
        with self._lock:
            if key in self._data:
                self._data.move_to_end(key)
            self._data[key] = (expires_at, val)
            while len(self._data) > self._maxsize:
                self._data.popitem(last=False)

    def evict_where(self, predicate) -> None:
        with self._lock:
            keys = [k for k, (_, v) in self._data.items() if predicate(k, v)]
            for k in keys:
                self._data.pop(k, None)

    def contains_fresh(self, key: Any) -> bool:
        return self.get(key) is not None


_video_cache = _LRUCache(maxsize=64)
_NOJS_MISS_TTL = 600.0
_nojs_miss_cache = _LRUCache(maxsize=128)
_EXPIRE_PATH_RE = re.compile(r"/expire/(\d+)(?:/|$)")


def _is_nojs_miss(vid: str, codec_pref: str) -> bool:
    return _nojs_miss_cache.contains_fresh((vid, _norm_codec(codec_pref)))


def _record_nojs_miss(vid: str, codec_pref: str) -> None:
    if vid:
        _nojs_miss_cache.set((vid, _norm_codec(codec_pref)), True, _NOJS_MISS_TTL)


def _extract_earliest_expire(urls: list[str] | tuple[str, ...]) -> int | None:
    """Parse earliest UNIX `expire` timestamp from googlevideo.com URLs."""
    earliest: int | None = None
    for url in urls:
        if not url or "googlevideo.com" not in url:
            continue
        try:
            parsed = urllib.parse.urlparse(url)
            host = (parsed.hostname or "").lower()
            if not (host == "googlevideo.com" or host.endswith(".googlevideo.com")):
                continue
            qs = urllib.parse.parse_qs(parsed.query)
            raw_exp = (qs.get("expire") or [None])[0]
            if raw_exp is None:
                m = _EXPIRE_PATH_RE.search(parsed.path)
                if m:
                    raw_exp = m.group(1)
            if raw_exp is not None and str(raw_exp).isdigit():
                ts = int(raw_exp)
                if ts > 1_000_000_000:
                    if earliest is None or ts < earliest:
                        earliest = ts
        except Exception:
            continue
    return earliest


def _compute_expire_ttl(urls: list[str] | tuple[str, ...]) -> float:
    """Compute entry TTL from earliest googlevideo.com expire (10m margin, 5h cap)."""
    earliest = _extract_earliest_expire(urls)
    if earliest is None:
        return 180.0
    now = time.time()
    return float(min(max(earliest - now - 600.0, 60.0), 18000.0))


def _evict_video_cache(vid: str) -> None:
    """Evict all cached extraction, probe, MPD, and HLS entries for *vid*."""
    if not vid:
        return
    _video_cache.evict_where(lambda k, _v: isinstance(k, tuple) and len(k) >= 2 and k[1] == vid)
    cache_evict(f"hls:{vid}")


# ---------------------------------------------------------------------------
# Proxy token & URL boundary helpers
# ---------------------------------------------------------------------------
_HLS_ALLOWED_HOST_SUFFIXES = (
    "googlevideo.com",
    "youtube.com",
    "ytimg.com",
    "ggpht.com",
    "googleusercontent.com",
)
_SUBTITLE_ALLOWED_HOST_SUFFIXES = ("youtube.com", "google.com", "googlevideo.com")
_YOUTUBE_HOST_SUFFIXES = ("youtube.com",)


def _is_valid_http_url(url: str) -> bool:
    """Return True only for well-formed http/https URLs with a non-empty hostname and no control chars."""
    if not isinstance(url, str) or not url:
        return False
    if any(ch in url for ch in ("\r", "\n", "\x00")):
        return False
    try:
        parsed = urllib.parse.urlparse(url)
        return parsed.scheme.lower() in ("http", "https") and bool(parsed.hostname)
    except Exception:
        return False


def _host_matches_suffix(hostname: str | None, suffixes: tuple[str, ...]) -> bool:
    host = (hostname or "").strip().lower().rstrip(".")
    if not host:
        return False
    return any(host == s or host.endswith("." + s) for s in suffixes)


def _is_allowed_hls_host(hostname: str | None) -> bool:
    return _host_matches_suffix(hostname, _HLS_ALLOWED_HOST_SUFFIXES)


def _is_allowed_subtitle_host(hostname: str | None) -> bool:
    return _host_matches_suffix(hostname, _SUBTITLE_ALLOWED_HOST_SUFFIXES)


def _is_valid_youtube_channel_url(url: str) -> bool:
    if not _is_valid_http_url(url):
        return False
    try:
        parsed = urllib.parse.urlparse(url)
        if parsed.port not in (None, 80, 443):
            return False
        return _host_matches_suffix(parsed.hostname, _YOUTUBE_HOST_SUFFIXES)
    except Exception:
        return False


def _hls_sig(url: str) -> str:
    return hmac.new(_TOKEN_SECRET.encode("utf-8"), f"hls:{url}".encode("utf-8"), hashlib.sha256).hexdigest()[:24]


def _make_token(url: str) -> str:
    raw = f"{_TOKEN_SECRET}:{url}"
    return hashlib.sha256(raw.encode()).hexdigest()[:32]


def _verify_token(token: str, url: str) -> bool:
    return _make_token(url) == token


# We store url→token and token→url so the proxy can look up the real URL.
_LMT_PATH_RE = re.compile(r"/lmt/(\d+)(?:/|$)")
_ITAG_PATH_RE = re.compile(r"/itag/(\d+)(?:/|$)")

_proxy_map: dict[str, str] = {}  # token → url
_proxy_map_inv: dict[str, str] = {}  # url → token (for eviction)
_proxy_url_vid: dict[str, str] = {}  # url → video_id (for immediate 403/410 eviction)
_proxy_meta: dict[str, dict[str, str]] = {}  # token → {vid, itag, codec, lmt}
_proxy_map_lock = threading.Lock()


def _extract_url_digit_param(url: str, key: str, path_re: re.Pattern[str]) -> str:
    """Extract a numeric query parameter or path segment value from a URL."""
    if not url:
        return ""
    try:
        parsed = urllib.parse.urlparse(url)
        qs = urllib.parse.parse_qs(parsed.query)
        raw = (qs.get(key) or [None])[0]
        if raw is None:
            m = path_re.search(parsed.path)
            if m:
                raw = m.group(1)
        if raw is not None:
            val = str(raw).strip()
            if val.isdigit():
                return val
    except Exception:
        pass
    return ""


def _extract_lmt(url: str) -> str:
    """Extract numeric `lmt` timestamp from query (?lmt=...) or path (/lmt/<digits>/)."""
    return _extract_url_digit_param(url, "lmt", _LMT_PATH_RE)


def _extract_itag(url: str) -> str:
    """Extract numeric `itag` from query (?itag=...) or path (/itag/<digits>/)."""
    return _extract_url_digit_param(url, "itag", _ITAG_PATH_RE)


def register_proxy_url(
    url: str,
    vid: str | None = None,
    itag: str | int | None = None,
    codec: str = "auto",
    format_id: str | int | None = None,
) -> str:
    tok = _make_token(url)
    itag_str = _extract_itag(url) or (str(itag).strip() if itag not in (None, "") else "")
    fmt_id_str = (
        str(format_id).strip()
        if format_id not in (None, "")
        else (str(itag).strip() if itag not in (None, "") else "")
    )
    lmt = _extract_lmt(url)
    codec_norm = _norm_codec(codec)
    with _proxy_map_lock:
        _proxy_map[tok] = url
        _proxy_map_inv[url] = tok
        _proxy_meta[tok] = {
            "vid": vid or "",
            "itag": itag_str,
            "format_id": fmt_id_str,
            "codec": codec_norm,
            "lmt": lmt,
        }
        if vid:
            _proxy_url_vid[url] = vid
    return tok


def resolve_proxy_token(tok: str) -> str | None:
    with _proxy_map_lock:
        return _proxy_map.get(tok)


def resolve_proxy_meta(tok: str) -> dict[str, str] | None:
    with _proxy_map_lock:
        meta = _proxy_meta.get(tok)
        return dict(meta) if meta is not None else None


def update_proxy_token_url(tok: str, new_url: str, new_lmt: str) -> None:
    with _proxy_map_lock:
        _proxy_map[tok] = new_url
        _proxy_map_inv[new_url] = tok
        meta = _proxy_meta.get(tok)
        if meta is not None:
            meta["lmt"] = new_lmt
            if meta.get("vid"):
                _proxy_url_vid[new_url] = meta["vid"]


def _evict_proxy_cache_for_url(url: str) -> None:
    """Evict all cached entries for a video whose stream URL returned 403/410."""
    vids: set[str] = set()
    with _proxy_map_lock:
        mapped_vid = _proxy_url_vid.get(url)
        if mapped_vid:
            vids.add(mapped_vid)

    def _collect_and_match(k: Any, v: Any) -> bool:
        if isinstance(k, tuple) and len(k) >= 2 and k[0] == "info" and isinstance(v, dict):
            if any((fmt.get("url") or "") == url for fmt in v.get("formats", [])):
                vids.add(k[1])
                return True
        return False

    _video_cache.evict_where(_collect_and_match)
    url_hash = hashlib.sha256(url.encode()).hexdigest()
    _video_cache.evict_where(
        lambda k, _v: isinstance(k, tuple) and (
            (len(k) >= 2 and k[1] in vids)
            or (len(k) >= 3 and k[0] in ("mp4hdr", "webmhdr") and k[2] == url_hash)
        )
    )
    for v in vids:
        cache_evict(f"hls:{v}")
    try:
        _MEDIA_PREFETCH_CACHE.cancel_by_url(url)
    except NameError:
        pass


# ---------------------------------------------------------------------------
# Bounded 250 MB read-ahead media prefetch cache
# ---------------------------------------------------------------------------
class _StreamPrefetchState:
    """Tracks cached chunks and cancellation state for a single proxy token."""

    def __init__(self, tok: str, vid: str, url: str) -> None:
        self.tok = tok
        self.vid = vid
        self.url = url
        self.content_type = "application/octet-stream"
        self.total_size: int | None = None
        self.cursor = 0
        self.last_access = time.monotonic()
        self.chunks: dict[int, bytes] = {}
        self.in_flight: set[int] = set()
        self.cancel_event = threading.Event()
        self.generation = 0


class _MediaPrefetchCache:
    """Bounded read-ahead byte-range cache for /proxy media streams."""

    def __init__(
        self,
        max_bytes: int = PREFETCH_MAX_BYTES,
        chunk_bytes: int = PREFETCH_CHUNK_BYTES,
        max_ahead_chunks: int = 16,
        fetch_fn=None,
    ) -> None:
        self._max_bytes = max(0, int(max_bytes))
        self._chunk_bytes = max(4096, int(chunk_bytes))
        self._max_ahead_chunks = max(1, int(max_ahead_chunks))
        self._fetch_fn = fetch_fn or self._default_fetch_range
        self._lock = threading.Lock()
        self._streams: dict[str, _StreamPrefetchState] = {}
        self._active_vid = ""
        self._total_bytes = 0
        self._executor = ThreadPoolExecutor(
            max_workers=2,
            thread_name_prefix="lowtube-media-prefetch",
        )

    @property
    def total_bytes(self) -> int:
        with self._lock:
            return self._total_bytes

    @property
    def enabled(self) -> bool:
        return self._max_bytes > 0

    @staticmethod
    def parse_byte_range(range_hdr: str) -> tuple[int, int | None] | None:
        if not range_hdr:
            return None
        m = re.match(r"^\s*bytes=(\d+)-(\d*)\s*$", range_hdr, re.IGNORECASE)
        if not m:
            return None
        start = int(m.group(1))
        end = int(m.group(2)) if m.group(2) else None
        if end is not None and end < start:
            return None
        return start, end

    @staticmethod
    def parse_content_range_total(content_range: str) -> int | None:
        if not content_range:
            return None
        m = re.match(r"^\s*bytes\s+\d+-\d+/(\d+)\s*$", content_range, re.IGNORECASE)
        if not m:
            return None
        return int(m.group(1))

    @staticmethod
    def _default_fetch_range(
        url: str,
        start: int,
        end: int,
        cancel_event: threading.Event,
    ) -> tuple[int, dict[str, str], bytes] | None:
        if cancel_event.is_set() or not _is_valid_http_url(url):
            return None
        hdrs = {"User-Agent": "Mozilla/5.0", "Range": f"bytes={start}-{end}"}
        if _PREFETCH_POOL is not None:
            resp = None
            stream_done = False
            try:
                resp = _PREFETCH_POOL.request(
                    "GET",
                    url,
                    headers=hdrs,
                    preload_content=False,
                    redirect=True,
                )
                status = int(resp.status)
                r_hdrs = {str(k).lower(): str(v) for k, v in resp.headers.items()}
                if status not in (200, 206):
                    return status, r_hdrs, b""
                buf = bytearray()
                for part in resp.stream(PROXY_CHUNK, decode_content=False):
                    if cancel_event.is_set():
                        return None
                    buf.extend(part)
                    if len(buf) > (end - start + 1) + PROXY_CHUNK:
                        break
                stream_done = True
                return status, r_hdrs, bytes(buf)
            except Exception:
                return None
            finally:
                if resp is not None:
                    if not stream_done:
                        try:
                            resp.close()
                        except Exception:
                            pass
                    resp.release_conn()
        req = urllib.request.Request(url, headers=hdrs)
        try:
            with urllib.request.urlopen(req, timeout=10) as up:
                status = int(up.status)
                r_hdrs = {str(k).lower(): str(v) for k, v in up.headers.items()}
                if status not in (200, 206):
                    return status, r_hdrs, b""
                buf = bytearray()
                while not cancel_event.is_set():
                    part = up.read(PROXY_CHUNK)
                    if not part:
                        break
                    buf.extend(part)
                if cancel_event.is_set():
                    return None
                return status, r_hdrs, bytes(buf)
        except Exception:
            return None

    def _chunk_start_for(self, offset: int) -> int:
        return (offset // self._chunk_bytes) * self._chunk_bytes

    def _remove_chunk_locked(self, st: _StreamPrefetchState, c_start: int) -> None:
        data = st.chunks.pop(c_start, None)
        if data is not None:
            self._total_bytes = max(0, self._total_bytes - len(data))

    def _reset_stream_locked(self, st: _StreamPrefetchState, new_cursor: int | None = None) -> None:
        st.cancel_event.set()
        st.generation += 1
        st.cancel_event = threading.Event()
        st.in_flight.clear()
        for c_start in list(st.chunks.keys()):
            self._remove_chunk_locked(st, c_start)
        if new_cursor is not None:
            st.cursor = max(0, new_cursor)

    def _drop_stream_locked(self, tok: str) -> None:
        st = self._streams.pop(tok, None)
        if st is None:
            return
        self._reset_stream_locked(st)

    def _evict_behind_cursor_locked(self, st: _StreamPrefetchState) -> None:
        keep_floor = max(0, st.cursor - 2 * self._chunk_bytes)
        for c_start in list(st.chunks.keys()):
            c_len = len(st.chunks[c_start])
            if (c_start + c_len) <= keep_floor:
                self._remove_chunk_locked(st, c_start)

    def _enforce_cap_locked(self, needed_bytes: int, protect_tok: str) -> bool:
        if needed_bytes > self._max_bytes:
            return False
        if self._total_bytes + needed_bytes <= self._max_bytes:
            return True

        # 1. Evict behind-cursor chunks across all streams first
        for st in list(self._streams.values()):
            self._evict_behind_cursor_locked(st)
            if self._total_bytes + needed_bytes <= self._max_bytes:
                return True

        # 2. Evict LRU other streams' chunks (never starve active request token first)
        other_streams = sorted(
            (st for tok, st in self._streams.items() if tok != protect_tok),
            key=lambda s: s.last_access,
        )
        for st in other_streams:
            for c_start in sorted(st.chunks.keys()):
                self._remove_chunk_locked(st, c_start)
                if self._total_bytes + needed_bytes <= self._max_bytes:
                    return True

        # 3. Evict farthest-ahead chunks on the active stream if needed
        cur_st = self._streams.get(protect_tok)
        if cur_st is not None:
            for c_start in sorted(cur_st.chunks.keys(), reverse=True):
                self._remove_chunk_locked(cur_st, c_start)
                if self._total_bytes + needed_bytes <= self._max_bytes:
                    return True

        return (self._total_bytes + needed_bytes) <= self._max_bytes

    def _schedule_ahead_locked(self, st: _StreamPrefetchState, from_offset: int) -> None:
        if not self.enabled or not st.url:
            return
        if st.total_size is not None and from_offset >= st.total_size:
            return
        window_chunks = min(self._max_ahead_chunks, max(1, self._max_bytes // self._chunk_bytes))
        first_chunk = self._chunk_start_for(max(0, from_offset))
        to_submit: list[tuple[int, int, int, int, threading.Event]] = []
        for idx in range(window_chunks):
            c_start = first_chunk + idx * self._chunk_bytes
            if st.total_size is not None and c_start >= st.total_size:
                break
            c_end = c_start + self._chunk_bytes - 1
            if st.total_size is not None:
                c_end = min(c_end, st.total_size - 1)
            if c_start in st.chunks or c_start in st.in_flight:
                continue
            expected_len = c_end - c_start + 1
            if self._total_bytes + expected_len > self._max_bytes:
                # Try freeing behind-cursor or older streams, but do not evict closer chunks
                for s in list(self._streams.values()):
                    self._evict_behind_cursor_locked(s)
                if self._total_bytes + expected_len > self._max_bytes:
                    break
            st.in_flight.add(c_start)
            to_submit.append((st.generation, c_start, c_end, idx, st.cancel_event))

        for gen, c_start, c_end, _idx, cancel_ev in to_submit:
            self._submit_chunk_fetch(st.tok, st.url, gen, c_start, c_end, cancel_ev)

    def _submit_chunk_fetch(
        self,
        tok: str,
        url: str,
        gen: int,
        c_start: int,
        c_end: int,
        cancel_ev: threading.Event,
    ) -> None:
        def _worker() -> None:
            try:
                if cancel_ev.is_set():
                    return
                res = self._fetch_fn(url, c_start, c_end, cancel_ev)
                if cancel_ev.is_set() or res is None:
                    return
                status, r_hdrs, body = res
                if status not in (200, 206) or not body:
                    if status in (403, 410):
                        self.cancel_stream(tok)
                    return
                with self._lock:
                    st = self._streams.get(tok)
                    if st is None or st.generation != gen or cancel_ev.is_set():
                        return
                    if st.url != url:
                        return
                    if not self._enforce_cap_locked(len(body), tok):
                        return
                    if c_start in st.chunks:
                        self._remove_chunk_locked(st, c_start)
                    st.chunks[c_start] = body
                    self._total_bytes += len(body)
                    ct = r_hdrs.get("content-type")
                    if ct:
                        st.content_type = ct
                    total = self.parse_content_range_total(r_hdrs.get("content-range", ""))
                    if total is not None:
                        st.total_size = total
            finally:
                with self._lock:
                    st = self._streams.get(tok)
                    if st is not None and st.generation == gen:
                        st.in_flight.discard(c_start)

        try:
            self._executor.submit(_worker)
        except Exception:
            with self._lock:
                st = self._streams.get(tok)
                if st is not None and st.generation == gen:
                    st.in_flight.discard(c_start)

    def on_request_start(self, tok: str, vid: str, url: str, start: int, end: int) -> None:
        if not self.enabled:
            return
        with self._lock:
            now = time.monotonic()
            # Clean eviction on video switch
            if vid:
                if self._active_vid and self._active_vid != vid:
                    for other_tok, other_st in list(self._streams.items()):
                        if other_st.vid != vid:
                            self._drop_stream_locked(other_tok)
                self._active_vid = vid

            st = self._streams.get(tok)
            if st is None:
                st = _StreamPrefetchState(tok, vid, url)
                st.cursor = start
                st.last_access = now
                self._streams[tok] = st
                return

            st.last_access = now
            if st.url != url or (vid and st.vid and st.vid != vid):
                st.vid = vid or st.vid
                st.url = url
                self._reset_stream_locked(st, start)
                return

            # Distant seek outside prefetch window -> cancel & free immediately
            win_low = max(0, st.cursor - 2 * self._chunk_bytes)
            win_high = st.cursor + self._max_ahead_chunks * self._chunk_bytes
            if start < win_low or start > win_high:
                self._reset_stream_locked(st, start)

    def get_cached_range(self, tok: str, start: int, end: int) -> tuple[bytes, str, int | None] | None:
        if not self.enabled or end < start:
            return None
        with self._lock:
            st = self._streams.get(tok)
            if st is None:
                return None
            st.last_access = time.monotonic()
            first_c = self._chunk_start_for(start)
            last_c = self._chunk_start_for(end)
            parts: list[bytes] = []
            c_pos = first_c
            while c_pos <= last_c:
                chunk = st.chunks.get(c_pos)
                if chunk is None:
                    return None
                slice_s = max(0, start - c_pos)
                slice_e = min(len(chunk), end - c_pos + 1)
                if slice_e <= slice_s:
                    return None
                parts.append(chunk[slice_s:slice_e])
                c_pos += self._chunk_bytes
            payload = b"".join(parts)
            if len(payload) != (end - start + 1):
                return None
            st.cursor = max(st.cursor, end + 1)
            self._evict_behind_cursor_locked(st)
            self._schedule_ahead_locked(st, end + 1)
            return payload, st.content_type, st.total_size

    def record_upstream_and_schedule(
        self,
        tok: str,
        vid: str,
        url: str,
        next_offset: int,
        content_type: str,
        total_size: int | None,
    ) -> None:
        if not self.enabled:
            return
        with self._lock:
            st = self._streams.get(tok)
            if st is None:
                st = _StreamPrefetchState(tok, vid, url)
                self._streams[tok] = st
            st.last_access = time.monotonic()
            if vid:
                st.vid = vid
            st.url = url
            if content_type:
                st.content_type = content_type
            if total_size is not None:
                st.total_size = total_size
            st.cursor = max(0, next_offset)
            self._evict_behind_cursor_locked(st)
            self._schedule_ahead_locked(st, next_offset)

    def cancel_stream(self, tok: str) -> None:
        with self._lock:
            self._drop_stream_locked(tok)

    def cancel_by_url(self, url: str) -> None:
        with self._lock:
            for tok, st in list(self._streams.items()):
                if st.url == url:
                    self._drop_stream_locked(tok)

    def clear(self) -> None:
        with self._lock:
            for tok in list(self._streams.keys()):
                self._drop_stream_locked(tok)
            self._active_vid = ""
            self._total_bytes = 0


_MEDIA_PREFETCH_CACHE = _MediaPrefetchCache()


# ---------------------------------------------------------------------------
# urllib3 helpers (Change 2)
# ---------------------------------------------------------------------------
def _pool_get(
    url: str,
    headers: dict,
    preload_content: bool = True,
    timeout: Any = None,
):
    """Make a GET via urllib3 pool if available, else fall back to urllib.request."""
    if _POOL is not None:
        kwargs: dict[str, Any] = {
            "headers": headers,
            "preload_content": preload_content,
            "redirect": True,
        }
        if timeout is not None:
            kwargs["timeout"] = timeout
        return _POOL.request("GET", url, **kwargs)
    return None  # caller must use urllib.request fallback


def _http_get(
    url: str,
    *,
    headers: dict[str, str] | None = None,
    connect_timeout: float = 3.0,
    read_timeout: float = 5.0,
    redirect_validator=None,
) -> tuple[int, dict[str, str], bytes]:
    """Perform a cookie-free GET via _POOL (or urllib.request), returning (status, headers_lower, body)."""
    if not _is_valid_http_url(url):
        raise ValueError("Invalid HTTP URL")
    hdrs = dict(headers or {})
    hdrs.setdefault("User-Agent", "Mozilla/5.0")
    cur_url = url
    if _POOL is not None:
        for _hop in range(4):
            resp = _POOL.request(
                "GET",
                cur_url,
                headers=hdrs,
                preload_content=(redirect_validator is None),
                redirect=(redirect_validator is None),
                timeout=urllib3.Timeout(connect=connect_timeout, read=read_timeout),
            )
            try:
                status = int(resp.status)
                resp_hdrs = {str(k).lower(): str(v) for k, v in resp.headers.items()}
                if redirect_validator is not None and status in (301, 302, 303, 307, 308):
                    loc = resp_hdrs.get("location", "").strip()
                    if not loc:
                        return status, resp_hdrs, b""
                    next_url = urllib.parse.urljoin(cur_url, loc)
                    if not redirect_validator(next_url):
                        raise ValueError("Disallowed redirect target")
                    cur_url = next_url
                    continue
                body = bytes(resp.data or b"") if redirect_validator is None else resp.read()
                return status, resp_hdrs, body
            finally:
                if redirect_validator is not None:
                    try:
                        resp.close()
                    except Exception:
                        pass
                    resp.release_conn()
        raise ValueError("Too many redirects")

    class _ValidatingRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, hdrs_in, newurl):
            if redirect_validator is not None and not redirect_validator(newurl):
                raise ValueError("Disallowed redirect target")
            return super().redirect_request(req, fp, code, msg, hdrs_in, newurl)

    opener = urllib.request.build_opener(_ValidatingRedirect())
    req = urllib.request.Request(url, headers=hdrs)
    total_timeout = max(connect_timeout + read_timeout, 1.0)
    try:
        with opener.open(req, timeout=total_timeout) as resp:
            resp_hdrs = {str(k).lower(): str(v) for k, v in resp.headers.items()}
            return int(resp.status), resp_hdrs, resp.read()
    except urllib.error.HTTPError as exc:
        body = b""
        try:
            body = exc.read()
        except Exception:
            pass
        resp_hdrs = {str(k).lower(): str(v) for k, v in (exc.headers.items() if exc.headers else [])}
        return int(exc.code), resp_hdrs, body


def _http_get_bytes(
    url: str,
    *,
    headers: dict[str, str] | None = None,
    connect_timeout: float = 3.0,
    read_timeout: float = 5.0,
) -> tuple[int, bytes]:
    """Perform a GET using _POOL (or urllib.request) returning (status_code, body_bytes)."""
    hdrs = dict(headers or {})
    hdrs.setdefault("User-Agent", "Mozilla/5.0")
    if _POOL is not None:
        resp = _POOL.request(
            "GET",
            url,
            headers=hdrs,
            preload_content=True,
            redirect=True,
            timeout=urllib3.Timeout(connect=connect_timeout, read=read_timeout),
        )
        return int(resp.status), bytes(resp.data or b"")

    req = urllib.request.Request(url, headers=hdrs)
    total_timeout = max(connect_timeout + read_timeout, 1.0)
    try:
        with urllib.request.urlopen(req, timeout=total_timeout) as resp:
            return int(resp.status), resp.read()
    except urllib.error.HTTPError as exc:
        body = b""
        try:
            body = exc.read()
        except Exception:
            pass
        return int(exc.code), body


# ---------------------------------------------------------------------------
# yt-dlp helpers
# ---------------------------------------------------------------------------
_YDL_OPTS_BASE: dict[str, Any] = {
    "quiet":        True,
    "no_warnings":  True,
    "ffmpeg_location": _FFMPEG_DIR,
    "source_address": "0.0.0.0",   # Change 3: force IPv4
}

# Prefer ISOBMFF/MP4 container for both tracks (Tizen 9 + DASH SegmentBase)
# Video: AV1-mp4 > VP9-mp4 > AVC-mp4 > any mp4 ≤2160p
# Audio: m4a (AAC) preferred for maximum Tizen compatibility
_FORMAT_SELECTOR = (
    "(bestvideo[ext=mp4][vcodec^=av01][height<=2160]/"
    "bestvideo[ext=mp4][vcodec^=vp9][height<=2160]/"
    "bestvideo[ext=mp4][vcodec^=vp09][height<=2160]/"
    "bestvideo[vcodec^=vp09][height<=2160]/"
    "bestvideo[vcodec^=vp9][height<=2160]/"
    "bestvideo[ext=mp4][vcodec^=avc1][height<=2160]/"
    "bestvideo[ext=mp4][height<=2160]/"
    "bestvideo[vcodec^=av01][height<=2160]/"
    "bestvideo[height<=2160]/bestvideo)"
    "+(bestaudio[ext=m4a]/bestaudio[ext=mp4]/bestaudio)"
    "/best"
)


_COOKIE_OPTS: dict[str, Any] = {}
ACCOUNT_INFO: dict[str, Any] = {
    "enabled": False,
    "source":  "none",
    "label":   "Anonymous",
}

_COOKIE_CTRL_RE = re.compile(r"[\x00-\x08\x0b-\x1f\x7f]")
_ALLOWED_COOKIE_DOMAINS = (".youtube.com", "youtube.com", ".google.com", "google.com")
_PRIMARY_LOGIN_COOKIES = frozenset({"SAPISID", "__Secure-3PAPISID"})
_SESSION_COOKIES = frozenset({"__Secure-3PSID", "LOGIN_INFO"})
_AUTH_EXPIRY_MARKERS = _PRIMARY_LOGIN_COOKIES | _SESSION_COOKIES

_auth_status_lock = threading.Lock()
_auth_fail_count: int = 0
_last_auth_error: str = ""
_cookie_earliest_expiry: int | None = None
_cookies_upload_lock = threading.Lock()


def _record_auth_success() -> None:
    global _auth_fail_count, _last_auth_error
    with _auth_status_lock:
        _auth_fail_count = 0
        _last_auth_error = ""


def _record_auth_failure(err: str) -> None:
    global _auth_fail_count, _last_auth_error
    with _auth_status_lock:
        _auth_fail_count += 1
        _last_auth_error = str(err or "Authentication failed")[:500]


def _is_allowed_cookie_domain(domain: str) -> bool:
    d = (domain or "").strip().lower()
    return (
        d == "youtube.com"
        or d.endswith(".youtube.com")
        or d == "google.com"
        or d.endswith(".google.com")
    )


def _cookie_domain_rank(domain: str) -> int:
    d = (domain or "").strip().lower()
    if d == ".youtube.com":
        return 4
    if d == "youtube.com" or d.endswith(".youtube.com"):
        return 3
    if d == ".google.com":
        return 2
    if d == "google.com" or d.endswith(".google.com"):
        return 1
    return 0


def _sanitize_and_validate_cookies(raw_text: str) -> dict[str, Any]:
    """Sanitize Netscape cookies.txt, keep YouTube/Google domains, and validate markers."""
    text = (raw_text or "").lstrip("\ufeff")
    stripped = text.lstrip()
    if not stripped:
        raise ValueError("Empty cookies payload")
    if stripped.startswith(("[", "{")):
        raise ValueError(
            "JSON cookie exports are not supported; export Netscape cookies.txt format."
        )

    text = text.replace("\r\n", "\n").replace("\r", "\n")
    text = _COOKIE_CTRL_RE.sub("", text)

    kept_by_key: dict[tuple[str, str], dict[str, Any]] = {}
    for raw_line in text.split("\n"):
        line = raw_line.strip("\n")
        if not line.strip():
            continue
        if line.startswith("#HttpOnly_"):
            line = line[len("#HttpOnly_"):]
        elif line.lstrip().startswith("#"):
            continue

        parts = line.split("\t")
        if len(parts) < 6:
            continue
        if len(parts) == 6:
            parts.append("")
        elif len(parts) > 7:
            parts = parts[:6] + ["\t".join(parts[6:])]

        domain = parts[0].strip().lower()
        if not _is_allowed_cookie_domain(domain):
            continue

        flag = "TRUE" if domain.startswith(".") else "FALSE"
        path = parts[2].strip() or "/"
        secure = "TRUE" if parts[3].strip().upper() == "TRUE" else "FALSE"
        raw_exp = parts[4].strip()
        try:
            exp_int = max(0, int(float(raw_exp))) if raw_exp else 0
        except (ValueError, OverflowError):
            continue
        name = parts[5].strip()
        value = parts[6].strip()
        if not name:
            continue

        entry = {
            "domain": domain,
            "flag": flag,
            "path": path,
            "secure": secure,
            "expiry": exp_int,
            "name": name,
            "value": value,
            "rank": _cookie_domain_rank(domain),
        }
        dedup_key = (name, path)
        prev = kept_by_key.get(dedup_key)
        if prev is None or (entry["rank"], entry["expiry"]) > (prev["rank"], prev["expiry"]):
            kept_by_key[dedup_key] = entry

    kept = list(kept_by_key.values())
    if not kept:
        raise ValueError("No valid YouTube or Google cookies found in Netscape cookies.txt")

    lines = ["# Netscape HTTP Cookie File"]
    for c in kept:
        lines.append(
            "\t".join(
                (
                    c["domain"],
                    c["flag"],
                    c["path"],
                    c["secure"],
                    str(c["expiry"]),
                    c["name"],
                    c["value"],
                )
            )
        )
    sanitized_text = "\n".join(lines) + "\n"

    tmp_path = ""
    try:
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding="utf-8",
            suffix=".txt",
            delete=False,
        ) as tf:
            tf.write(sanitized_text)
            tmp_path = tf.name
        jar = http.cookiejar.MozillaCookieJar()
        jar.load(tmp_path, ignore_discard=True, ignore_expires=True)
    except Exception as exc:
        raise ValueError(f"Invalid Netscape cookies.txt structure: {exc}") from exc
    finally:
        if tmp_path and os.path.exists(tmp_path):
            try:
                os.unlink(tmp_path)
            except Exception:
                pass

    now_ts = int(time.time())
    has_primary = any(
        c["name"] in _PRIMARY_LOGIN_COOKIES and (c["expiry"] == 0 or c["expiry"] > now_ts)
        for c in kept
    )
    has_session = any(
        c["name"] in _SESSION_COOKIES and (c["expiry"] == 0 or c["expiry"] > now_ts)
        for c in kept
    )
    if not has_primary or not has_session:
        missing: list[str] = []
        if not has_primary:
            missing.append("SAPISID or __Secure-3PAPISID")
        if not has_session:
            missing.append("__Secure-3PSID or LOGIN_INFO")
        raise ValueError(
            "Missing or expired required YouTube login cookie(s): " + ", ".join(missing)
        )

    auth_expiries = [
        c["expiry"]
        for c in kept
        if c["name"] in _AUTH_EXPIRY_MARKERS and c["expiry"] > 0
    ]
    earliest_expiry = min(auth_expiries) if auth_expiries else None

    return {
        "sanitized_text": sanitized_text,
        "cookie_count": len(kept),
        "earliest_expiry": earliest_expiry,
    }


def _inspect_cookie_file_expiry(path: str) -> int | None:
    """Return earliest positive expiry among auth marker cookies in *path*, or None."""
    try:
        with open(path, "r", encoding="utf-8", errors="replace") as fh:
            raw = fh.read(_MAX_COOKIES_UPLOAD_BYTES + 1)
    except Exception:
        return None
    expiries: list[int] = []
    for raw_line in raw.replace("\r\n", "\n").split("\n"):
        line = raw_line
        if line.startswith("#HttpOnly_"):
            line = line[len("#HttpOnly_"):]
        elif not line.strip() or line.lstrip().startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 6:
            continue
        domain = parts[0].strip().lower()
        if not _is_allowed_cookie_domain(domain):
            continue
        name = parts[5].strip()
        if name not in _AUTH_EXPIRY_MARKERS:
            continue
        try:
            exp_int = int(float(parts[4].strip()))
            if exp_int > 0:
                expiries.append(exp_int)
        except (ValueError, OverflowError):
            continue
    return min(expiries) if expiries else None


def _check_cookie_file_basic(path: str) -> bool:
    """Quick structural validation for managed cookies.txt on startup."""
    try:
        if not os.path.isfile(path):
            return False
        size = os.path.getsize(path)
        if size <= 0 or size > _MAX_COOKIES_UPLOAD_BYTES:
            return False
        with open(path, "r", encoding="utf-8", errors="replace") as fh:
            raw = fh.read(_MAX_COOKIES_UPLOAD_BYTES)
        _sanitize_and_validate_cookies(raw)
        return True
    except Exception:
        return False


def _smoke_test_cookies_file(staging_path: str) -> None:
    """Run an isolated yt-dlp :ytsubs (fallback :ytrec) smoke test against *staging_path*."""
    opts = dict(_YDL_OPTS_BASE)
    opts.pop("js_runtimes", None)
    opts["cookiefile"] = staging_path
    opts["extract_flat"] = True
    opts["playlist_items"] = "1-3"
    opts["playlistend"] = 3

    ydl = yt_dlp.YoutubeDL(opts)
    try:
        ydl.save_cookies = lambda: None  # type: ignore[method-assign]
        jar = getattr(ydl, "cookiejar", None)
        if jar is not None and hasattr(jar, "save"):
            jar.save = lambda *a, **kw: None  # type: ignore[method-assign]
    except Exception:
        pass

    try:
        entries: list[Any] = []
        last_exc: Exception | None = None
        for target in (":ytsubs", ":ytrec"):
            try:
                info = ydl.extract_info(target, download=False)
                raw_entries = (info or {}).get("entries") or []
                entries = list(itertools.islice(raw_entries, 3))
                if entries:
                    return
            except Exception as exc:
                last_exc = exc
        if last_exc is not None:
            raise last_exc
        raise RuntimeError("Cookie smoke test failed: no feed entries returned for :ytsubs or :ytrec")
    finally:
        close_fn = getattr(ydl, "close", None)
        if callable(close_fn):
            try:
                close_fn()
            except Exception:
                pass


def upload_managed_cookies(raw_text: str) -> dict[str, Any]:
    """Validate, smoke-test in staging, and atomically activate MANAGED_COOKIES_PATH."""
    global _cookie_earliest_expiry
    validated = _sanitize_and_validate_cookies(raw_text)
    staging_path = MANAGED_COOKIES_PATH + ".staging"

    with _cookies_upload_lock:
        target_dir = os.path.dirname(os.path.abspath(MANAGED_COOKIES_PATH))
        if target_dir and not os.path.isdir(target_dir):
            os.makedirs(target_dir, exist_ok=True)
        try:
            with open(staging_path, "w", encoding="utf-8", newline="\n") as fh:
                fh.write(validated["sanitized_text"])
            if not _IS_WIN:
                os.chmod(staging_path, 0o600)

            try:
                _smoke_test_cookies_file(staging_path)
            except Exception as exc:
                raise RuntimeError(f"Cookie smoke test failed: {exc}") from exc

            os.replace(staging_path, MANAGED_COOKIES_PATH)
            _set_account_cookies(MANAGED_COOKIES_PATH)
            with _auth_status_lock:
                _cookie_earliest_expiry = validated["earliest_expiry"]
            _record_auth_success()

            return {
                "ok": True,
                "label": ACCOUNT_INFO["label"],
                "cookie_count": validated["cookie_count"],
                "earliest_expiry": validated["earliest_expiry"],
            }
        finally:
            if os.path.exists(staging_path):
                try:
                    os.unlink(staging_path)
                except Exception:
                    pass


def clear_managed_cookies() -> dict[str, Any]:
    """Delete MANAGED_COOKIES_PATH if present and reset account state cleanly."""
    with _cookies_upload_lock:
        if os.path.exists(MANAGED_COOKIES_PATH):
            try:
                os.unlink(MANAGED_COOKIES_PATH)
            except OSError:
                pass
        _set_account_none()
        return {"ok": True, "enabled": False}


def get_auth_status() -> dict[str, Any]:
    """Return current authentication & cookie expiry health plus RSS summary."""
    enabled = bool(ACCOUNT_INFO.get("enabled"))
    source = str(ACCOUNT_INFO.get("source") or "none")
    label = str(ACCOUNT_INFO.get("label") or "Anonymous")

    cookie_age_s: int | None = None
    earliest_expiry: int | None = None
    expires_in_s: int | None = None

    with _auth_status_lock:
        fail_count = int(_auth_fail_count)
        last_err = str(_last_auth_error or "")
        cached_expiry = _cookie_earliest_expiry

    if enabled and source == "cookies":
        cpath = str(_COOKIE_OPTS.get("cookiefile") or MANAGED_COOKIES_PATH)
        if os.path.isfile(cpath):
            try:
                cookie_age_s = max(0, int(time.time() - os.path.getmtime(cpath)))
            except OSError:
                cookie_age_s = None
            earliest_expiry = cached_expiry if cached_expiry is not None else _inspect_cookie_file_expiry(cpath)
            if earliest_expiry is not None:
                expires_in_s = int(earliest_expiry - int(time.time()))

    return {
        "enabled": enabled,
        "source": source,
        "label": label,
        "cookie_age_s": cookie_age_s,
        "earliest_expiry": earliest_expiry,
        "expires_in_s": expires_in_s,
        "auth_fail_count": fail_count,
        "last_error": last_err,
        "rss_channels": get_db().rss_channel_count(),
        "rss_circuit_open": _rss_circuit_status()[0],
    }


def _firefox_base_dir() -> str:
    if _IS_WIN:
        appdata = os.environ.get("APPDATA") or os.path.expanduser(r"~\AppData\Roaming")
        return os.path.join(appdata, "Mozilla", "Firefox")
    return os.path.expanduser("~/.mozilla/firefox")


def discover_firefox_profiles() -> list[tuple[str, str]]:
    """Return [(profile_name, full_path)] for Firefox profiles containing cookies.sqlite."""
    base_dir = _firefox_base_dir()
    ini_path = os.path.join(base_dir, "profiles.ini")
    if not os.path.isfile(ini_path):
        return []
    cp = configparser.RawConfigParser()
    try:
        cp.read(ini_path, encoding="utf-8")
    except Exception:
        return []
    profiles: list[tuple[str, str]] = []
    for section in cp.sections():
        if not section.startswith("Profile"):
            continue
        rel_path = cp.get(section, "Path", fallback="").strip()
        if not rel_path:
            continue
        is_rel = cp.get(section, "IsRelative", fallback="1").strip() == "1"
        full_path = os.path.normpath(
            os.path.join(base_dir, rel_path) if is_rel else rel_path
        )
        if os.path.isfile(os.path.join(full_path, "cookies.sqlite")):
            name = cp.get(section, "Name", fallback=os.path.basename(full_path)).strip()
            profiles.append((name, full_path))
    return profiles


def _clear_feed_mem_cache() -> None:
    if "_feed_mem_cache" in globals() and "_feed_cache_lock" in globals():
        with _feed_cache_lock:
            _feed_mem_cache.clear()


def _set_account_none() -> None:
    global _cookie_earliest_expiry
    _COOKIE_OPTS.clear()
    ACCOUNT_INFO.update({"enabled": False, "source": "none", "label": "Anonymous"})
    with _auth_status_lock:
        _cookie_earliest_expiry = None
    _record_auth_success()
    _close_all_ydl_lanes()
    _clear_feed_mem_cache()


def _set_account_firefox(name: str, full_path: str) -> None:
    global _cookie_earliest_expiry
    _COOKIE_OPTS.clear()
    _COOKIE_OPTS["cookiesfrombrowser"] = ("firefox", full_path, None, None)
    ACCOUNT_INFO.update({"enabled": True, "source": "firefox", "label": name})
    with _auth_status_lock:
        _cookie_earliest_expiry = None
    _record_auth_success()
    _close_all_ydl_lanes()
    _clear_feed_mem_cache()


def _set_account_cookies(path: str) -> None:
    global _cookie_earliest_expiry
    _COOKIE_OPTS.clear()
    _COOKIE_OPTS["cookiefile"] = path
    ACCOUNT_INFO.update({"enabled": True, "source": "cookies", "label": os.path.basename(path)})
    exp = _inspect_cookie_file_expiry(path)
    with _auth_status_lock:
        _cookie_earliest_expiry = exp
    _record_auth_success()
    _close_all_ydl_lanes()
    _clear_feed_mem_cache()


def configure_account(args: argparse.Namespace) -> None:
    """Resolve account / cookie source from CLI flags, managed cookies.txt, or prompt."""
    if args.no_account:
        _set_account_none()
        return

    if args.firefox_profile:
        target = args.firefox_profile.strip()
        profiles = discover_firefox_profiles()
        matched = next(
            ((n, p) for n, p in profiles if n == target or os.path.normpath(p) == os.path.normpath(target)),
            None,
        )
        if matched is None:
            matched = next(
                ((n, p) for n, p in profiles if n.lower() == target.lower() or os.path.basename(p) == target),
                None,
            )
        if matched is not None:
            _set_account_firefox(matched[0], matched[1])
            return
        if os.path.isdir(target):
            full = os.path.abspath(target)
            _set_account_firefox(os.path.basename(full) or full, full)
            return
        sys.exit(f"Error: Firefox profile not found: {target}")

    if args.cookies:
        cpath = os.path.abspath(args.cookies)
        if not os.path.isfile(cpath):
            sys.exit(f"Error: cookies file not found: {cpath}")
        _set_account_cookies(cpath)
        return

    if os.path.isfile(MANAGED_COOKIES_PATH) and _check_cookie_file_basic(MANAGED_COOKIES_PATH):
        _set_account_cookies(MANAGED_COOKIES_PATH)
        return

    if not sys.stdin.isatty():
        _set_account_none()
        return

    profiles = discover_firefox_profiles()
    local_cookies = os.path.join(_HERE, "cookies.txt")
    has_cookies_txt = os.path.isfile(local_cookies)

    if not profiles and not has_cookies_txt:
        _set_account_none()
        return

    print("\nSelect YouTube account cookies:")
    print("  [0] Anonymous (no account)")
    for idx, (name, full_path) in enumerate(profiles, start=1):
        folder = os.path.basename(full_path)
        print(f"  [{idx}] Firefox: {name} ({folder})")
    if has_cookies_txt:
        print("  [C] Local cookies.txt")

    while True:
        try:
            choice = input("Choice [0]: ").strip()
        except (EOFError, KeyboardInterrupt):
            print()
            _set_account_none()
            return

        if choice == "" or choice == "0":
            _set_account_none()
            return
        if has_cookies_txt and choice.lower() == "c":
            _set_account_cookies(local_cookies)
            return
        if choice.isdigit():
            idx = int(choice)
            if 1 <= idx <= len(profiles):
                _set_account_firefox(profiles[idx - 1][0], profiles[idx - 1][1])
                return
        print("Invalid selection, try again.")


_COOKIE_RETRY_MARKERS = (
    "sign in",
    "signin",
    "log in",
    "login",
    "age",
    "unavailable",
    "private",
    "members",
    "cookies",
)


def _should_retry_with_cookies(exc: Exception) -> bool:
    msg = str(exc).lower()
    return any(marker in msg for marker in _COOKIE_RETRY_MARKERS)


_YDL_LANE_MAX_CALLS = 150
_YDL_LANE_MAX_AGE = 21600.0  # 6 hours


class _YdlLane:
    """Lock-serialized, long-lived YoutubeDL lane with automatic recycling."""

    def __init__(
        self,
        name: str,
        opts_factory,
        *,
        lock: threading.Lock | threading.Semaphore | None = None,
        is_auth: bool = False,
        max_calls: int = _YDL_LANE_MAX_CALLS,
        max_age: float = _YDL_LANE_MAX_AGE,
    ) -> None:
        self.name = name
        self._opts_factory = opts_factory
        self._lock = lock if lock is not None else threading.Lock()
        self._is_auth = is_auth
        self._max_calls = max_calls
        self._max_age = max_age
        self._ydl: yt_dlp.YoutubeDL | None = None
        self._calls = 0
        self._created_at = 0.0
        self._opts_sig: Any = None

    def _close_unlocked(self) -> None:
        if self._ydl is not None:
            try:
                self._ydl.close()
            except Exception:
                pass
            finally:
                self._ydl = None
                self._calls = 0
                self._created_at = 0.0
                self._opts_sig = None

    def _ensure_unlocked(self) -> yt_dlp.YoutubeDL:
        opts, sig = self._opts_factory()
        now = time.monotonic()
        expired = (
            self._ydl is None
            or self._calls >= self._max_calls
            or (now - self._created_at) >= self._max_age
            or self._opts_sig != sig
        )
        if expired:
            self._close_unlocked()
            ydl = yt_dlp.YoutubeDL(opts)
            if self._is_auth and "cookiefile" in opts:
                ydl.save_cookies = lambda: None  # type: ignore[method-assign]
                try:
                    jar = ydl.cookiejar
                    if hasattr(jar, "save"):
                        jar.save = lambda *a, **kw: None  # type: ignore[method-assign]
                except Exception:
                    pass
            self._ydl = ydl
            self._calls = 0
            self._created_at = time.monotonic()
            self._opts_sig = sig
        return self._ydl  # type: ignore[return-value]

    def extract_info(
        self,
        url: str,
        *,
        ie_key: str | None = None,
        param_overrides: dict[str, Any] | None = None,
    ) -> Any:
        with self._lock:
            ydl = self._ensure_unlocked()
            self._calls += 1
            saved_params: dict[str, Any] = {}
            sentinel = object()
            if param_overrides:
                for k, v in param_overrides.items():
                    saved_params[k] = ydl.params.get(k, sentinel)
                    ydl.params[k] = v
            try:
                if ie_key is not None:
                    return ydl.extract_info(url, download=False, ie_key=ie_key)
                return ydl.extract_info(url, download=False)
            finally:
                if saved_params:
                    for k, orig in saved_params.items():
                        if orig is sentinel:
                            ydl.params.pop(k, None)
                        else:
                            ydl.params[k] = orig
                if (
                    self._calls >= self._max_calls
                    or (time.monotonic() - self._created_at) >= self._max_age
                ):
                    self._close_unlocked()

    def close(self) -> None:
        with self._lock:
            self._close_unlocked()


def _guest_fast_opts() -> tuple[dict[str, Any], tuple[Any, ...]]:
    opts = dict(_YDL_OPTS_BASE)
    opts.pop("js_runtimes", None)
    opts["format"] = _FORMAT_SELECTOR
    opts["js_runtimes"] = {}
    opts["extractor_args"] = {"youtube": {"player_client": ["visionos"]}}
    return opts, ("guest_fast", _FFMPEG_DIR)


def _guest_js_opts() -> tuple[dict[str, Any], tuple[Any, ...]]:
    opts = dict(_YDL_OPTS_BASE)
    opts["format"] = _FORMAT_SELECTOR
    opts["js_runtimes"] = dict(_FALLBACK_JS_RUNTIME) if _FALLBACK_JS_RUNTIME is not None else {}
    rt_sig = json.dumps(_FALLBACK_JS_RUNTIME, sort_keys=True) if _FALLBACK_JS_RUNTIME else ""
    return opts, ("guest_js", _FFMPEG_DIR, rt_sig)


def _auth_opts() -> tuple[dict[str, Any], tuple[Any, ...]]:
    opts = dict(_YDL_OPTS_BASE)
    opts.pop("js_runtimes", None)
    if _COOKIE_OPTS:
        opts.update(_COOKIE_OPTS)
    opts["extract_flat"] = "in_playlist"
    opts["playlistend"] = 60
    cookie_sig = json.dumps(_COOKIE_OPTS, sort_keys=True, default=str) if _COOKIE_OPTS else ""
    return opts, ("auth", _FFMPEG_DIR, cookie_sig)


guest_fast_ydl = _YdlLane("guest_fast", _guest_fast_opts, lock=threading.Lock(), is_auth=False)
guest_js_ydl = _YdlLane("guest_js", _guest_js_opts, lock=threading.Semaphore(1), is_auth=False)
auth_ydl = _YdlLane("auth", _auth_opts, lock=threading.Lock(), is_auth=True)


def _close_all_ydl_lanes() -> None:
    for lane in (guest_fast_ydl, guest_js_ydl, auth_ydl):
        lane.close()


atexit.register(_close_all_ydl_lanes)


def _ydl(extra: dict | None = None, *, use_cookies: bool = False) -> yt_dlp.YoutubeDL:
    opts = dict(_YDL_OPTS_BASE)
    if use_cookies and _COOKIE_OPTS:
        opts.update(_COOKIE_OPTS)
    if extra:
        opts.update(extra)
    return yt_dlp.YoutubeDL(opts)


_CODECS = ("auto", "av1", "vp9", "h264")


def _norm_codec(c: str | None) -> str:
    c = (c or "auto").strip().lower()
    return c if c in _CODECS else "auto"


def _qs_codec(qs: dict) -> str:
    return _norm_codec((qs.get("codec") or [""])[0])


def _qs_max_fps(qs: dict) -> float | None:
    raw = (qs.get("max_fps") or [""])[0].strip()
    if not raw:
        return None
    try:
        val = float(raw)
        if math.isfinite(val) and 0 < val < 1000:
            return float(int(val)) if val.is_integer() else val
    except (TypeError, ValueError):
        pass
    return None


def _is_av1_vcodec(vc: str) -> bool:
    return (vc or "").lower().startswith("av01")


def _is_vp9_vcodec(vc: str) -> bool:
    return (vc or "").lower().startswith(("vp09", "vp9"))


def _is_h264_vcodec(vc: str) -> bool:
    return (vc or "").lower().startswith(("avc1", "h264"))


def _is_legacy_ua(ua: str) -> bool:
    u = ua or ""
    m = _CHROME_VER_RE.search(u)
    chromium_ver = int(m.group(1)) if m else None
    is_legacy_tv_ua = bool(
        re.search(r"Tizen|SMART-TV|Web0S|webOS|NetCast|Maple", u, re.IGNORECASE)
    )
    return (
        (chromium_ver is not None and chromium_ver < 90)
        or (chromium_ver is None and is_legacy_tv_ua)
    )


def _norm_alang(a: str | None) -> str:
    val = (a or "").strip().lower()
    return "orig" if val in ("", "orig", "original") else val


def _qs_alang(qs: dict) -> str:
    return _norm_alang((qs.get("alang") or [""])[0])


def _current_auth_mode() -> str:
    if not ACCOUNT_INFO.get("enabled"):
        return "anon"
    return f"{ACCOUNT_INFO.get('source', 'cookies')}:{ACCOUNT_INFO.get('label', '')}"


class _InFlightCall:
    __slots__ = ("event", "result", "error")

    def __init__(self) -> None:
        self.event = threading.Event()
        self.result: Any = None
        self.error: BaseException | None = None


_in_flight_lock = threading.Lock()
_in_flight: dict[tuple[str, str, str], _InFlightCall] = {}


_SUB_LANG_PRIORITY = {"uk": 0, "en": 1, "ru": 2}


def _url_has_tlang(url: str) -> bool:
    """Return True if a timedtext URL already contains a tlang query parameter."""
    try:
        qs = urllib.parse.parse_qs(urllib.parse.urlparse(url).query, keep_blank_values=True)
        return any(k.lower() == "tlang" for k in qs.keys())
    except Exception:
        return False


def _pick_subtitle_track_url(tracks: Any, *, exclude_tlang: bool = False) -> tuple[str, str]:
    """Pick clean base timedtext URL and label name from yt-dlp subtitle track list."""
    if not isinstance(tracks, list):
        return "", ""
    best_score = -1
    best_url = ""
    best_name = ""
    for tr in tracks:
        if not isinstance(tr, dict):
            continue
        url = str(tr.get("url") or "").strip()
        if not url or "timedtext" not in url or not _is_valid_http_url(url):
            continue
        if not _is_allowed_subtitle_host(urllib.parse.urlparse(url).hostname):
            continue
        if exclude_tlang and _url_has_tlang(url):
            continue
        ext = str(tr.get("ext") or "").strip().lower()
        score = 10
        if ext == "json3":
            score += 5
        elif ext == "vtt":
            score += 4
        elif ext in ("srv3", "ttml"):
            score += 2
        if score > best_score:
            best_score = score
            best_url = url
            best_name = str(tr.get("name") or "")
    return best_url, best_name


def _extract_subtitle_tracks(info: dict | None) -> tuple[list[dict[str, Any]], dict[tuple[str, bool], str]]:
    """Extract ordered subtitle metadata list and (lang, auto)->url lookup map.

    Excludes live_chat/non-timedtext entries and filters out yt-dlp's ~150
    pre-baked `tlang=` auto-translated URLs from `automatic_captions`.
    """
    info = info or {}
    meta: list[dict[str, Any]] = []
    urls: dict[tuple[str, bool], str] = {}
    seen: set[tuple[str, bool]] = set()

    def _add_track(lang: str, is_auto: bool, url: str, name: str) -> None:
        key = (lang, is_auto)
        if key in seen or not url:
            return
        seen.add(key)
        urls[key] = url
        base_lang = lang[:-5] if lang.lower().endswith("-orig") else lang
        clean_name = (name or base_lang).strip()
        meta.append({
            "lang": lang,
            "base_lang": base_lang,
            "name": clean_name,
            "auto": is_auto,
        })

    raw_manual = info.get("subtitles")
    if isinstance(raw_manual, dict):
        for raw_lang, tracks in raw_manual.items():
            lang = str(raw_lang or "").strip()
            if not lang or lang.lower() == "live_chat":
                continue
            url, name = _pick_subtitle_track_url(tracks, exclude_tlang=False)
            _add_track(lang, False, url, name)

    raw_auto = info.get("automatic_captions")
    if isinstance(raw_auto, dict):
        auto_added = 0
        for raw_lang, tracks in raw_auto.items():
            lang = str(raw_lang or "").strip()
            if not lang or lang.lower() == "live_chat":
                continue
            url, name = _pick_subtitle_track_url(tracks, exclude_tlang=True)
            if url:
                _add_track(lang, True, url, name)
                auto_added += 1

        if auto_added == 0 and raw_auto:
            for raw_lang, tracks in raw_auto.items():
                lang = str(raw_lang or "").strip()
                if not lang or not lang.lower().endswith("-orig"):
                    continue
                url, name = _pick_subtitle_track_url(tracks, exclude_tlang=False)
                if url:
                    _add_track(lang, True, url, name)

    meta.sort(
        key=lambda item: (
            _SUB_LANG_PRIORITY.get(item["base_lang"].split("-")[0].lower(), 99),
            1 if item["auto"] else 0,
            item["lang"].lower(),
        )
    )
    return meta, urls


_AUDIO_LANG_PRIORITY = {"uk": 0, "en": 1, "ru": 2}
_AUDIO_LANG_NAMES = {
    "uk": "Ukrainian",
    "en": "English",
    "ru": "Russian",
    "pl": "Polish",
    "de": "German",
    "fr": "French",
    "es": "Spanish",
    "it": "Italian",
    "pt": "Portuguese",
    "ja": "Japanese",
    "ko": "Korean",
    "zh": "Chinese",
    "ar": "Arabic",
    "hi": "Hindi",
    "tr": "Turkish",
    "nl": "Dutch",
    "sv": "Swedish",
    "cs": "Czech",
    "ro": "Romanian",
}
_AUDIO_PAREN_TAG_RE = re.compile(
    r"\((?:default|original|auto-dubbed|dubbed-auto|dubbed|descriptive)\)",
    re.IGNORECASE,
)
_AUDIO_TOKEN_RE = re.compile(
    r"\b(?:ultralow|low|medium|high|drc|default|original|dubbed-auto|auto-dubbed|dubbed|descriptive)\b",
    re.IGNORECASE,
)


def _audio_track_meta(fmt: dict) -> dict[str, Any]:
    """Extract normalized multi-audio track metadata from a yt-dlp format dict."""
    raw_lang = str(fmt.get("language") or "").strip()
    note = str(fmt.get("format_note") or "").strip()
    note_l = note.lower()
    raw_lp = fmt.get("language_preference")
    lang_pref: int | None = None
    if raw_lp is not None and raw_lp != "":
        try:
            lang_pref = int(float(raw_lp))
        except (TypeError, ValueError):
            lang_pref = None

    is_dubbed = (
        ("dubbed" in note_l)
        or ("auto-dubbed" in note_l)
        or (lang_pref is not None and lang_pref < 0)
    )
    is_descriptive = "descriptive" in note_l
    is_original = (
        ("original" in note_l) or ((lang_pref or 0) >= 10)
    ) and not is_dubbed and not is_descriptive

    lang = raw_lang.lower() if raw_lang else "und"
    if is_original:
        track_key = f"{lang}:orig"
    elif is_descriptive:
        track_key = f"{lang}:desc"
    elif is_dubbed:
        track_key = f"{lang}:dub"
    else:
        track_key = lang

    cleaned = _AUDIO_PAREN_TAG_RE.sub("", note)
    cleaned = _AUDIO_TOKEN_RE.sub("", cleaned)
    cleaned = re.sub(r"(?:\s*,\s*)+", ", ", cleaned)
    cleaned = re.sub(r"\s{2,}", " ", cleaned).strip(" ,-/")

    if cleaned:
        base_label = cleaned
    else:
        base_code = lang.split("-")[0]
        base_label = _AUDIO_LANG_NAMES.get(base_code, lang.upper())

    if is_original:
        label = f"{base_label} (Original)"
    elif is_descriptive:
        label = f"{base_label} (Descriptive)"
    elif is_dubbed:
        label = f"{base_label} (Auto-dubbed)" if "auto" in note_l else f"{base_label} (Dubbed)"
    else:
        label = base_label

    return {
        "id": track_key,
        "lang": lang,
        "label": label,
        "is_original": is_original,
        "is_dubbed": is_dubbed,
        "is_descriptive": is_descriptive,
        "lang_pref": lang_pref if lang_pref is not None else 0,
    }


def _extract_audio_tracks(info: dict | None) -> list[dict[str, Any]]:
    """Return deduplicated, ordered list of audio tracks (max 12) for /api/video."""
    fmts = (info or {}).get("formats") or []
    best_by_id: dict[str, tuple[tuple[int, float], dict[str, Any]]] = {}

    for f in fmts:
        if not isinstance(f, dict) or not _is_direct_vod_format(f):
            continue
        vcodec = (f.get("vcodec") or "none").lower()
        acodec = (f.get("acodec") or "none").lower()
        if acodec == "none" or vcodec not in ("none", ""):
            continue
        meta = _audio_track_meta(f)
        ext = (f.get("ext") or "").lower()
        qual = (1 if ext == "m4a" else 0, float(f.get("abr") or f.get("tbr") or 0))
        prev = best_by_id.get(meta["id"])
        if prev is None or qual > prev[0]:
            best_by_id[meta["id"]] = (qual, meta)

    tracks = [entry[1] for entry in best_by_id.values()]
    tracks.sort(
        key=lambda m: (
            0 if m["is_original"] else 1,
            _AUDIO_LANG_PRIORITY.get(m["lang"].split("-")[0], 99),
            0 if (not m["is_dubbed"] and not m["is_descriptive"]) else 1,
            m["label"].lower(),
            m["id"],
        )
    )
    return [
        {
            "id": m["id"],
            "lang": m["lang"],
            "label": m["label"],
            "is_original": m["is_original"],
            "is_dubbed": m["is_dubbed"],
        }
        for m in tracks[:12]
    ]


def _slim_from_info(info: dict | None) -> dict:
    info = info or {}
    subtitles_meta, subtitle_urls = _extract_subtitle_tracks(info)
    return {
        "id":             info.get("id"),
        "title":          info.get("title"),
        "duration":       info.get("duration"),
        "formats":        info.get("formats") or [],
        "webpage_url":    info.get("webpage_url"),
        "is_live":        bool(info.get("is_live")),
        "live_status":    info.get("live_status"),
        "manifest_url":   info.get("manifest_url"),
        "subtitles_meta": subtitles_meta,
        "subtitle_urls":  subtitle_urls,
        "audio_tracks":   _extract_audio_tracks(info),
    }


def _is_live_info(slim: dict) -> bool:
    return bool(slim.get("is_live") or slim.get("live_status") == "is_live")


def _extract_slim_stage(
    vid: str,
    *,
    use_js: bool,
    extra_ydl_opts: dict[str, Any] | None = None,
) -> dict:
    url = f"https://www.youtube.com/watch?v={vid}"
    lane = guest_js_ydl if use_js else guest_fast_ydl
    info = lane.extract_info(url, ie_key="Youtube", param_overrides=extra_ydl_opts)
    return _slim_from_info(info)


def _extract_slim_info(vid: str, extra_ydl_opts: dict[str, Any] | None = None) -> dict:
    use_js = bool(extra_ydl_opts and extra_ydl_opts.get("js_runtimes"))
    return _extract_slim_stage(vid, use_js=use_js, extra_ydl_opts=extra_ydl_opts)


def _info_ttl(slim: dict) -> float:
    urls: list[str] = [
        f.get("url") for f in slim.get("formats", []) if isinstance(f, dict) and f.get("url")
    ]
    if slim.get("manifest_url"):
        urls.append(slim["manifest_url"])
    return _compute_expire_ttl(urls)


def fetch_video_info(
    video_id: str,
    *,
    codec: str = "auto",
    force_refresh: bool = False,
    allow_js_fallback: bool = True,
    extra_ydl_opts: dict[str, Any] | None = None,
) -> dict:
    vid = extract_video_id(video_id)
    codec_pref = _norm_codec(codec)
    auth_mode = _current_auth_mode()
    cache_key = ("info", vid, codec_pref, auth_mode)
    flight_key = (vid, codec_pref, auth_mode)

    if not force_refresh:
        cached = _video_cache.get(cache_key)
        if cached is not None:
            return cached

    while True:
        with _in_flight_lock:
            if not force_refresh:
                cached = _video_cache.get(cache_key)
                if cached is not None:
                    return cached
            existing = _in_flight.get(flight_key)
            if existing is None:
                call = _InFlightCall()
                _in_flight[flight_key] = call
                is_leader = True
            else:
                call = existing
                is_leader = False

        if not is_leader:
            call.event.wait()
            if call.error is not None:
                # If follower allows JS fallback and leader was a no-JS prefetch that failed, retry as leader
                if allow_js_fallback and extra_ydl_opts is None and not _JS_ALWAYS and _FALLBACK_JS_RUNTIME is not None:
                    force_refresh = True
                    continue
                raise call.error
            return call.result

        try:
            can_js_fallback = allow_js_fallback and _FALLBACK_JS_RUNTIME is not None
            force_js = _JS_ALWAYS or bool(extra_ydl_opts and "js_runtimes" in extra_ydl_opts)

            if force_js:
                use_js = _FALLBACK_JS_RUNTIME is not None
                slim = _extract_slim_stage(vid, use_js=use_js, extra_ydl_opts=extra_ydl_opts)
            elif _is_nojs_miss(vid, codec_pref):
                if not can_js_fallback:
                    raise RuntimeError(f"no-JS miss cached for {vid}")
                slim = _extract_slim_stage(vid, use_js=True, extra_ydl_opts=extra_ydl_opts)
            else:
                slim = None
                try:
                    slim = _extract_slim_stage(vid, use_js=False, extra_ydl_opts=extra_ydl_opts)
                except Exception:
                    _record_nojs_miss(vid, codec_pref)
                    if not can_js_fallback:
                        raise
                    slim = _extract_slim_stage(vid, use_js=True, extra_ydl_opts=extra_ydl_opts)

                if not _is_live_info(slim):
                    fmts = slim.get("formats") or []
                    vfmt, afmt = _pick_streams(slim, None, codec_pref) if fmts else (None, None)
                    if not fmts or vfmt is None or afmt is None:
                        _record_nojs_miss(vid, codec_pref)
                        if can_js_fallback:
                            slim = _extract_slim_stage(vid, use_js=True, extra_ydl_opts=extra_ydl_opts)

            _video_cache.set(cache_key, slim, _info_ttl(slim))
            call.result = slim
            return slim
        except BaseException as exc:
            call.error = exc
            raise
        finally:
            with _in_flight_lock:
                if _in_flight.get(flight_key) is call:
                    _in_flight.pop(flight_key, None)
            call.event.set()


# ---------------------------------------------------------------------------
# Background prefetch (strict concurrency = 1, Stage 1 no-JS only)
# ---------------------------------------------------------------------------
_prefetch_executor = ThreadPoolExecutor(max_workers=1, thread_name_prefix="lowtube-prefetch")
_prefetch_lock = threading.Lock()
_prefetch_pending: set[tuple[str, str, str]] = set()
_prefetch_rate_lock = threading.Lock()
_last_prefetch_req_ts: float = 0.0
_prefetch_triggered_for: set[str] = set()


def schedule_prefetch(video_id: str, codec_pref: str = "auto") -> bool:
    """Enqueue a non-blocking Stage-1 (no-JS) extraction prefetch if not cached or in-flight."""
    vid = extract_video_id(video_id)
    if not vid:
        return False
    codec_norm = _norm_codec(codec_pref)
    auth_mode = _current_auth_mode()
    cache_key = ("info", vid, codec_norm, auth_mode)
    flight_key = (vid, codec_norm, auth_mode)

    if _video_cache.contains_fresh(cache_key):
        return False

    with _in_flight_lock:
        if flight_key in _in_flight:
            return False

    with _prefetch_lock:
        if flight_key in _prefetch_pending:
            return False
        _prefetch_pending.add(flight_key)

    def _run() -> None:
        try:
            fetch_video_info(vid, codec=codec_norm, allow_js_fallback=False)
        except Exception:
            pass
        finally:
            with _prefetch_lock:
                _prefetch_pending.discard(flight_key)

    _prefetch_executor.submit(_run)
    return True


def _is_direct_vod_format(f: dict) -> bool:
    """Return True only for non-DRM direct HTTP(S) VOD streams (exclude HLS/m3u8)."""
    return (
        not f.get("has_drm")
        and f.get("protocol") in ("https", "http")
        and ".m3u8" not in (f.get("url") or "")
        and "m3u8" not in (f.get("protocol") or "").lower()
    )


def _is_hdr_format(f: dict) -> bool:
    """Return True if format is HDR (dynamic_range != SDR or vp9.2 profile)."""
    dr = str(f.get("dynamic_range") or "").strip().upper()
    if dr and dr != "SDR":
        return True
    vc = (f.get("vcodec") or "").lower()
    if vc.startswith(("vp9.2", "vp09.02")):
        return True
    return False


def _format_dims(f: dict) -> tuple[int, int]:
    """Return (width, height) for a video format, inferring 16:9 width if omitted."""
    w = int(f.get("width") or 0)
    h = int(f.get("height") or 0)
    if w <= 0 and h > 0:
        w = int(round(h * 16 / 9))
    return w, h


def _within_decoder_bounds(
    w: int,
    h: int,
    vcodec: str,
    codec_pref: str,
    max_height: int | None,
) -> bool:
    """Verify (w, h) against hardware decoder ceilings and optional min(w, h) cap."""
    if w <= 0 or h <= 0:
        return False
    vc = (vcodec or "").lower()
    is_h264 = (codec_pref == "h264") or vc.startswith(("avc1", "h264"))
    if is_h264:
        if w > 1920 or h > 1080:
            return False
    else:
        if max(w, h) > 3840 or min(w, h) > 2160:
            return False
    if max_height is not None and min(w, h) > max_height:
        return False
    return True


def _canvas_coverage_16x9(w: int, h: int) -> float:
    """Rendered pixel area when letterboxed/pillarboxed onto a 1920x1080 16:9 canvas."""
    scale = min(1920.0 / w, 1080.0 / h)
    return (w * scale) * (h * scale)


def _pick_streams(info: dict, max_height: int | None = None,
                  codec: str = "auto",
                  alang: str = "orig",
                  max_fps: float | None = None) -> tuple[dict | None, dict | None]:
    """Return (best_video_fmt, best_audio_fmt) dicts from yt-dlp info.

    Enforces hardware decoder dimension bounds (H.264 <= 1920x1080, 4K codecs
    <= 3840x2160 in either orientation), excludes HDR/DRM, supports optional
    *max_fps* cap, and ranks by codec tier, resolution, coverage, container, fps,
    and bitrate. Audio: original-first tiering (or explicit *alang*), then
    AAC (mp4a/m4a) > mp4 > webm/opus.

    If *max_height* is given, only video streams with min(w, h) <= max_height
    are considered (still subject to hardware decoder ceilings).
    """
    fmts = info.get("formats", [])

    codec = _norm_codec(codec)
    alang_norm = _norm_alang(alang)
    fps_cap = float(max_fps) if (max_fps is not None and max_fps > 0) else None

    video_candidates: list[dict] = []
    audio_candidates: list[tuple[dict, dict[str, Any]]] = []

    for f in fmts:
        if not _is_direct_vod_format(f):
            continue
        vcodec = (f.get("vcodec") or "none").lower()
        acodec = (f.get("acodec") or "none").lower()

        # Pure video stream
        if vcodec != "none" and acodec in ("none", ""):
            if _is_hdr_format(f):
                continue
            if codec == "h264" and not _is_h264_vcodec(vcodec):
                continue
            w, h = _format_dims(f)
            if not _within_decoder_bounds(w, h, vcodec, codec, max_height):
                continue
            video_candidates.append(f)

        # Pure audio stream
        if acodec != "none" and vcodec in ("none", ""):
            audio_candidates.append((f, _audio_track_meta(f)))

    if fps_cap is not None and video_candidates:
        capped = [f for f in video_candidates if float(f.get("fps") or 0) <= fps_cap + 0.5]
        if capped:
            video_candidates = capped

    def _video_rank(f: dict) -> tuple[Any, ...]:
        vcodec = (f.get("vcodec") or "").lower()
        ext = (f.get("ext") or "").lower()
        is_mp4 = 1 if ext == "mp4" else 0
        w, h = _format_dims(f)
        tier_h = min(w, h)
        cov = _canvas_coverage_16x9(w, h)
        fps_val = float(f.get("fps") or 0)
        tbr = float(f.get("tbr") or 0)

        if codec == "vp9":
            c_rank = 2 if _is_vp9_vcodec(vcodec) else (1 if _is_h264_vcodec(vcodec) else 0)
            return (c_rank, tier_h, cov, is_mp4, fps_val, tbr)
        if codec == "av1":
            c_rank = 2 if _is_av1_vcodec(vcodec) else (1 if _is_h264_vcodec(vcodec) else 0)
            return (is_mp4, c_rank, tier_h, cov, fps_val, tbr)
        if codec == "h264":
            return (is_mp4, tier_h, cov, fps_val, tbr)
        # "auto": AV1 > VP9 > H.264, allowing VP9 WebM for >1080p when AV1 is absent
        c_rank = (
            3 if _is_av1_vcodec(vcodec)
            else (2 if _is_vp9_vcodec(vcodec) else (1 if _is_h264_vcodec(vcodec) else 0))
        )
        return (tier_h, c_rank, is_mp4, cov, fps_val, tbr)

    best_video: dict | None = max(video_candidates, key=_video_rank) if video_candidates else None

    def _audio_rank(item: tuple[dict, dict[str, Any]]) -> tuple[int, int, int, float]:
        f, meta = item
        if meta["is_original"] and not meta["is_dubbed"] and not meta["is_descriptive"]:
            tier = 3
        elif not meta["is_dubbed"] and not meta["is_descriptive"]:
            tier = 2
        else:
            tier = 1
        ext = (f.get("ext") or "").lower()
        acodec = (f.get("acodec") or "").lower()
        if acodec.startswith("mp4a") and ext in ("m4a", "mp4"):
            ext_rank = 4
        elif ext == "m4a":
            ext_rank = 3
        elif ext == "mp4" and "opus" not in acodec:
            ext_rank = 2
        elif ext == "webm" or "opus" in acodec:
            ext_rank = 1
        else:
            ext_rank = 0
        bitrate = float(f.get("abr") or f.get("tbr") or 0)
        lp_score = meta["lang_pref"] if tier != 3 else 0
        return (tier, lp_score, ext_rank, bitrate)

    best_audio: dict | None = None
    if audio_candidates:
        pool = audio_candidates
        if alang_norm != "orig":
            exact = [
                item for item in audio_candidates
                if item[1]["id"].lower() == alang_norm
                or str(item[0].get("format_id") or "").strip().lower() == alang_norm
            ]
            if exact:
                pool = exact
            else:
                prefix = [
                    item for item in audio_candidates
                    if item[1]["lang"] == alang_norm
                    or item[1]["lang"].startswith(alang_norm + "-")
                    or item[1]["id"].startswith(alang_norm + ":")
                ]
                if prefix:
                    pool = prefix
        best_audio = max(pool, key=_audio_rank)[0]

    # Fallback: pick combined best if no separate streams found
    if best_video is None:
        best_comb_rank: tuple[int, float, float, float] | None = None
        for f in fmts:
            if not _is_direct_vod_format(f):
                continue
            vcodec = (f.get("vcodec") or "none").lower()
            if vcodec == "none" or _is_hdr_format(f):
                continue
            if codec == "h264" and not _is_h264_vcodec(vcodec):
                continue
            if fps_cap is not None and float(f.get("fps") or 0) > fps_cap + 0.5:
                continue
            w, h = _format_dims(f)
            if not _within_decoder_bounds(w, h, vcodec, codec, max_height):
                continue
            comb_rank = (
                min(w, h),
                _canvas_coverage_16x9(w, h),
                float(f.get("fps") or 0),
                float(f.get("tbr") or 0),
            )
            if best_comb_rank is None or comb_rank > best_comb_rank:
                best_comb_rank = comb_rank
                best_video = f

    return best_video, best_audio


def _available_qualities(info: dict, codec: str = "auto", max_fps: float | None = None) -> list[int]:
    """Return deduplicated sorted (descending) list of video resolution tiers."""
    codec = _norm_codec(codec)
    fps_cap = float(max_fps) if (max_fps is not None and max_fps > 0) else None
    fmts = info.get("formats", [])

    def _collect(apply_fps: bool) -> list[int]:
        av1_h: set[int] = set()
        vp9_h: set[int] = set()
        h264_h: set[int] = set()
        all_h: set[int] = set()
        for f in fmts:
            if not _is_direct_vod_format(f):
                continue
            vcodec = (f.get("vcodec") or "none").lower()
            acodec = (f.get("acodec") or "none").lower()
            ext = (f.get("ext") or "").lower()
            if vcodec == "none" or acodec not in ("none", "") or ext not in ("mp4", "webm"):
                continue
            if _is_hdr_format(f):
                continue
            if apply_fps and fps_cap is not None and float(f.get("fps") or 0) > fps_cap + 0.5:
                continue
            w, h = _format_dims(f)
            if not _within_decoder_bounds(w, h, vcodec, codec, None):
                continue
            tier = min(w, h)
            all_h.add(tier)
            if _is_av1_vcodec(vcodec):
                av1_h.add(tier)
            elif _is_vp9_vcodec(vcodec):
                vp9_h.add(tier)
            elif _is_h264_vcodec(vcodec):
                h264_h.add(tier)

        if codec == "h264":
            seen = h264_h
        elif codec == "av1":
            seen = av1_h or h264_h or all_h
        elif codec == "vp9":
            seen = vp9_h or h264_h or all_h
        else:
            seen = all_h
        return sorted(seen, reverse=True)

    res = _collect(apply_fps=True)
    if not res and fps_cap is not None:
        res = _collect(apply_fps=False)
    return res


# ---------------------------------------------------------------------------
# HLS helpers (live streams)
# ---------------------------------------------------------------------------
def _b64u_enc(s: str) -> str:
    return base64.urlsafe_b64encode(s.encode()).decode().rstrip("=")


def _b64u_dec(s: str) -> str:
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4)).decode()


def _hls_proxy_url(url: str, host: str | None = None) -> str:
    """Return signed /hls_proxy?u=...&s=... path, or absolute http://host/hls_proxy?... if host given."""
    path = f"/hls_proxy?u={_b64u_enc(url)}&s={_hls_sig(url)}"
    if host:
        return f"http://{host}{path}"
    return path


_URI_ATTR = re.compile(r'URI="([^"]+)"')


def _rewrite_m3u8(text: str, base: str, host: str | None = None) -> str:
    out = []
    for line in text.splitlines():
        st = line.strip()
        if not st:
            out.append(line)
        elif st.startswith("#"):
            def _repl_uri(m: re.Match[str]) -> str:
                resolved = urllib.parse.urljoin(base, m.group(1))
                if _is_valid_http_url(resolved) and _is_allowed_hls_host(urllib.parse.urlparse(resolved).hostname):
                    return 'URI="' + _hls_proxy_url(resolved, host) + '"'
                return m.group(0)
            out.append(_URI_ATTR.sub(_repl_uri, line))
        else:
            resolved = urllib.parse.urljoin(base, st)
            if _is_valid_http_url(resolved) and _is_allowed_hls_host(urllib.parse.urlparse(resolved).hostname):
                out.append(_hls_proxy_url(resolved, host))
    return "\n".join(out) + "\n"


def _http_get_text(url: str) -> tuple[str, str, str]:
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=20) as r:
        return r.read().decode("utf-8", errors="replace"), r.headers.get("Content-Type", ""), r.geturl()


def _extract_hls(info: dict) -> tuple[str | None, list[int]]:
    """Return (master/media m3u8 URL, sorted-desc variant heights)."""
    hls = [f for f in info.get("formats", [])
           if (f.get("protocol") or "") in ("m3u8", "m3u8_native") and f.get("url")]
    heights = sorted({f.get("height") for f in hls if f.get("height")}, reverse=True)
    url = info.get("manifest_url")
    if not url and hls:
        best = max(hls, key=lambda f: (f.get("height") or 0, f.get("tbr") or 0))
        url = best.get("manifest_url") or best["url"]
    return url, heights


# ---------------------------------------------------------------------------
# InnerTube search (primary) → yt-dlp flat (fallback)
# ---------------------------------------------------------------------------
_INNERTUBE_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
_INNERTUBE_CTX = {
    "client": {
        "clientName":    "WEB",
        "clientVersion": "2.20231121.08.00",
    }
}


def search_youtube(query: str) -> list[dict]:
    cached = cache_get(f"search:{query}")
    if cached is not None:
        return cached

    results: list[dict] = []

    # --- Primary: InnerTube ---
    try:
        payload = json.dumps({
            "context": _INNERTUBE_CTX,
            "query":   query,
        }).encode()
        req = urllib.request.Request(
            f"https://www.youtube.com/youtubei/v1/search?key={_INNERTUBE_KEY}",
            data=payload,
            headers={
                "Content-Type":  "application/json",
                "User-Agent":    "Mozilla/5.0",
                "X-YouTube-Client-Name":    "1",
                "X-YouTube-Client-Version": "2.20231121.08.00",
            },
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=10) as resp:
            data = json.loads(resp.read())

        # Walk the response tree to find videoRenderer items
        contents = (
            data.get("contents", {})
                .get("twoColumnSearchResultsRenderer", {})
                .get("primaryContents", {})
                .get("sectionListRenderer", {})
                .get("contents", [])
        )
        for section in contents:
            items = (
                section.get("itemSectionRenderer", {})
                       .get("contents", [])
            )
            for item in items:
                vr = item.get("videoRenderer")
                if not vr:
                    continue
                vid_id    = vr.get("videoId", "")
                title_obj = vr.get("title", {})
                title     = "".join(
                    r.get("text", "")
                    for r in title_obj.get("runs", [])
                ) or title_obj.get("simpleText", "")
                thumb = ""
                thumbs = vr.get("thumbnail", {}).get("thumbnails", [])
                if thumbs:
                    thumb = thumbs[-1].get("url", "")
                channel = (
                    vr.get("ownerText", {})
                      .get("runs", [{}])[0]
                      .get("text", "")
                )
                duration = (
                    vr.get("lengthText", {})
                      .get("simpleText", "")
                )
                is_live = any(
                    b.get("metadataBadgeRenderer", {}).get("style") == "BADGE_STYLE_TYPE_LIVE_NOW"
                    for b in vr.get("badges", [])
                ) or any(
                    ov.get("thumbnailOverlayTimeStatusRenderer", {}).get("style") == "LIVE"
                    for ov in vr.get("thumbnailOverlays", [])
                )
                if vid_id:
                    results.append({
                        "is_live":  bool(is_live),
                        "id":       vid_id,
                        "title":    title,
                        "thumb":    thumb,
                        "channel":  channel,
                        "duration": duration,
                    })
    except Exception:
        pass  # fall through to yt-dlp

    # --- Fallback: yt-dlp extract_flat ---
    if not results:
        try:
            info = guest_fast_ydl.extract_info(
                f"ytsearch20:{query}",
                param_overrides={"extract_flat": True, "playlistend": 20},
            )
            for entry in (info or {}).get("entries", []):
                if not entry:
                    continue
                results.append({
                    "id":       entry.get("id", ""),
                    "title":    entry.get("title", ""),
                    "thumb":    f"https://i.ytimg.com/vi/{entry.get('id','')}/mqdefault.jpg",
                    "channel":  entry.get("channel", entry.get("uploader", "")),
                    "duration": str(entry.get("duration") or ""),
                    "is_live":  entry.get("live_status") == "is_live" or bool(entry.get("is_live")),
                })
        except Exception:
            pass

    cache_set(f"search:{query}", results)
    return results


_FEED_TARGETS = {
    "rec":  ":ytrec",
    "subs": ":ytsubs",
}


def _format_entry_duration(entry: dict) -> str:
    ds = entry.get("duration_string")
    if ds:
        return str(ds)
    dur = entry.get("duration")
    if dur is None or dur == "":
        return ""
    try:
        total = int(dur)
    except (TypeError, ValueError):
        return str(dur)
    if total <= 0:
        return ""
    h, rem = divmod(total, 3600)
    m, s = divmod(rem, 60)
    if h:
        return f"{h}:{m:02d}:{s:02d}"
    return f"{m}:{s:02d}"


_VIDEO_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")


def _normalize_flat_entry(entry: dict) -> dict | None:
    if entry.get("_type") == "playlist" or entry.get("ie_key") not in (None, "Youtube"):
        return None
    vid_id = str(entry.get("id") or "").strip()
    if not _VIDEO_ID_RE.fullmatch(vid_id):
        return None
    entry_url = str(entry.get("url") or entry.get("webpage_url") or "")
    if "/playlist" in entry_url or "list=RD" in entry_url:
        return None
    thumb = entry.get("thumbnail") or ""
    if not thumb:
        thumbs = entry.get("thumbnails") or []
        if thumbs and isinstance(thumbs, list):
            thumb = thumbs[-1].get("url", "")
    if not thumb:
        thumb = f"https://i.ytimg.com/vi/{vid_id}/mqdefault.jpg"
    return {
        "id":       vid_id,
        "title":    entry.get("title") or "",
        "channel":  entry.get("channel") or entry.get("uploader") or "",
        "duration": _format_entry_duration(entry),
        "thumb":    thumb,
        "is_live":  entry.get("live_status") == "is_live" or bool(entry.get("is_live")),
    }


_feed_mem_cache: dict[str, tuple[float, int, list[dict]]] = {}
_feed_cache_lock = threading.Lock()
_feed_inflight_lock = threading.Lock()
_feed_inflight: dict[tuple[str, int], _InFlightCall] = {}
_feed_bg_active: set[str] = set()


def _sync_fetch_feed(feed_type: str, max_items: int) -> list[dict]:
    """Fetch feed via auth_ydl with singleflight deduplication and persist to RAM + SQLite."""
    target = _FEED_TARGETS[feed_type]
    flight_key = (feed_type, max_items)
    while True:
        with _feed_inflight_lock:
            existing = _feed_inflight.get(flight_key)
            if existing is None:
                call = _InFlightCall()
                _feed_inflight[flight_key] = call
                is_leader = True
            else:
                call = existing
                is_leader = False

        if not is_leader:
            call.event.wait()
            if call.error is not None:
                raise call.error
            return list(call.result)

        try:
            info = auth_ydl.extract_info(
                target,
                param_overrides={"extract_flat": "in_playlist", "playlistend": max_items},
            )
            items: list[dict] = []
            for entry in (info or {}).get("entries") or []:
                if not entry:
                    continue
                item = _normalize_flat_entry(entry)
                if item is not None:
                    items.append(item)
                    if len(items) >= max_items:
                        break
            if items:
                _record_auth_success()
            else:
                _record_auth_failure(f"Empty {feed_type} feed")
            fetched_at = time.time()
            with _feed_cache_lock:
                _feed_mem_cache[feed_type] = (fetched_at, max_items, items)
            try:
                get_db().set_feed_cache(feed_type, items, max_items, fetched_at)
            except Exception:
                pass
            call.result = items
            return list(items)
        except BaseException as exc:
            _record_auth_failure(str(exc))
            call.error = exc
            raise
        finally:
            with _feed_inflight_lock:
                if _feed_inflight.get(flight_key) is call:
                    _feed_inflight.pop(flight_key, None)
            call.event.set()


def _trigger_feed_bg_refresh(feed_type: str, max_items: int) -> bool:
    """Spawn at most one background SWR refresh per canonical feed_type."""
    with _feed_inflight_lock:
        if feed_type in _feed_bg_active:
            return True
        _feed_bg_active.add(feed_type)

    def _run() -> None:
        try:
            _sync_fetch_feed(feed_type, max_items)
        except Exception:
            pass
        finally:
            with _feed_inflight_lock:
                _feed_bg_active.discard(feed_type)

    t = threading.Thread(target=_run, daemon=True, name=f"lowtube-feed-{feed_type}")
    t.start()
    return True


def fetch_feed(feed_type: str, refresh: bool = False, max_items: int = 60) -> dict[str, Any]:
    if not ACCOUNT_INFO["enabled"]:
        return {"enabled": False, "items": []}

    target = _FEED_TARGETS.get(feed_type)
    if not target:
        return {"enabled": True, "error": "invalid feed type", "items": []}

    max_items = max(20, min(120, int(max_items)))

    if not refresh:
        snapshot: tuple[float, int, list[dict]] | None = None
        with _feed_cache_lock:
            snapshot = _feed_mem_cache.get(feed_type)
        if snapshot is None:
            try:
                disk_snap = get_db().get_feed_cache(feed_type)
            except Exception:
                disk_snap = None
            if disk_snap is not None:
                with _feed_cache_lock:
                    _feed_mem_cache.setdefault(feed_type, disk_snap)
                    snapshot = _feed_mem_cache.get(feed_type)

        if snapshot is not None:
            fetched_at, fetched_max, items = snapshot
            has_enough = (len(items) >= max_items) or (max_items <= 60 and fetched_max >= max_items)
            if has_enough:
                age_s = max(0, int(time.time() - fetched_at))
                ttl = _FEED_TTLS.get(feed_type, float(FEED_CACHE_TTL))
                stale = age_s > ttl
                if stale:
                    refreshing = _trigger_feed_bg_refresh(feed_type, max(60, fetched_max))
                else:
                    with _feed_inflight_lock:
                        refreshing = feed_type in _feed_bg_active
                return {
                    "enabled": True,
                    "items": items[:max_items],
                    "stale": stale,
                    "age_s": age_s,
                    "refreshing": refreshing,
                }

    try:
        items = _sync_fetch_feed(feed_type, max_items)
        return {
            "enabled": True,
            "items": items[:max_items],
            "stale": False,
            "age_s": 0,
            "refreshing": False,
        }
    except Exception as exc:
        return {"enabled": True, "error": str(exc), "items": []}


# ---------------------------------------------------------------------------
# Zero-cookie YouTube Atom/RSS subscriptions engine (Stage D1)
# ---------------------------------------------------------------------------
_CHANNEL_ID_RE = re.compile(r"^UC[A-Za-z0-9_-]{22}$")
_CHANNEL_PLAYLIST_ID_RE = re.compile(r"^(?:UULF|UU)([A-Za-z0-9_-]{22})$")
_URL_CHANNEL_ID_RE = re.compile(
    r"(?:channel_id=|/channel/)(UC[A-Za-z0-9_-]{22})"
    r"|playlist_id=(?:UULF|UU)([A-Za-z0-9_-]{22})"
)
_HTML_CHANNEL_PATTERNS = (
    re.compile(r'"externalId"\s*:\s*"(UC[A-Za-z0-9_-]{22})"'),
    re.compile(r'channel_id=(UC[A-Za-z0-9_-]{22})'),
    re.compile(r'/channel/(UC[A-Za-z0-9_-]{22})'),
    re.compile(r'"browseId"\s*:\s*"(UC[A-Za-z0-9_-]{22})"'),
)

_ATOM_NS = "http://www.w3.org/2005/Atom"
_YT_NS = "http://www.youtube.com/xml/schemas/2015"
_MEDIA_NS = "http://search.yahoo.com/mrss/"

_RSS_CIRCUIT_THRESHOLD = 3
_RSS_CIRCUIT_OPEN_SEC = 1800.0
_RSS_ACTIVE_TTL = 2700.0        # 45 min
_RSS_DORMANT_TTL = 21600.0      # 6 hours
_RSS_DORMANT_THRESHOLD = 14 * 86400
_RSS_MAX_WORKERS = 2
_RSS_JITTER_RANGE = (0.25, 0.50)
_RSS_POLL_LOOP_INTERVAL = 300.0

_rss_state_lock = threading.Lock()
_rss_fail_streak_channels: set[str] = set()
_rss_circuit_open_until: float = 0.0
_rss_polling: bool = False
_rss_stop_event = threading.Event()
_rss_poller_thread: threading.Thread | None = None


def _rss_circuit_status() -> tuple[bool, int]:
    """Return (circuit_open, retry_in_s)."""
    now = time.monotonic()
    with _rss_state_lock:
        if _rss_circuit_open_until > now:
            return True, max(1, int(_rss_circuit_open_until - now))
        return False, 0


def _rss_record_success() -> None:
    with _rss_state_lock:
        _rss_fail_streak_channels.clear()


def _rss_record_http_failure(channel_id: str, status: int) -> bool:
    """Record a 404/5xx failure; return True if global circuit breaker opened."""
    global _rss_circuit_open_until
    if status != 404 and status < 500:
        return False
    now = time.monotonic()
    with _rss_state_lock:
        _rss_fail_streak_channels.add(channel_id)
        if len(_rss_fail_streak_channels) >= _RSS_CIRCUIT_THRESHOLD:
            _rss_circuit_open_until = now + _RSS_CIRCUIT_OPEN_SEC
            _rss_fail_streak_channels.clear()
            return True
    return False


def _extract_uc_from_url_or_id(text: str) -> str:
    """Extract canonical UC... channel ID from an ID or URL without network I/O."""
    s = (text or "").strip()
    if not s:
        return ""
    if _CHANNEL_ID_RE.fullmatch(s):
        return s
    m_pl = _CHANNEL_PLAYLIST_ID_RE.fullmatch(s)
    if m_pl:
        return "UC" + m_pl.group(1)
    m_url = _URL_CHANNEL_ID_RE.search(s)
    if m_url:
        return m_url.group(1) or ("UC" + m_url.group(2))
    return ""


def _resolve_channel_id(raw_input: str) -> str:
    """Resolve a UC... channel ID from direct ID, URL, Atom URL, or @handle."""
    s = (raw_input or "").strip()
    if not s:
        raise ValueError("channel input required")

    direct = _extract_uc_from_url_or_id(s)
    if direct:
        return direct

    if s.startswith("@"):
        target_url = f"https://www.youtube.com/{s}"
    else:
        target_url = s if "://" in s else f"https://{s}"

    if not _is_valid_youtube_channel_url(target_url):
        raise ValueError("Invalid YouTube channel ID, handle, or URL")

    status, _hdrs, body = _http_get(
        target_url,
        headers={"Accept-Language": "en"},
        connect_timeout=5.0,
        read_timeout=5.0,
        redirect_validator=_is_valid_youtube_channel_url,
    )
    if status >= 400 or not body:
        raise ValueError(f"Failed to resolve channel page (HTTP {status})")

    page_html = body.decode("utf-8", errors="replace")
    for pat in _HTML_CHANNEL_PATTERNS:
        m = pat.search(page_html)
        if m:
            return m.group(1)
    raise ValueError("Could not find canonical UC channel ID on page")


def _parse_atom_timestamp(raw_ts: str) -> int:
    s = (raw_ts or "").strip()
    if not s:
        return 0
    try:
        iso = s[:-1] + "+00:00" if s.endswith("Z") else s
        dt = datetime.fromisoformat(iso)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return max(0, int(dt.timestamp()))
    except Exception:
        pass
    try:
        dt2 = email.utils.parsedate_to_datetime(s)
        if dt2.tzinfo is None:
            dt2 = dt2.replace(tzinfo=timezone.utc)
        return max(0, int(dt2.timestamp()))
    except Exception:
        return 0


def _local_tag(tag: str) -> str:
    if "}" in tag:
        return tag.rsplit("}", 1)[1]
    return tag


def _parse_atom_feed(xml_bytes: bytes, channel_id: str) -> tuple[str, list[dict[str, Any]]]:
    """Parse YouTube Atom XML feed, filtering out Shorts entries."""
    root = ET.fromstring(xml_bytes)

    channel_title = ""
    for child in root:
        lt = _local_tag(child.tag)
        if lt == "title" and (child.text or "").strip():
            channel_title = child.text.strip()
        elif lt == "author" and not channel_title:
            for sub in child:
                if _local_tag(sub.tag) == "name" and (sub.text or "").strip():
                    channel_title = sub.text.strip()
                    break

    videos: list[dict[str, Any]] = []
    for entry in root:
        if _local_tag(entry.tag) != "entry":
            continue

        vid = ""
        title = ""
        author_name = ""
        published_raw = ""
        updated_raw = ""
        alt_href = ""
        any_href = ""
        thumb = ""

        for elem in entry:
            lt = _local_tag(elem.tag)
            if lt == "videoId":
                vid = (elem.text or "").strip()
            elif lt == "title":
                title = (elem.text or "").strip()
            elif lt == "published":
                published_raw = (elem.text or "").strip()
            elif lt == "updated":
                updated_raw = (elem.text or "").strip()
            elif lt == "author":
                for sub in elem:
                    if _local_tag(sub.tag) == "name" and (sub.text or "").strip():
                        author_name = sub.text.strip()
                        break
            elif lt == "link":
                href = str(elem.attrib.get("href") or "").strip()
                rel = str(elem.attrib.get("rel") or "").strip().lower()
                if href:
                    if not any_href:
                        any_href = href
                    if rel == "alternate" or not rel:
                        alt_href = href
            elif lt == "group":
                for sub in elem:
                    if _local_tag(sub.tag) == "thumbnail":
                        u = str(sub.attrib.get("url") or "").strip()
                        if u:
                            thumb = u
                            break
            elif lt == "thumbnail" and not thumb:
                u = str(elem.attrib.get("url") or "").strip()
                if u:
                    thumb = u
            elif lt == "id" and not vid:
                raw_id = (elem.text or "").strip()
                if raw_id.startswith("yt:video:"):
                    vid = raw_id[len("yt:video:"):].strip()

        link_url = alt_href or any_href
        if not vid and link_url:
            vid = extract_video_id(link_url)
        if not _VIDEO_ID_RE.fullmatch(vid):
            continue

        # Filter out Shorts
        if "/shorts/" in link_url.lower() or "#shorts" in title.lower():
            continue

        if not thumb:
            thumb = f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg"
        pub_ts = _parse_atom_timestamp(published_raw or updated_raw)
        videos.append({
            "id": vid,
            "title": title,
            "channel": author_name or channel_title,
            "thumb": thumb,
            "published_at": pub_ts,
        })

    return channel_title, videos


def _fetch_single_rss_channel(ch: dict[str, Any]) -> dict[str, Any]:
    """Fetch and persist Atom/RSS updates for a single channel row."""
    cid = str(ch["channel_id"])
    use_uulf = bool(ch.get("use_uulf", 1)) and cid.startswith("UC")
    req_headers: dict[str, str] = {}
    if ch.get("etag"):
        req_headers["If-None-Match"] = str(ch["etag"])
    if ch.get("last_modified"):
        req_headers["If-Modified-Since"] = str(ch["last_modified"])

    if use_uulf:
        url = f"https://www.youtube.com/feeds/videos.xml?playlist_id=UULF{cid[2:]}"
    else:
        url = f"https://www.youtube.com/feeds/videos.xml?channel_id={cid}"

    db = get_db()
    try:
        status, resp_hdrs, body = _http_get(
            url,
            headers=req_headers,
            connect_timeout=5.0,
            read_timeout=10.0,
        )
        if use_uulf and status == 404:
            fallback_url = f"https://www.youtube.com/feeds/videos.xml?channel_id={cid}"
            fb_status, fb_hdrs, fb_body = _http_get(
                fallback_url,
                headers={},
                connect_timeout=5.0,
                read_timeout=10.0,
            )
            status, resp_hdrs, body = fb_status, fb_hdrs, fb_body
            if status in (200, 304):
                use_uulf = False
    except Exception as exc:
        db.rss_record_channel_failure(cid)
        return {"channel_id": cid, "status": 0, "error": str(exc)}

    now_ts = time.time()
    etag = resp_hdrs.get("etag", "")
    last_mod = resp_hdrs.get("last-modified", "")

    if status == 304:
        _rss_record_success()
        db.rss_upsert_videos(
            cid,
            None,
            etag,
            last_mod,
            now_ts,
            use_uulf,
            not_modified=True,
        )
        return {"channel_id": cid, "status": 304, "videos": 0}

    if status == 200:
        try:
            ch_title, videos = _parse_atom_feed(body, cid)
        except Exception as exc:
            db.rss_record_channel_failure(cid)
            return {"channel_id": cid, "status": 200, "error": str(exc)}
        _rss_record_success()
        db.rss_upsert_videos(
            cid,
            videos,
            etag,
            last_mod,
            now_ts,
            use_uulf,
            not_modified=False,
            channel_title=ch_title,
        )
        return {"channel_id": cid, "status": 200, "videos": len(videos)}

    if status == 404 or status >= 500:
        db.rss_record_channel_failure(cid)
        opened = _rss_record_http_failure(cid, status)
        return {"channel_id": cid, "status": status, "circuit_opened": opened}

    db.rss_record_channel_failure(cid)
    return {"channel_id": cid, "status": status}


def _rss_channel_is_due(ch: dict[str, Any], now: float | None = None) -> bool:
    """Return True if *ch* is due for polling under tiered active/dormant cadence."""
    cur_ts = time.time() if now is None else float(now)
    last_fetched = float(ch.get("last_fetched_at") or 0.0)
    if last_fetched <= 0.0:
        return True
    last_video = int(ch.get("last_video_at") or 0)
    if last_video <= 0 or (cur_ts - last_video) <= _RSS_DORMANT_THRESHOLD:
        ttl = _RSS_ACTIVE_TTL
    else:
        ttl = _RSS_DORMANT_TTL
    return (cur_ts - last_fetched) >= ttl


def _poll_rss_channels(
    channel_ids: set[str] | list[str] | None = None,
    *,
    force: bool = False,
    jitter: bool = True,
) -> dict[str, Any]:
    """Poll due RSS channels with bounded concurrency (2) and jitter."""
    global _rss_polling
    circuit_open, retry_in = _rss_circuit_status()
    if circuit_open:
        return {"polled": 0, "skipped_circuit": True, "retry_in_s": retry_in}

    with _rss_state_lock:
        if _rss_polling:
            return {"polled": 0, "already_running": True}
        _rss_polling = True

    try:
        db = get_db()
        channels = db.rss_list_channels()
        if channel_ids is not None:
            wanted = set(channel_ids)
            channels = [c for c in channels if c["channel_id"] in wanted]
        now_ts = time.time()
        due = channels if force else [c for c in channels if _rss_channel_is_due(c, now_ts)]
        if not due:
            return {"polled": 0, "circuit_open": False}

        polled = 0
        if len(due) == 1:
            if not _rss_stop_event.is_set() and not _rss_circuit_status()[0]:
                _fetch_single_rss_channel(due[0])
                polled = 1
        else:
            idx_lock = threading.Lock()
            next_idx = 0
            total = len(due)

            def _worker() -> int:
                nonlocal next_idx
                done = 0
                while not _rss_stop_event.is_set():
                    if _rss_circuit_status()[0]:
                        break
                    with idx_lock:
                        if next_idx >= total:
                            break
                        ch = due[next_idx]
                        next_idx += 1
                    if jitter and done > 0:
                        delay = random.uniform(_RSS_JITTER_RANGE[0], _RSS_JITTER_RANGE[1])
                        if _rss_stop_event.wait(delay):
                            break
                    if _rss_circuit_status()[0]:
                        break
                    _fetch_single_rss_channel(ch)
                    done += 1
                return done

            with ThreadPoolExecutor(
                max_workers=min(_RSS_MAX_WORKERS, len(due)),
                thread_name_prefix="lowtube-rss",
            ) as pool:
                futs = [pool.submit(_worker) for _ in range(min(_RSS_MAX_WORKERS, len(due)))]
                for f in futs:
                    polled += f.result()

        c_open, c_retry = _rss_circuit_status()
        return {"polled": polled, "circuit_open": c_open, "retry_in_s": c_retry}
    finally:
        with _rss_state_lock:
            _rss_polling = False


def _trigger_rss_bg_poll(
    channel_ids: set[str] | list[str] | None = None,
    *,
    force: bool = False,
) -> bool:
    """Spawn a background RSS poll if circuit is closed and no sweep is active."""
    if _rss_circuit_status()[0]:
        return False
    with _rss_state_lock:
        if _rss_polling:
            return True

    def _run() -> None:
        try:
            _poll_rss_channels(channel_ids, force=force, jitter=True)
        except Exception:
            pass

    t = threading.Thread(target=_run, daemon=True, name="lowtube-rss-bg")
    t.start()
    return True


def _rss_poller_loop() -> None:
    while not _rss_stop_event.wait(_RSS_POLL_LOOP_INTERVAL):
        try:
            _poll_rss_channels(force=False, jitter=True)
        except Exception:
            pass


def start_rss_poller() -> None:
    """Start the background RSS polling scheduler (called only from main())."""
    global _rss_poller_thread
    with _rss_state_lock:
        if _rss_poller_thread is not None and _rss_poller_thread.is_alive():
            return
        _rss_stop_event.clear()
        _rss_poller_thread = threading.Thread(
            target=_rss_poller_loop,
            daemon=True,
            name="lowtube-rss-scheduler",
        )
        _rss_poller_thread.start()


def stop_rss_poller() -> None:
    """Signal and join the background RSS poller thread cleanly."""
    global _rss_poller_thread
    _rss_stop_event.set()
    t = _rss_poller_thread
    if t is not None and t.is_alive() and threading.current_thread() is not t:
        t.join(timeout=2.0)
    _rss_poller_thread = None


atexit.register(stop_rss_poller)


def _parse_subscriptions_import(raw_text: str) -> dict[str, Any]:
    """Parse OPML XML or localized Google Takeout subscriptions.csv."""
    text = (raw_text or "").lstrip("\ufeff")
    stripped = text.lstrip()
    if not stripped:
        return {"channels": [], "malformed": 0}

    found: list[tuple[str, str]] = []
    malformed = 0

    is_xml = stripped.startswith("<") and (
        "<opml" in text.lower() or "<outline" in text.lower()
    )
    if is_xml:
        low_xml = stripped.lower()
        if "<!doctype" in low_xml or "<!entity" in low_xml:
            raise ValueError("XML DOCTYPE/ENTITY declarations are not allowed")
        try:
            root = ET.fromstring(stripped)
        except ET.ParseError as exc:
            raise ValueError(f"Invalid OPML XML: {exc}") from exc

        for elem in root.iter():
            if _local_tag(elem.tag) != "outline":
                continue
            attrs_lower = {str(k).lower(): str(v) for k, v in elem.attrib.items()}
            if "xmlurl" not in attrs_lower:
                continue
            xml_url = attrs_lower.get("xmlurl", "").strip()
            cid = _extract_uc_from_url_or_id(xml_url)
            if not cid:
                malformed += 1
                continue
            title = (attrs_lower.get("title") or attrs_lower.get("text") or "").strip()
            found.append((cid, title))
    else:
        reader = csv.reader(io.StringIO(text))
        for row_idx, row in enumerate(reader):
            cells = [c.strip() for c in row]
            if not any(cells):
                continue

            cid = ""
            cid_idx = -1
            for idx, cell in enumerate(cells):
                if _CHANNEL_ID_RE.fullmatch(cell):
                    cid = cell
                    cid_idx = idx
                    break
            if not cid:
                for idx, cell in enumerate(cells):
                    extracted = _extract_uc_from_url_or_id(cell)
                    if extracted:
                        cid = extracted
                        cid_idx = idx
                        break

            if not cid:
                has_url = any(
                    "http://" in c.lower() or "https://" in c.lower() or "youtube.com" in c.lower()
                    for c in cells
                )
                non_empty_cnt = sum(1 for c in cells if c)
                if row_idx == 0 and not has_url and non_empty_cnt >= 2:
                    continue
                malformed += 1
                continue

            title = ""
            for idx, cell in enumerate(cells):
                if idx == cid_idx or not cell:
                    continue
                low = cell.lower()
                if low.startswith(("http://", "https://")) or "youtube.com/" in low:
                    continue
                if _CHANNEL_ID_RE.fullmatch(cell):
                    continue
                title = cell
                break
            found.append((cid, title))

    deduped: list[tuple[str, str]] = []
    idx_by_cid: dict[str, int] = {}
    for cid, title in found:
        if cid in idx_by_cid:
            pos = idx_by_cid[cid]
            if not deduped[pos][1] and title:
                deduped[pos] = (cid, title)
        else:
            idx_by_cid[cid] = len(deduped)
            deduped.append((cid, title))

    return {"channels": deduped, "malformed": malformed}


def fetch_rss_feed(max_items: int = 60, refresh: bool = False) -> dict[str, Any]:
    """Serve cached RSS feed immediately and trigger background polling if due or forced."""
    max_items = max(1, min(300, int(max_items)))
    db = get_db()
    channels = db.rss_list_channels()
    items = db.rss_get_feed(max_items)
    circuit_open, retry_in = _rss_circuit_status()

    now_ts = time.time()
    has_due = any(_rss_channel_is_due(ch, now_ts) for ch in channels)
    stale = bool(channels) and (has_due or not items)

    refreshing = False
    if channels and not circuit_open and (refresh or has_due):
        refreshing = _trigger_rss_bg_poll(force=refresh)
    else:
        with _rss_state_lock:
            refreshing = _rss_polling

    return {
        "items": items[:max_items],
        "stale": stale,
        "refreshing": refreshing,
        "channel_count": len(channels),
        "circuit_open": circuit_open,
        "circuit_retry_in_s": retry_in,
    }


# ---------------------------------------------------------------------------
# SponsorBlock proxy (SHA-256 prefix + skip interval merging + LRU cache)
# ---------------------------------------------------------------------------
_SPONSORBLOCK_CACHE_TTL = 3600.0
_sponsorblock_cache = _LRUCache(maxsize=256)
_SB_CATEGORIES_Q = urllib.parse.quote(
    '["sponsor","selfpromo","interaction","intro","outro","music_offtopic"]'
)
_SB_ACTIONS_Q = urllib.parse.quote('["skip","poi"]')


def _merge_sponsorblock_segments(raw_segments: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Normalize SponsorBlock segments and coalesce adjacent/overlapping skip intervals."""
    skips: list[dict[str, Any]] = []
    pois: list[dict[str, Any]] = []
    for seg in raw_segments:
        if not isinstance(seg, dict):
            continue
        bounds = seg.get("segment")
        if not isinstance(bounds, (list, tuple)) or len(bounds) < 2:
            continue
        try:
            start = float(bounds[0])
            end = float(bounds[1])
        except (TypeError, ValueError):
            continue
        if end < start:
            start, end = end, start
        action_type = str(seg.get("actionType") or "skip")
        entry = {
            "start": start,
            "end": end,
            "category": str(seg.get("category") or "sponsor"),
            "actionType": action_type,
            "uuid": str(seg.get("UUID") or seg.get("uuid") or ""),
        }
        if action_type == "skip":
            skips.append(entry)
        else:
            pois.append(entry)

    skips.sort(key=lambda s: (s["start"], s["end"]))
    merged_skips: list[dict[str, Any]] = []
    for seg in skips:
        if merged_skips and seg["start"] <= merged_skips[-1]["end"] + 0.5:
            if seg["end"] > merged_skips[-1]["end"]:
                merged_skips[-1]["end"] = seg["end"]
        else:
            merged_skips.append(seg)

    combined = merged_skips + pois
    combined.sort(key=lambda s: (s["start"], s["end"]))
    return combined


def fetch_sponsorblock(video_id: str) -> list[dict[str, Any]]:
    """Fetch and merge SponsorBlock skip/poi segments for *video_id* (never raises)."""
    vid = extract_video_id(video_id)
    if not vid:
        return []
    cached = _sponsorblock_cache.get(vid)
    if cached is not None:
        return [dict(s) for s in cached]

    prefix = hashlib.sha256(vid.encode("utf-8")).hexdigest()[:4]
    url = (
        f"https://sponsor.ajay.app/api/skipSegments/{prefix}"
        f"?service=YouTube&categories={_SB_CATEGORIES_Q}&actionTypes={_SB_ACTIONS_Q}"
    )
    try:
        status, body = _http_get_bytes(url, connect_timeout=2.0, read_timeout=3.0)
        if status == 404:
            _sponsorblock_cache.set(vid, [], _SPONSORBLOCK_CACHE_TTL)
            return []
        if status != 200 or not body:
            return []
        payload = json.loads(body.decode("utf-8", errors="replace"))
        if not isinstance(payload, list):
            return []

        raw_segs: list[dict[str, Any]] = []
        for item in payload:
            if not isinstance(item, dict):
                continue
            if item.get("videoID") != vid:
                continue
            if isinstance(item.get("segments"), list):
                raw_segs.extend(item["segments"])
            elif "segment" in item:
                raw_segs.append(item)

        merged = _merge_sponsorblock_segments(raw_segs)
        _sponsorblock_cache.set(vid, merged, _SPONSORBLOCK_CACHE_TTL)
        return [dict(s) for s in merged]
    except Exception:
        return []


# ---------------------------------------------------------------------------
# Subtitles proxy (json3 primary + vtt fallback + normalization + LRU cache)
# ---------------------------------------------------------------------------
_SUBS_CACHE_TTL = 3600.0
_subs_cache = _LRUCache(maxsize=64)
_VTT_TAG_RE = re.compile(r"<[^>]+>")
_VTT_TS_RE = re.compile(
    r"^\s*(?:(\d{1,3}):)?(\d{2}):(\d{2})[.,](\d{3})\s*-->\s*(?:(\d{1,3}):)?(\d{2}):(\d{2})[.,](\d{3})"
)


_GTX_MARKER_RE = re.compile(r"\[\s*\[\s*\[\s*(\d+)\s*\]\s*\]\s*\]")


def _build_subtitle_url(base_url: str, *, fmt: str, lang: str, tlang: str = "") -> str:
    """Sanitize timedtext URL: strip xosf, set fmt, and optionally set tlang."""
    parsed = urllib.parse.urlparse(base_url)
    qs = urllib.parse.parse_qs(parsed.query, keep_blank_values=True)
    for k in list(qs.keys()):
        if k.lower() in ("xosf", "tlang"):
            qs.pop(k, None)
    qs["fmt"] = [fmt]
    base_lang = lang[:-5] if lang.lower().endswith("-orig") else lang
    if tlang and tlang.lower() not in (lang.lower(), base_lang.lower()):
        qs["tlang"] = [tlang]
    new_query = urllib.parse.urlencode(qs, doseq=True)
    return urllib.parse.urlunparse(parsed._replace(query=new_query))


def _clamp_cue_overlaps(cues: list[list[Any]]) -> list[list[Any]]:
    cues.sort(key=lambda c: (c[0], c[1]))
    for idx in range(len(cues) - 1):
        if cues[idx][1] > cues[idx + 1][0]:
            cues[idx][1] = max(cues[idx][0], cues[idx + 1][0])
    return cues


def _parse_json3_subtitles(raw_text: str) -> list[list[Any]]:
    data = json.loads(raw_text)
    if not isinstance(data, dict) or not isinstance(data.get("events"), list):
        raise ValueError("invalid json3 payload")
    cues: list[list[Any]] = []
    for ev in data["events"]:
        if not isinstance(ev, dict):
            continue
        segs = ev.get("segs")
        if not isinstance(segs, list):
            continue
        raw_parts = [str(s.get("utf8") or "") for s in segs if isinstance(s, dict)]
        txt = re.sub(r"\s+", " ", html.unescape("".join(raw_parts))).strip()
        if not txt:
            continue
        try:
            start_ms = max(0, int(ev.get("tStartMs") or 0))
            dur_ms = int(ev.get("dDurationMs") or 0)
        except (TypeError, ValueError):
            continue
        end_ms = start_ms + (dur_ms if dur_ms > 0 else 2000)
        cues.append([start_ms, end_ms, txt])
    return _clamp_cue_overlaps(cues)


def _vtt_time_to_ms(h: str | None, m: str, s: str, ms: str) -> int:
    hours = int(h) if h is not None else 0
    return ((hours * 3600 + int(m) * 60 + int(s)) * 1000) + int(ms)


def _parse_vtt_subtitles(raw_text: str) -> list[list[Any]]:
    lines = raw_text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    cues: list[list[Any]] = []
    n = len(lines)
    i = 0
    while i < n:
        line = lines[i].strip()
        if not line or line.startswith(("WEBVTT", "NOTE", "STYLE", "REGION")):
            if line.startswith(("NOTE", "STYLE", "REGION")):
                i += 1
                while i < n and lines[i].strip():
                    i += 1
            else:
                i += 1
            continue

        m = _VTT_TS_RE.match(line)
        if not m:
            # Possibly cue identifier or header metadata; check next line
            i += 1
            continue

        start_ms = _vtt_time_to_ms(m.group(1), m.group(2), m.group(3), m.group(4))
        end_ms = max(start_ms, _vtt_time_to_ms(m.group(5), m.group(6), m.group(7), m.group(8)))
        i += 1
        text_lines: list[str] = []
        while i < n and lines[i].strip():
            cleaned = _VTT_TAG_RE.sub("", lines[i])
            cleaned = re.sub(r"\s+", " ", html.unescape(cleaned)).strip()
            if cleaned and (not text_lines or cleaned != text_lines[-1]):
                text_lines.append(cleaned)
            i += 1

        txt = re.sub(r"\s+", " ", " ".join(text_lines)).strip()
        if not txt:
            continue

        if cues:
            prev_txt = cues[-1][2]
            if txt == prev_txt:
                if end_ms > cues[-1][1]:
                    cues[-1][1] = end_ms
                continue
            if txt.startswith(prev_txt + " "):
                txt = txt[len(prev_txt):].strip()
                if not txt:
                    continue

        cues.append([start_ms, end_ms, txt])

    return _clamp_cue_overlaps(cues)


def _lookup_subtitle_url(vid: str, lang: str, is_auto: bool) -> str | None:
    auth_mode = _current_auth_mode()
    for c in _CODECS:
        cached = _video_cache.get(("info", vid, c, auth_mode))
        if isinstance(cached, dict):
            url_map = cached.get("subtitle_urls") or {}
            if (lang, is_auto) in url_map:
                return url_map[(lang, is_auto)]
    info = fetch_video_info(vid, codec="auto", allow_js_fallback=True)
    url_map = info.get("subtitle_urls") or {}
    return url_map.get((lang, is_auto))


def _get_auth_youtube_cookie_header() -> str | None:
    """Return YouTube Cookie header from active auth_ydl jar (for timedtext tlang only)."""
    if not ACCOUNT_INFO.get("enabled"):
        return None
    try:
        with auth_ydl._lock:
            ydl = auth_ydl._ydl
            jar = getattr(ydl, "cookiejar", None) if ydl is not None else None
            if jar is None:
                return None
            pairs: list[str] = []
            for c in jar:
                domain = (getattr(c, "domain", "") or "").lower()
                if "youtube.com" in domain and getattr(c, "name", None):
                    pairs.append(f"{c.name}={c.value}")
            return "; ".join(pairs) if pairs else None
    except Exception:
        return None


def _translate_cues_gtx(cues: list[list[Any]], tlang: str) -> list[list[Any]] | None:
    """Translate cue texts via translate.googleapis.com gtx endpoint in bounded batches."""
    if not cues:
        return []
    tl = urllib.parse.quote(tlang)
    batches: list[list[tuple[int, str]]] = []
    cur_batch: list[tuple[int, str]] = []
    cur_len = 0

    for idx, cue in enumerate(cues):
        txt = str(cue[2] or "")
        entry_len = len(txt) + len(f"\n[[[{idx}]]]\n")
        if cur_batch and (cur_len + entry_len > 1400):
            batches.append(cur_batch)
            if len(batches) >= 35:
                cur_batch = []
                break
            cur_batch = []
            cur_len = 0
        cur_batch.append((idx, txt))
        cur_len += entry_len
    if cur_batch and len(batches) < 35:
        batches.append(cur_batch)

    translated_map: dict[int, str] = {}
    for b_idx, batch in enumerate(batches):
        if b_idx > 0:
            time.sleep(0.05)
        payload_text = "\n".join(f"[[[{idx}]]]\n{txt}" for idx, txt in batch)
        url = (
            "https://translate.googleapis.com/translate_a/single"
            f"?client=gtx&sl=auto&tl={tl}&dt=t&q={urllib.parse.quote(payload_text)}"
        )
        try:
            status, body = _http_get_bytes(url, connect_timeout=2.0, read_timeout=5.0)
        except Exception:
            return None
        if status != 200 or not body:
            return None
        try:
            data = json.loads(body.decode("utf-8", errors="replace"))
            if not isinstance(data, list) or not isinstance(data[0], list):
                return None
            joined = "".join(
                str(seg[0]) for seg in data[0] if isinstance(seg, list) and seg and seg[0] is not None
            )
        except Exception:
            return None

        parts = _GTX_MARKER_RE.split(joined)
        batch_parsed: dict[int, str] = {}
        for j in range(1, len(parts) - 1, 2):
            try:
                cue_idx = int(parts[j])
            except ValueError:
                continue
            batch_parsed[cue_idx] = re.sub(r"\s+", " ", parts[j + 1]).strip()

        if len(batch) == 1 and batch[0][0] not in batch_parsed:
            cleaned_single = re.sub(r"\s+", " ", _GTX_MARKER_RE.sub("", joined)).strip()
            if not cleaned_single:
                return None
            batch_parsed[batch[0][0]] = cleaned_single
        elif any(idx not in batch_parsed for idx, _ in batch):
            return None

        translated_map.update(batch_parsed)

    out: list[list[Any]] = []
    for idx, cue in enumerate(cues):
        new_txt = translated_map.get(idx)
        out.append([cue[0], cue[1], new_txt if new_txt else cue[2]])
    return out


def fetch_subtitles(
    video_id: str,
    lang: str,
    *,
    is_auto: bool = False,
    tlang: str = "",
) -> tuple[int, dict[str, Any]]:
    """Fetch and normalize subtitles to [[start_ms, end_ms, text], ...] JSON."""
    vid = extract_video_id(video_id)
    lang = (lang or "").strip()
    tlang = (tlang or "").strip()
    if not vid or not lang:
        return 400, {"error": "id and lang required", "cues": []}

    base_lang = lang[:-5] if lang.lower().endswith("-orig") else lang
    effective_tlang = "" if (not tlang or tlang.lower() in (lang.lower(), base_lang.lower())) else tlang

    cache_key = (vid, lang, bool(is_auto), effective_tlang)
    cached = _subs_cache.get(cache_key)
    if cached is not None:
        if isinstance(cached, dict):
            resp: dict[str, Any] = {
                "lang": lang,
                "tlang": effective_tlang,
                "cues": cached.get("cues") or [],
            }
            if cached.get("translated_via"):
                resp["translated_via"] = cached["translated_via"]
            return 200, resp
        return 200, {"lang": lang, "tlang": effective_tlang, "cues": cached}

    try:
        base_url = _lookup_subtitle_url(vid, lang, bool(is_auto))
    except Exception:
        return 502, {"error": "video_info_failed", "cues": []}

    if not base_url or not _is_valid_http_url(base_url) or not _is_allowed_subtitle_host(urllib.parse.urlparse(base_url).hostname):
        return 404, {"error": "subtitle track not found", "cues": []}

    def _fetch_base_cues() -> tuple[int, list[list[Any]] | None, str]:
        base_key = (vid, lang, bool(is_auto), "")
        base_cached = _subs_cache.get(base_key)
        if base_cached is not None:
            cues_cached = base_cached.get("cues") if isinstance(base_cached, dict) else base_cached
            return 200, cues_cached, ""

        # Attempt 1: fmt=json3 (never double-hit YouTube on 429)
        json3_url = _build_subtitle_url(base_url, fmt="json3", lang=lang, tlang="")
        try:
            status, body = _http_get_bytes(json3_url, connect_timeout=3.0, read_timeout=8.0)
        except Exception:
            status, body = 0, b""

        if status == 429:
            return 429, None, "subtitles_rate_limited"

        if status == 200 and body:
            try:
                cues_parsed = _parse_json3_subtitles(body.decode("utf-8", errors="replace"))
                _subs_cache.set(base_key, cues_parsed, _SUBS_CACHE_TTL)
                return 200, cues_parsed, ""
            except Exception:
                pass

        # Attempt 2: fmt=vtt fallback ONLY on non-429 error, 0-byte 200, or invalid JSON
        vtt_url = _build_subtitle_url(base_url, fmt="vtt", lang=lang, tlang="")
        try:
            v_status, v_body = _http_get_bytes(vtt_url, connect_timeout=3.0, read_timeout=8.0)
        except Exception:
            return 502, None, "subtitles_fetch_failed"

        if v_status == 429:
            return 429, None, "subtitles_rate_limited"
        if v_status != 200 or not v_body:
            return 502, None, "subtitles_fetch_failed"

        try:
            cues_parsed = _parse_vtt_subtitles(v_body.decode("utf-8", errors="replace"))
            _subs_cache.set(base_key, cues_parsed, _SUBS_CACHE_TTL)
            return 200, cues_parsed, ""
        except Exception:
            return 502, None, "subtitles_parse_failed"

    if not effective_tlang:
        b_status, b_cues, b_err = _fetch_base_cues()
        if b_status != 200 or b_cues is None:
            return b_status, {"error": b_err, "cues": []}
        return 200, {"lang": lang, "tlang": "", "cues": b_cues}

    # Translated subtitles path (a): try YouTube timedtext with tlang once
    yt_tlang_url = _build_subtitle_url(base_url, fmt="json3", lang=lang, tlang=effective_tlang)
    cookie_hdr = _get_auth_youtube_cookie_header()
    yt_headers = {"Cookie": cookie_hdr} if cookie_hdr else None
    try:
        t_status, t_body = _http_get_bytes(
            yt_tlang_url,
            headers=yt_headers,
            connect_timeout=3.0,
            read_timeout=8.0,
        )
    except Exception:
        t_status, t_body = 0, b""

    if t_status == 200 and t_body:
        try:
            yt_cues = _parse_json3_subtitles(t_body.decode("utf-8", errors="replace"))
            if yt_cues:
                _subs_cache.set(
                    cache_key,
                    {"cues": yt_cues, "translated_via": "youtube"},
                    _SUBS_CACHE_TTL,
                )
                return 200, {
                    "lang": lang,
                    "tlang": effective_tlang,
                    "cues": yt_cues,
                    "translated_via": "youtube",
                }
        except Exception:
            pass

    # (b) Fallback on YouTube 429 or empty 200: fetch base cues + translate via gtx batches
    b_status, b_cues, b_err = _fetch_base_cues()
    if b_status != 200 or b_cues is None:
        return b_status, {"error": b_err, "cues": []}

    gtx_cues = _translate_cues_gtx(b_cues, effective_tlang)
    if gtx_cues is not None:
        _subs_cache.set(
            cache_key,
            {"cues": gtx_cues, "translated_via": "gtx"},
            _SUBS_CACHE_TTL,
        )
        return 200, {
            "lang": lang,
            "tlang": effective_tlang,
            "cues": gtx_cues,
            "translated_via": "gtx",
        }

    # (c) Both YouTube tlang and gtx failed: degrade gracefully with original cues
    return 200, {
        "lang": lang,
        "tlang": effective_tlang,
        "cues": b_cues,
        "fallback_original": True,
    }


# ---------------------------------------------------------------------------
# Google Suggest proxy (bounded LRU + 60s 429 cooldown)
# ---------------------------------------------------------------------------
_SUGGEST_CACHE_TTL = 600.0
_SUGGEST_COOLDOWN_SEC = 60.0
_suggest_cache = _LRUCache(maxsize=128)
_suggest_lock = threading.Lock()
_suggest_cooldown_until: float = 0.0


def fetch_suggest(query: str) -> dict[str, Any]:
    """Fetch up to 8 YouTube search suggestions from Google Suggest."""
    global _suggest_cooldown_until
    q = (query or "").strip()
    if not q:
        return {"query": "", "suggestions": []}

    cached = _suggest_cache.get(q)
    if cached is not None:
        return {"query": q, "suggestions": list(cached)}

    with _suggest_lock:
        if time.monotonic() < _suggest_cooldown_until:
            return {"query": q, "suggestions": []}

    url = (
        "https://suggestqueries.google.com/complete/search"
        f"?client=firefox&ds=yt&q={urllib.parse.quote(q)}"
    )
    try:
        status, body = _http_get_bytes(url, connect_timeout=1.5, read_timeout=2.0)
        if status == 429:
            with _suggest_lock:
                _suggest_cooldown_until = time.monotonic() + _SUGGEST_COOLDOWN_SEC
            return {"query": q, "suggestions": []}
        if status != 200 or not body:
            return {"query": q, "suggestions": []}
        parsed = json.loads(body.decode("utf-8", errors="replace"))
        raw_list = parsed[1] if isinstance(parsed, list) and len(parsed) >= 2 and isinstance(parsed[1], list) else []
        suggestions = [str(s) for s in raw_list[:8] if s is not None]
        _suggest_cache.set(q, suggestions, _SUGGEST_CACHE_TTL)
        return {"query": q, "suggestions": list(suggestions)}
    except Exception:
        return {"query": q, "suggestions": []}


# ---------------------------------------------------------------------------
# MP4 box parser — walk top-level boxes to find moov end + sidx range
# ---------------------------------------------------------------------------
_HEADER_FETCH = 65536  # 64 KiB — enough to cover ftyp+moov in most YT MP4s


_MAX_RANGE_PROBE_BYTES = 131072


def _read_bounded_bytes(read_fn, limit: int) -> bytes:
    """Read at most *limit* bytes from a stream reader without over-buffering."""
    if limit <= 0:
        return b""
    chunks: list[bytes] = []
    total = 0
    while total < limit:
        chunk = read_fn(min(8192, limit - total))
        if not chunk:
            break
        chunks.append(chunk)
        total += len(chunk)
    return b"".join(chunks)


def _fetch_range_bytes(url: str, start: int, end: int) -> bytes:
    """Fetch an unauthenticated byte range [start, end] inclusive with hard OOM caps."""
    if start < 0 or end < start:
        return b""
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        return b""
    want = min(end - start + 1, _MAX_RANGE_PROBE_BYTES)
    req_headers = {
        "User-Agent": "Mozilla/5.0",
        "Range": f"bytes={start}-{end}",
    }
    if _POOL is not None:
        resp = _POOL.request(
            "GET",
            url,
            headers=req_headers,
            preload_content=False,
            redirect=True,
            timeout=urllib3.Timeout(connect=3.0, read=10.0),
        )
        aborted = False
        try:
            status = int(resp.status)
            if status == 206:
                return _read_bounded_bytes(
                    lambda n: resp.read(n, decode_content=False),
                    want,
                )
            if status == 200:
                aborted = True
                if start == 0:
                    return _read_bounded_bytes(
                        lambda n: resp.read(n, decode_content=False),
                        want,
                    )
                if end + 1 <= _MAX_RANGE_PROBE_BYTES:
                    buf = _read_bounded_bytes(
                        lambda n: resp.read(n, decode_content=False),
                        end + 1,
                    )
                    return buf[start : end + 1]
                return b""
            aborted = True
            return b""
        finally:
            if aborted:
                try:
                    resp.close()
                except Exception:
                    pass
            resp.release_conn()

    req = urllib.request.Request(url, headers=req_headers)
    try:
        with urllib.request.urlopen(req, timeout=12) as r:
            status = int(getattr(r, "status", 200))
            if status == 206:
                return _read_bounded_bytes(r.read, want)
            if status == 200:
                if start == 0:
                    return _read_bounded_bytes(r.read, want)
                if end + 1 <= _MAX_RANGE_PROBE_BYTES:
                    buf = _read_bounded_bytes(r.read, end + 1)
                    return buf[start : end + 1]
                return b""
            return b""
    except urllib.error.HTTPError:
        return b""


def _fetch_header_bytes(url: str) -> bytes:
    """Fetch the first _HEADER_FETCH bytes of a stream URL via pool if available."""
    if not _is_valid_http_url(url):
        return b""
    req_headers = {
        "User-Agent": "Mozilla/5.0",
        "Range":      f"bytes=0-{_HEADER_FETCH - 1}",
    }
    if _POOL is not None:
        resp = _POOL.request(
            "GET",
            url,
            headers=req_headers,
            preload_content=True,
        )
        return resp.data
    # fallback
    req = urllib.request.Request(url, headers=req_headers)
    with urllib.request.urlopen(req, timeout=20) as r:
        return r.read()


_EBML_ID = 0x1A45DFA3
_EBML_SEGMENT_ID = 0x18538067
_EBML_VOID_ID = 0xEC
_EBML_CRC32_ID = 0xBF
_EBML_SEEKHEAD_ID = 0x114D9B74
_EBML_SEEK_ID = 0x4DBB
_EBML_SEEK_ENTRY_ID = 0x53AB
_EBML_SEEK_POS_ID = 0x53AC
_EBML_INFO_ID = 0x1549A966
_EBML_TRACKS_ID = 0x1654AE6B
_EBML_CUES_ID = 0x1C53BB6B
_EBML_CLUSTER_ID = 0x1F43B675
_WEBM_HEADER_PROBE_BYTES = 8192


def _read_ebml_id(buf: bytes, pos: int) -> tuple[int, int] | None:
    """Read an EBML element ID (1-4 bytes, marker bit preserved)."""
    if pos < 0 or pos >= len(buf):
        return None
    b0 = buf[pos]
    if b0 == 0:
        return None
    length = 0
    for i in range(4):
        if b0 & (0x80 >> i):
            length = i + 1
            break
    if length == 0 or pos + length > len(buf):
        return None
    return int.from_bytes(buf[pos : pos + length], "big"), length


def _read_ebml_size(buf: bytes, pos: int) -> tuple[int | None, int] | None:
    """Read an EBML VINT data size (1-8 bytes); returns None size for indefinite/unknown."""
    if pos < 0 or pos >= len(buf):
        return None
    b0 = buf[pos]
    if b0 == 0:
        return None
    length = 0
    mask = 0
    for i in range(8):
        bit = 0x80 >> i
        if b0 & bit:
            length = i + 1
            mask = bit - 1
            break
    if length == 0 or pos + length > len(buf):
        return None
    raw = bytearray(buf[pos : pos + length])
    raw[0] &= mask
    val = int.from_bytes(raw, "big")
    all_ones = (1 << (7 * length)) - 1
    if val == all_ones:
        return None, length
    return val, length


def _parse_ebml_seekhead_cues(buf: bytes, start: int, end: int) -> tuple[int | None, int | None]:
    """Parse SeekHead payload [start, end) and return (cues_rel_pos, chained_seekhead_rel_pos)."""
    cur = start
    limit = min(end, len(buf))
    cues_pos: int | None = None
    chained_sh_pos: int | None = None
    while cur < limit:
        id_res = _read_ebml_id(buf, cur)
        if id_res is None:
            break
        cid, id_len = id_res
        sz_res = _read_ebml_size(buf, cur + id_len)
        if sz_res is None:
            break
        csz, sz_len = sz_res
        elem_data = cur + id_len + sz_len
        if csz is None:
            break
        elem_end = elem_data + csz
        if elem_end > limit:
            break
        if cid == _EBML_SEEK_ID:
            seek_id: int | None = None
            seek_pos: int | None = None
            scur = elem_data
            while scur < elem_end:
                sid_res = _read_ebml_id(buf, scur)
                if sid_res is None:
                    break
                scid, sid_len = sid_res
                ssz_res = _read_ebml_size(buf, scur + sid_len)
                if ssz_res is None:
                    break
                scsz, ssz_len = ssz_res
                sdata = scur + sid_len + ssz_len
                if scsz is None or sdata + scsz > elem_end:
                    break
                if scid == _EBML_SEEK_ENTRY_ID and 1 <= scsz <= 4:
                    seek_id = int.from_bytes(buf[sdata : sdata + scsz], "big")
                elif scid == _EBML_SEEK_POS_ID and 0 <= scsz <= 8:
                    seek_pos = int.from_bytes(buf[sdata : sdata + scsz], "big")
                scur = sdata + scsz
            if seek_id == _EBML_CUES_ID and seek_pos is not None and cues_pos is None:
                cues_pos = seek_pos
            elif seek_id == _EBML_SEEKHEAD_ID and seek_pos is not None and chained_sh_pos is None:
                chained_sh_pos = seek_pos
        cur = elem_end
    return cues_pos, chained_sh_pos


def _extract_fmt_dash_ranges(fmt: dict | None) -> tuple[tuple[int, int], tuple[int, int]] | None:
    """Return ((init_start, init_end), (index_start, index_end)) if present on format dict."""
    if not isinstance(fmt, dict):
        return None
    init_r = fmt.get("initRange") or fmt.get("init_range")
    idx_r = fmt.get("indexRange") or fmt.get("index_range")
    if not isinstance(init_r, dict) or not isinstance(idx_r, dict):
        return None
    raw_vals = (init_r.get("start"), init_r.get("end"), idx_r.get("start"), idx_r.get("end"))
    if any(isinstance(v, bool) or v is None for v in raw_vals):
        return None
    try:
        i0, i1, x0, x1 = (int(v) for v in raw_vals)
    except (TypeError, ValueError):
        return None
    if i0 < 0 or i1 < i0 or x0 < 0 or x1 < x0:
        return None
    return ((i0, i1), (x0, x1))


def _probe_webm_init_and_cues(
    url: str,
    content_length: int | None = None,
    *,
    fmt: dict | None = None,
    cache_key: Any = None,
) -> tuple[tuple[int, int], tuple[int, int]] | None:
    """Probe exact (init_range, index_range) inclusive tuples for a WebM stream."""
    preset = _extract_fmt_dash_ranges(fmt)
    if preset is not None:
        return preset

    if cache_key is not None:
        cached = _video_cache.get(cache_key)
        if cached is not None:
            return cached if cached is not False else None

    ttl = _compute_expire_ttl([url])
    try:
        raw = _fetch_range_bytes(url, 0, _WEBM_HEADER_PROBE_BYTES - 1)
    except Exception:
        if cache_key is not None:
            _video_cache.set(cache_key, False, min(ttl, 60.0))
        return None

    if not raw:
        if cache_key is not None:
            _video_cache.set(cache_key, False, min(ttl, 60.0))
        return None

    # 1. Locate EBML header and Segment element
    pos = 0
    ebml_res = _read_ebml_id(raw, pos)
    if ebml_res is None or ebml_res[0] != _EBML_ID:
        if cache_key is not None:
            _video_cache.set(cache_key, False, min(ttl, 60.0))
        return None
    ebml_sz = _read_ebml_size(raw, pos + ebml_res[1])
    if ebml_sz is None or ebml_sz[0] is None:
        if cache_key is not None:
            _video_cache.set(cache_key, False, min(ttl, 60.0))
        return None
    pos += ebml_res[1] + ebml_sz[1] + ebml_sz[0]

    seg_data_offset: int | None = None
    seg_end: int | None = None
    while pos < len(raw):
        eid_res = _read_ebml_id(raw, pos)
        if eid_res is None:
            break
        eid, id_len = eid_res
        esz_res = _read_ebml_size(raw, pos + id_len)
        if esz_res is None:
            break
        esz, sz_len = esz_res
        data_off = pos + id_len + sz_len
        if eid == _EBML_SEGMENT_ID:
            seg_data_offset = data_off
            seg_end = (data_off + esz) if esz is not None else None
            break
        if eid in (_EBML_VOID_ID, _EBML_CRC32_ID) and esz is not None:
            pos = data_off + esz
            continue
        break

    if seg_data_offset is None:
        if cache_key is not None:
            _video_cache.set(cache_key, False, min(ttl, 60.0))
        return None

    # 2. Scan Segment children up to first Cluster
    cur = seg_data_offset
    seekhead_end: int | None = None
    info_end: int | None = None
    tracks_end: int | None = None
    first_cluster_offset: int | None = None
    cues_seek_pos: int | None = None
    chained_sh_pos: int | None = None
    cues_direct: tuple[int, int] | None = None

    while cur < len(raw) and (seg_end is None or cur < seg_end):
        cid_res = _read_ebml_id(raw, cur)
        if cid_res is None:
            break
        cid, id_len = cid_res
        csz_res = _read_ebml_size(raw, cur + id_len)
        if csz_res is None:
            break
        csz, sz_len = csz_res
        elem_data = cur + id_len + sz_len
        if cid == _EBML_CLUSTER_ID:
            first_cluster_offset = cur
            break
        if csz is None:
            break
        elem_end = elem_data + csz
        if cid == _EBML_SEEKHEAD_ID:
            seekhead_end = elem_end
            if elem_end <= len(raw) and cues_seek_pos is None:
                cues_pos_f, sh2_pos_f = _parse_ebml_seekhead_cues(raw, elem_data, elem_end)
                if cues_pos_f is not None:
                    cues_seek_pos = cues_pos_f
                if sh2_pos_f is not None and chained_sh_pos is None:
                    chained_sh_pos = sh2_pos_f
        elif cid == _EBML_INFO_ID:
            info_end = elem_end
        elif cid == _EBML_TRACKS_ID:
            tracks_end = elem_end
        elif cid == _EBML_CUES_ID:
            c_end = elem_end - 1
            if content_length is not None and int(content_length) > 0:
                c_end = min(c_end, int(content_length) - 1)
            if c_end >= cur:
                cues_direct = (cur, c_end)
        cur = elem_end

    init_candidates = [e for e in (seekhead_end, info_end, tracks_end) if e is not None]
    if not init_candidates or tracks_end is None:
        if cache_key is not None:
            _video_cache.set(cache_key, False, min(ttl, 60.0))
        return None

    init_end = max(init_candidates) - 1
    if first_cluster_offset is not None:
        init_end = min(init_end, first_cluster_offset - 1)
    if init_end < 0:
        if cache_key is not None:
            _video_cache.set(cache_key, False, min(ttl, 60.0))
        return None

    # Follow at most one chained SeekHead if primary SeekHead didn't list Cues
    if cues_direct is None and cues_seek_pos is None and chained_sh_pos is not None:
        sh2_abs = seg_data_offset + chained_sh_pos
        if sh2_abs >= 0:
            try:
                sh2_buf = _fetch_range_bytes(url, sh2_abs, sh2_abs + 4095)
            except Exception:
                sh2_buf = b""
            sh2_id = _read_ebml_id(sh2_buf, 0)
            if sh2_id is not None and sh2_id[0] == _EBML_SEEKHEAD_ID:
                sh2_sz = _read_ebml_size(sh2_buf, sh2_id[1])
                if sh2_sz is not None and sh2_sz[0] is not None:
                    sh2_data = sh2_id[1] + sh2_sz[1]
                    cues_seek_pos, _ = _parse_ebml_seekhead_cues(
                        sh2_buf,
                        sh2_data,
                        min(len(sh2_buf), sh2_data + sh2_sz[0]),
                    )

    # 3. Resolve exact Cues byte range
    index_range: tuple[int, int] | None = cues_direct
    if index_range is None and cues_seek_pos is not None:
        cues_abs = seg_data_offset + cues_seek_pos
        if cues_abs >= 0:
            cues_buf: bytes
            cues_off = 0
            if cues_abs + 16 <= len(raw):
                cues_buf = raw
                cues_off = cues_abs
            else:
                try:
                    cues_buf = _fetch_range_bytes(url, cues_abs, cues_abs + 63)
                except Exception:
                    cues_buf = b""
                cues_off = 0

            cid_res = _read_ebml_id(cues_buf, cues_off)
            if cid_res is not None and cid_res[0] == _EBML_CUES_ID:
                csz_res = _read_ebml_size(cues_buf, cues_off + cid_res[1])
                if csz_res is not None and csz_res[0] is not None and csz_res[0] > 0:
                    cues_end = cues_abs + cid_res[1] + csz_res[1] + csz_res[0] - 1
                    if content_length is not None and int(content_length) > 0:
                        cues_end = min(cues_end, int(content_length) - 1)
                    if cues_end >= cues_abs:
                        index_range = (cues_abs, cues_end)

    if index_range is None:
        if cache_key is not None:
            _video_cache.set(cache_key, False, min(ttl, 60.0))
        return None

    res = ((0, init_end), index_range)
    if cache_key is not None:
        _video_cache.set(cache_key, res, ttl)
    return res


def _parse_mp4_boxes(data: bytes) -> dict[str, tuple[int, int]]:
    """Walk top-level ISO BMFF boxes in *data*.

    Returns {box_type: (abs_start, abs_end_exclusive)} for every box whose
    header fits inside *data*.  abs_end may exceed len(data) for large boxes.
    """
    boxes: dict[str, tuple[int, int]] = {}
    offset = 0
    n = len(data)
    while offset + 8 <= n:
        size = int.from_bytes(data[offset: offset + 4], "big")
        btype = data[offset + 4: offset + 8].decode("latin-1", errors="replace")
        if size == 1:
            # 64-bit extended size
            if offset + 16 > n:
                break
            size = int.from_bytes(data[offset + 8: offset + 16], "big")
        elif size == 0:
            # box extends to EOF — treat as rest of data
            size = n - offset
        if size < 8:
            break
        boxes[btype] = (offset, offset + size)
        offset += size
    return boxes


def _get_mp4_init_and_index(url: str, cache_key: Any) -> tuple[int, int | None, int | None]:
    """Return (init_end, sidx_start, sidx_end) byte offsets for an MP4 URL.

    * init_end   — last byte (inclusive) of the initialisation segment
                   (end of moov, or end of ftyp+moov if moov not found use 65535)
    * sidx_start — first byte of sidx box (None if absent in header)
    * sidx_end   — last byte (exclusive) of sidx box (None if absent)

    Results are cached under cache_key in _video_cache with expire-aware TTL.
    """
    cached = _video_cache.get(cache_key)
    if cached is not None:
        return cached  # type: ignore[return-value]

    ttl = _compute_expire_ttl([url])
    try:
        raw = _fetch_header_bytes(url)
    except Exception:
        result = (65535, None, None)
        _video_cache.set(cache_key, result, min(ttl, 60.0))
        return result

    boxes = _parse_mp4_boxes(raw)

    # Initialisation segment = everything up to and including moov
    # Typical order in fragmented MP4: ftyp → moov → sidx → moof mdat …
    # For non-fragmented YT MP4: ftyp → free → mdat … moov (moov at end)
    # We only look for moov in the header bytes; if absent fall back to raw end.
    moov = boxes.get("moov")
    sidx = boxes.get("sidx")

    if moov is not None:
        init_end = moov[1] - 1          # inclusive
    elif sidx is not None:
        init_end = sidx[0] - 1         # everything before sidx
    else:
        init_end = len(raw) - 1        # whole header chunk

    if sidx is not None:
        sidx_start = sidx[0]
        sidx_end   = sidx[1]           # exclusive
    else:
        sidx_start = None
        sidx_end   = None

    result = (init_end, sidx_start, sidx_end)
    _video_cache.set(cache_key, result, ttl)
    return result


# ---------------------------------------------------------------------------
# DASH MPD builder
# ---------------------------------------------------------------------------
def _format_dash_framerate(fps: Any) -> str:
    """Format fps as a strict DASH-XSD frameRate value (integer or integer/integer)."""
    if fps is None:
        return "30"
    try:
        val = float(fps)
    except (TypeError, ValueError):
        return "30"
    if not math.isfinite(val) or val <= 0:
        return "30"
    for num, den in ((24000, 1001), (30000, 1001), (60000, 1001)):
        if abs(val - (num / den)) < 0.01:
            return f"{num}/{den}"
    return str(max(1, int(round(val))))


def build_mpd(
    video_id: str,
    max_height: int | None = None,
    codec: str = "auto",
    host: str | None = None,
    alang: str = "orig",
    max_fps: float | None = None,
    simple_vp9: bool = False,
) -> str:
    vid = extract_video_id(video_id)
    codec_norm = _norm_codec(codec)
    alang_norm = _norm_alang(alang)
    fps_key = float(max_fps) if (max_fps is not None and max_fps > 0) else None
    auth_mode = _current_auth_mode()
    mpd_key = ("mpd", vid, max_height, codec_norm, auth_mode, host or "", alang_norm, fps_key, bool(simple_vp9))
    cached_mpd = _video_cache.get(mpd_key)
    if cached_mpd is not None:
        return cached_mpd

    info = fetch_video_info(vid, codec=codec_norm)
    vfmt, afmt = _pick_streams(info, max_height, codec_norm, alang_norm, max_fps=fps_key)

    if vfmt is None and afmt is None:
        raise ValueError("No suitable streams found")

    duration_s = info.get("duration") or 0

    def proxy_tok(fmt: dict) -> str:
        url = fmt.get("url", "")
        fmt_id = fmt.get("format_id")
        return register_proxy_url(url, vid=vid, itag=fmt_id, codec=codec_norm, format_id=fmt_id)

    def proxy_url(fmt: dict) -> str:
        tok = proxy_tok(fmt)
        if host:
            return f"http://{host}/proxy?k={tok}"
        return f"/proxy?k={tok}"

    def _stream_ranges(fmt: dict) -> tuple[tuple[int, int], tuple[int, int]] | None:
        url = fmt.get("url", "")
        ext = (fmt.get("ext") or "").lower()
        url_hash = hashlib.sha256(url.encode()).hexdigest()
        if ext == "webm":
            clen = fmt.get("filesize") or fmt.get("filesize_approx")
            return _probe_webm_init_and_cues(
                url,
                content_length=int(clen) if clen else None,
                fmt=fmt,
                cache_key=("webmhdr", vid, url_hash),
            )
        init_end, sidx_s, sidx_e = _get_mp4_init_and_index(url, ("mp4hdr", vid, url_hash))
        idx_r = (
            (sidx_s, sidx_e - 1)
            if (sidx_s is not None and sidx_e is not None and sidx_e > sidx_s)
            else (0, init_end)
        )
        return ((0, init_end), idx_r)

    v_ranges: tuple[tuple[int, int], tuple[int, int]] | None = None
    a_ranges: tuple[tuple[int, int], tuple[int, int]] | None = None
    if vfmt and afmt:
        with ThreadPoolExecutor(max_workers=2) as pool:
            vfut = pool.submit(_stream_ranges, vfmt)
            afut = pool.submit(_stream_ranges, afmt)
            v_ranges = vfut.result()
            a_ranges = afut.result()
    elif vfmt:
        v_ranges = _stream_ranges(vfmt)
    elif afmt:
        a_ranges = _stream_ranges(afmt)

    # Never emit a WebM Representation without valid initRange & indexRange
    if vfmt is not None and v_ranges is None:
        fb_v, _ = _pick_streams(info, max_height, "h264", alang_norm, max_fps=fps_key)
        if fb_v is not None and (fb_v.get("ext") or "").lower() != "webm":
            vfmt = fb_v
            v_ranges = _stream_ranges(vfmt)
        else:
            vfmt = None

    if afmt is not None and a_ranges is None:
        mp4_info = {
            **info,
            "formats": [
                f for f in (info.get("formats") or [])
                if (f.get("ext") or "").lower() in ("m4a", "mp4")
            ],
        }
        _, fb_a = _pick_streams(mp4_info, max_height, "h264", alang_norm, max_fps=fps_key)
        if fb_a is not None:
            afmt = fb_a
            a_ranges = _stream_ranges(afmt)
        else:
            afmt = None

    if (vfmt is None or v_ranges is None) and (afmt is None or a_ranges is None):
        raise ValueError("No suitable streams found")

    lines = ['<?xml version="1.0" encoding="UTF-8"?>']
    lines.append(
        f'<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" '
        f'mediaPresentationDuration="PT{duration_s}S" '
        f'minBufferTime="PT4S" type="static" '
        f'profiles="urn:mpeg:dash:profile:isoff-on-demand:2011">'
    )
    lines.append('  <Period>')

    if vfmt and v_ranges is not None:
        v_ext    = (vfmt.get("ext") or "").lower()
        v_mime   = "video/mp4" if v_ext in ("mp4", "m4v") else "video/webm"
        v_codecs = str(vfmt.get("vcodec") or "")
        if simple_vp9 and _is_vp9_vcodec(v_codecs):
            v_codecs = "vp9"
        v_width  = int(vfmt.get("width") or 1920)
        v_height = int(vfmt.get("height") or 1080)
        v_fps    = _format_dash_framerate(vfmt.get("fps"))
        v_bw     = int((vfmt.get("tbr") or 8000) * 1000)
        v_purl   = html.escape(proxy_url(vfmt), quote=True)

        (vi_s, vi_e), (vx_s, vx_e) = v_ranges
        v_init_range  = f"{vi_s}-{vi_e}"
        v_index_range = f"{vx_s}-{vx_e}"

        lines.append(
            f'    <AdaptationSet contentType="video" mimeType="{v_mime}" '
            f'codecs="{html.escape(v_codecs, quote=True)}" '
            f'width="{v_width}" height="{v_height}" frameRate="{v_fps}" '
            f'subsegmentAlignment="true">'
        )
        lines.append(f'      <Representation id="video0" bandwidth="{v_bw}">')
        lines.append(f'        <BaseURL>{v_purl}</BaseURL>')
        lines.append(f'        <SegmentBase indexRange="{v_index_range}" indexRangeExact="true">')
        lines.append(f'          <Initialization range="{v_init_range}"/>')
        lines.append('        </SegmentBase>')
        lines.append('      </Representation>')
        lines.append('    </AdaptationSet>')

    if afmt and a_ranges is not None:
        a_ext    = (afmt.get("ext") or "").lower()
        a_mime   = "audio/mp4" if a_ext in ("m4a", "mp4") else "audio/webm"
        a_codecs = str(afmt.get("acodec") or "")
        a_bw     = int((afmt.get("tbr") or 128) * 1000)
        a_purl   = html.escape(proxy_url(afmt), quote=True)

        (ai_s, ai_e), (ax_s, ax_e) = a_ranges
        a_init_range  = f"{ai_s}-{ai_e}"
        a_index_range = f"{ax_s}-{ax_e}"
        a_lang = html.escape(_audio_track_meta(afmt)["lang"], quote=True)

        lines.append(
            f'    <AdaptationSet contentType="audio" mimeType="{a_mime}" '
            f'codecs="{html.escape(a_codecs, quote=True)}" '
            f'lang="{a_lang}" subsegmentAlignment="true">'
        )
        lines.append(f'      <Representation id="audio0" bandwidth="{a_bw}">')
        lines.append(f'        <BaseURL>{a_purl}</BaseURL>')
        lines.append(f'        <SegmentBase indexRange="{a_index_range}" indexRangeExact="true">')
        lines.append(f'          <Initialization range="{a_init_range}"/>')
        lines.append('        </SegmentBase>')
        lines.append('      </Representation>')
        lines.append('    </AdaptationSet>')

    lines.append('  </Period>')
    lines.append('</MPD>')
    mpd_xml = "\n".join(lines)
    stream_urls = [u for u in (vfmt.get("url") if vfmt else None, afmt.get("url") if afmt else None) if u]
    _video_cache.set(mpd_key, mpd_xml, _compute_expire_ttl(stream_urls))
    return mpd_xml


# ---------------------------------------------------------------------------
# TV State, Command Queue & Playback Queue
# ---------------------------------------------------------------------------
_MAX_CLIENT_CAPS_BYTES = 8192
_TV_DEVICE_ONLINE_TTL = 12.0
_MAX_TV_DEVICES = 16
_DEVICE_ID_CLEAN_RE = re.compile(r"[^A-Za-z0-9_-]+")
_DEVICE_NAME_CTRL_RE = re.compile(r"[\x00-\x1f\x7f]")

_tv_lock = threading.Lock()
_tv_devices: dict[str, dict[str, Any]] = {}
_playback_queue: list[dict[str, Any]] = []


def _make_empty_tv_state() -> dict[str, Any]:
    return {
        "video_id": None,
        "title": "",
        "thumb": "",
        "playing": False,
        "current_time": 0,
        "duration": 0,
        "volume": 1.0,
        "quality": None,
        "qualities": [],
        "speed": 1.0,
        "mode": "dash",
        "is_live": False,
        "codec": "auto",
        "max_fps": 60,
        "client_caps": None,
    }


def _sanitize_device_id(raw: Any) -> str:
    s = _DEVICE_ID_CLEAN_RE.sub("", str(raw or "").strip())[:48]
    return s or "default"


def _sanitize_device_name(raw: Any, fallback: str = "") -> str:
    s = _DEVICE_NAME_CTRL_RE.sub("", str(raw or "").strip())[:64]
    return s or fallback


def _get_or_create_tv_device_unlocked(dev_id: str, device_name: str = "") -> dict[str, Any]:
    entry = _tv_devices.get(dev_id)
    if entry is not None:
        if device_name:
            entry["device_name"] = device_name
        return entry
    if len(_tv_devices) >= _MAX_TV_DEVICES:
        now = time.monotonic()
        victim_id = min(
            _tv_devices.keys(),
            key=lambda k: (
                1 if (now - _tv_devices[k]["last_seen"]) < _TV_DEVICE_ONLINE_TTL else 0,
                _tv_devices[k]["last_seen"],
            ),
        )
        _tv_devices.pop(victim_id, None)
    entry = {
        "device_id": dev_id,
        "device_name": device_name or dev_id,
        "state": _make_empty_tv_state(),
        "last_seen": 0.0,
        "commands": [],
        "command_seq": 0,
    }
    _tv_devices[dev_id] = entry
    return entry


def _sorted_tv_devices_unlocked(now: float) -> list[dict[str, Any]]:
    def _sort_key(entry: dict[str, Any]) -> tuple[int, int, float]:
        online = 1 if (now - entry["last_seen"]) < _TV_DEVICE_ONLINE_TTL else 0
        caps = entry["state"].get("client_caps")
        is_legacy = 1 if (isinstance(caps, dict) and bool(caps.get("is_legacy_tv"))) else 0
        return (online, is_legacy, entry["last_seen"])

    return sorted(_tv_devices.values(), key=_sort_key, reverse=True)


def _device_summary_unlocked(entry: dict[str, Any], now: float) -> dict[str, Any]:
    st = entry["state"]
    caps = st.get("client_caps")
    is_legacy = bool(isinstance(caps, dict) and caps.get("is_legacy_tv"))
    vid = st.get("video_id")
    playing = bool(st.get("playing", False))
    play_state = "playing" if (vid and playing) else ("paused" if vid else "idle")
    return {
        "device_id": entry["device_id"],
        "device_name": entry["device_name"] or entry["device_id"],
        "online": (now - entry["last_seen"]) < _TV_DEVICE_ONLINE_TTL,
        "is_legacy_tv": is_legacy,
        "last_seen": round(entry["last_seen"], 3),
        "state": play_state,
        "title": st.get("title", ""),
        "playing": playing,
    }


def _sanitize_client_caps(raw: Any) -> dict[str, Any] | None:
    """Sanitize and bound TV client_caps telemetry dict to <= 8 KiB JSON."""
    if not isinstance(raw, dict):
        return None
    try:
        encoded = json.dumps(raw, ensure_ascii=False).encode("utf-8")
    except Exception:
        return None
    if len(encoded) <= _MAX_CLIENT_CAPS_BYTES:
        return json.loads(encoded.decode("utf-8"))

    # Truncate oversized payloads while keeping core diagnostic fields
    bounded: dict[str, Any] = {}
    ua_val = raw.get("user_agent") or raw.get("ua") or ""
    if ua_val:
        bounded["ua"] = str(ua_val)[:512]
        bounded["user_agent"] = bounded["ua"]
    if raw.get("screen") is not None:
        bounded["screen"] = str(raw.get("screen"))[:64]
    if raw.get("dpr") is not None:
        try:
            bounded["dpr"] = float(raw.get("dpr"))
        except (TypeError, ValueError):
            pass
    for bkey in ("is_legacy_tv", "has_mse", "dash_loaded", "hls_loaded"):
        if bkey in raw:
            bounded[bkey] = bool(raw.get(bkey))
    mse_raw = raw.get("mse")
    if isinstance(mse_raw, dict):
        bounded["mse"] = {
            str(k)[:32]: bool(v)
            for k, v in list(mse_raw.items())[:16]
        }
    if raw.get("last_js_error") is not None:
        bounded["last_js_error"] = str(raw.get("last_js_error"))[:1024]
    try:
        if len(json.dumps(bounded, ensure_ascii=False).encode("utf-8")) <= _MAX_CLIENT_CAPS_BYTES:
            return bounded
    except Exception:
        pass
    return None


def _tv_is_online() -> bool:
    now = time.monotonic()
    with _tv_lock:
        return any((now - e["last_seen"]) < _TV_DEVICE_ONLINE_TTL for e in _tv_devices.values())


def extract_video_id(url_or_id: str) -> str:
    s = (url_or_id or "").strip()
    if not s:
        return ""
    if "youtube.com" in s or "youtu.be" in s:
        try:
            parsed = urllib.parse.urlparse(s if "://" in s else "https://" + s)
            if "youtu.be" in parsed.netloc:
                vid = parsed.path.lstrip("/").split("/")[0].split("?")[0]
                if vid:
                    return vid
            if "youtube.com" in parsed.netloc:
                if "/shorts/" in parsed.path:
                    parts = parsed.path.split("/shorts/")
                    if len(parts) > 1:
                        vid = parts[1].split("/")[0].split("?")[0]
                        if vid:
                            return vid
                if "/embed/" in parsed.path:
                    parts = parsed.path.split("/embed/")
                    if len(parts) > 1:
                        vid = parts[1].split("/")[0].split("?")[0]
                        if vid:
                            return vid
                qs = urllib.parse.parse_qs(parsed.query)
                if "v" in qs and qs["v"]:
                    return qs["v"][0]
        except Exception:
            pass
    m = re.search(r'(?:v=|\/shorts\/|\/embed\/|youtu\.be\/|^)([a-zA-Z0-9_-]{11})(?:[?&#]|$)', s)
    if m:
        return m.group(1)
    return s


def start_udp_discovery_responder():
    def _responder():
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.bind(("0.0.0.0", 8081))
            while True:
                try:
                    data, addr = sock.recvfrom(1024)
                    if b"LOWTUBE_DISCOVER" in data:
                        resp = json.dumps({"app": "LowTube_TV", "port": PORT}).encode("utf-8")
                        sock.sendto(resp, addr)
                except Exception:
                    time.sleep(0.05)
        except Exception:
            pass

    t = threading.Thread(target=_responder, daemon=True, name="udp_discovery")
    t.start()


# ---------------------------------------------------------------------------
# Static file MIME types (Change 6)
# ---------------------------------------------------------------------------
_STATIC_MIME: dict[str, str] = {
    ".js":   "application/javascript; charset=utf-8",
    ".css":  "text/css; charset=utf-8",
    ".png":  "image/png",
    ".svg":  "image/svg+xml",
    ".ico":  "image/x-icon",
    ".woff2": "font/woff2",
    ".woff":  "font/woff",
    ".json": "application/json; charset=utf-8",
    ".html": "text/html; charset=utf-8",
    ".txt":  "text/plain; charset=utf-8",
}

_CHROME_VER_RE = re.compile(r"Chrome/(\d+)")


# ---------------------------------------------------------------------------
# HTTP handler
# ---------------------------------------------------------------------------
class LowTubeHandler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"  # Change 1: HTTP/1.1 strict framing
    disable_nagle_algorithm = True
    wbufsize = 0
    timeout = _IDLE_SOCKET_TIMEOUT

    # silence request log to stderr (comment out to debug)
    def log_message(self, fmt, *args):  # noqa: D102
        pass

    def handle(self):
        """Handle keep-alive requests cleanly without tracebacks on idle timeouts."""
        try:
            super().handle()
        except (socket.timeout, TimeoutError, BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            self.close_connection = True

    def finish(self):
        """Flush response writer safely even when client hard-reset the socket."""
        try:
            super().finish()
        except (socket.timeout, TimeoutError, BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
            self.close_connection = True

    def _run_with_concurrency_guard(self, fn):
        """Bound concurrent active HTTP requests with _REQUEST_SEMAPHORE."""
        if not _REQUEST_SEMAPHORE.acquire(timeout=_REQUEST_SEM_TIMEOUT):
            self.send_response(HTTPStatus.SERVICE_UNAVAILABLE)
            self.send_header("Retry-After", "1")
            self.send_header("Content-Length", "0")
            self._cors_headers()
            self.end_headers()
            return
        try:
            fn()
        finally:
            _REQUEST_SEMAPHORE.release()

    # ------------------------------------------------------------------ helpers
    def _abs_mode(self, qs: dict) -> bool:
        """Return True when absolute URLs should be used (Change 5)."""
        if (qs.get("abs") or [""])[0].strip() == "1":
            return True
        origin = self.headers.get("Origin", "")
        return origin in ("file://", "null", "")  and origin != ""  # noqa
        # Note: 'null' is what browsers send for file:// origins

    def _request_host(self) -> str:
        """Return Host header value for building absolute URLs."""
        return self.headers.get("Host", f"localhost:{PORT}")

    # ------------------------------------------------------------------ routing
    def do_OPTIONS(self):  # Change 4: PNA preflight
        self._run_with_concurrency_guard(self._cors_preflight)

    def do_HEAD(self):
        """HEAD /proxy and /static/* — return headers without body."""
        self._run_with_concurrency_guard(self._dispatch_head)

    def _dispatch_head(self):
        parsed = urllib.parse.urlparse(self.path)
        path   = parsed.path
        qs     = urllib.parse.parse_qs(parsed.query)
        if path == "/proxy":
            self._handle_proxy_head(qs)
        elif path.startswith("/static/"):
            self._handle_static(path, head_only=True)
        else:
            self.send_response(HTTPStatus.OK)
            self._cors_headers()
            self.send_header("Content-Length", "0")
            self.end_headers()

    def do_GET(self):
        self._run_with_concurrency_guard(self._dispatch_get)

    def _dispatch_get(self):
        parsed = urllib.parse.urlparse(self.path)
        path   = parsed.path
        qs     = urllib.parse.parse_qs(parsed.query)

        try:
            if path == "/tv":
                self._serve_file(os.path.join(_HERE, "tv.html"), "text/html; charset=utf-8")
            elif path == "/remote":
                self._serve_file(os.path.join(_HERE, "remote.html"), "text/html; charset=utf-8")
            elif path == "/favicon.ico":
                self.send_response(HTTPStatus.NO_CONTENT)
                self.send_header("Content-Length", "0")
                self._cors_headers()
                self.end_headers()
            elif path == "/api/ping":
                self._handle_ping()
            elif path == "/api/account":
                self._handle_account()
            elif path == "/api/auth/status":
                self._handle_auth_status()
            elif path == "/api/rss/channels":
                self._handle_get_rss_channels()
            elif path == "/api/rss/feed":
                self._handle_get_rss_feed(qs)
            elif path == "/api/feed":
                self._handle_feed(qs)
            elif path == "/api/history":
                self._handle_get_history(qs)
            elif path == "/api/watch_later":
                self._handle_get_watch_later()
            elif path == "/api/progress/map":
                self._handle_get_progress_map()
            elif path == "/api/sponsorblock":
                self._handle_sponsorblock(qs)
            elif path == "/api/subs":
                self._handle_subs(qs)
            elif path == "/api/suggest":
                self._handle_suggest(qs)
            elif path == "/api/tv/state":
                self._handle_get_tv_state(qs)
            elif path == "/api/tv/commands":
                self._handle_get_tv_commands(qs)
            elif path == "/api/tv/queue":
                self._handle_get_tv_queue()
            elif path == "/api/search":
                self._handle_search(qs)
            elif path == "/api/video":
                self._handle_video(qs)
            elif path == "/api/prefetch":
                self._handle_prefetch(qs, from_post=False)
            elif path == "/proxy":
                self._handle_proxy(qs)
            elif path == "/live.m3u8":
                self._handle_live_m3u8(qs)
            elif path == "/hls_proxy":
                self._handle_hls_proxy(qs)
            elif path == "/manifest.mpd":
                self._handle_mpd(qs)
            elif path == "/remux":
                self._handle_remux(qs)
            elif path.startswith("/static/"):
                self._handle_static(path, head_only=False)
            else:
                self._send_json({"error": "not found"}, HTTPStatus.NOT_FOUND)
        except (socket.timeout, TimeoutError, BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            self.close_connection = True
        except Exception as exc:
            self._send_json({"error": str(exc)}, HTTPStatus.INTERNAL_SERVER_ERROR)

    def do_POST(self):
        self._run_with_concurrency_guard(self._dispatch_post)

    def _dispatch_post(self):
        parsed = urllib.parse.urlparse(self.path)
        path   = parsed.path
        qs     = urllib.parse.parse_qs(parsed.query)

        try:
            if path == "/api/progress":
                self._handle_post_progress()
            elif path == "/api/history/remove":
                self._handle_post_history_remove()
            elif path == "/api/history/clear":
                self._handle_post_history_clear()
            elif path == "/api/watch_later":
                self._handle_post_watch_later()
            elif path == "/api/tv/state":
                self._handle_post_tv_state(qs)
            elif path in ("/api/tv/cmd", "/api/tv/commands"):
                self._handle_post_tv_cmd(qs)
            elif path == "/api/tv/queue":
                self._handle_post_tv_queue()
            elif path == "/api/prefetch":
                self._handle_prefetch(qs, from_post=True)
            elif path == "/api/rss/channels":
                self._handle_post_rss_channels()
            elif path == "/api/rss/import":
                self._handle_post_rss_import()
            elif path == "/api/cookies":
                self._handle_post_cookies()
            elif path == "/api/cookies/clear":
                self._handle_delete_cookies()
            else:
                self._send_json({"error": "not found"}, HTTPStatus.NOT_FOUND)
        except (socket.timeout, TimeoutError, BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            self.close_connection = True
        except Exception as exc:
            self._send_json({"error": str(exc)}, HTTPStatus.INTERNAL_SERVER_ERROR)

    def do_DELETE(self):
        self._run_with_concurrency_guard(self._dispatch_delete)

    def _dispatch_delete(self):
        parsed = urllib.parse.urlparse(self.path)
        path   = parsed.path
        qs     = urllib.parse.parse_qs(parsed.query)

        try:
            if path == "/api/history":
                self._handle_delete_history(qs)
            elif path == "/api/cookies":
                self._handle_delete_cookies()
            else:
                self._send_json({"error": "not found"}, HTTPStatus.NOT_FOUND)
        except (socket.timeout, TimeoutError, BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            self.close_connection = True
        except Exception as exc:
            self._send_json({"error": str(exc)}, HTTPStatus.INTERNAL_SERVER_ERROR)

    # ------------------------------------------------------------------ /tv
    def _serve_file(self, fpath: str, ctype: str):
        try:
            with open(fpath, "rb") as fh:
                data = fh.read()
        except FileNotFoundError:
            self._send_json({"error": "file not found"}, HTTPStatus.NOT_FOUND)
            return
        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self._cors_headers()
        self.end_headers()
        self.wfile.write(data)

    # ------------------------------------------------------------------ /static/ (Change 6)
    def _send_head_empty(self, status: HTTPStatus):
        self.send_response(status)
        self.send_header("Content-Length", "0")
        self._cors_headers()
        self.end_headers()

    def _handle_static(self, path: str, head_only: bool = False):
        filename = path[len("/static/"):]
        if not filename:
            if head_only:
                self._send_head_empty(HTTPStatus.NOT_FOUND)
            else:
                self._send_json({"error": "not found"}, HTTPStatus.NOT_FOUND)
            return

        # Path traversal guard
        static_root = os.path.realpath(_STATIC_DIR)
        target = os.path.realpath(os.path.join(_STATIC_DIR, filename))
        if not target.startswith(static_root + os.sep) and target != static_root:
            if head_only:
                self._send_head_empty(HTTPStatus.FORBIDDEN)
            else:
                self._send_json({"error": "forbidden"}, HTTPStatus.FORBIDDEN)
            return

        # Smart dash.js alias
        if filename == "dash.js":
            target = self._resolve_dash_js(static_root)
            if target is None:
                if head_only:
                    self._send_head_empty(HTTPStatus.NOT_FOUND)
                else:
                    self._send_json({"error": "dash.js not downloaded yet"}, HTTPStatus.NOT_FOUND)
                return

        if not os.path.isfile(target):
            if head_only:
                self._send_head_empty(HTTPStatus.NOT_FOUND)
            else:
                self._send_json({"error": "not found"}, HTTPStatus.NOT_FOUND)
            return

        # Pre-gzip support
        accept_enc = self.headers.get("Accept-Encoding", "")
        gz_target = target + ".gz"
        serve_gz = "gzip" in accept_enc and os.path.isfile(gz_target)
        serve_path = gz_target if serve_gz else target

        ext = os.path.splitext(target)[1].lower()
        mime = _STATIC_MIME.get(ext) or mimetypes.guess_type(target)[0] or "application/octet-stream"

        file_size = os.path.getsize(serve_path)
        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(file_size))
        self.send_header("Cache-Control", "public, max-age=31536000, immutable")
        if serve_gz:
            self.send_header("Content-Encoding", "gzip")
        self._cors_headers()
        self.end_headers()
        if head_only:
            return
        with open(serve_path, "rb") as fh:
            while True:
                chunk = fh.read(PROXY_CHUNK)
                if not chunk:
                    break
                self.wfile.write(chunk)

    def _resolve_dash_js(self, static_root: str) -> str | None:
        """Select the right dash.js variant based on Chrome version or legacy Smart TV UA."""
        ua = self.headers.get("User-Agent", "")
        use_legacy = _is_legacy_ua(ua)

        legacy = os.path.join(static_root, "dash.legacy.min.js")
        modern = os.path.join(static_root, "dash.modern.min.js")
        fallback = os.path.join(static_root, "dash.all.min.js")

        if use_legacy and os.path.isfile(legacy):
            return legacy
        if os.path.isfile(modern):
            return modern
        if os.path.isfile(fallback):
            return fallback
        return None

    # ------------------------------------------------------------------ /api/search
    def _handle_search(self, qs: dict):
        q = (qs.get("q") or [""])[0].strip()
        if not q:
            self._send_json({"error": "q required"}, HTTPStatus.BAD_REQUEST)
            return
        results = search_youtube(q)
        self._send_json(results)

    # ------------------------------------------------------------------ /api/account & /api/auth/status & /api/cookies
    def _handle_account(self):
        self._send_json(ACCOUNT_INFO)

    def _handle_auth_status(self):
        self._send_json(get_auth_status())

    def _handle_post_cookies(self):
        raw_bytes, too_large = self._read_raw_body(_MAX_COOKIES_UPLOAD_BYTES)
        if too_large:
            self._send_json(
                {"ok": False, "error": f"Payload too large (max {_MAX_COOKIES_UPLOAD_BYTES} bytes)"},
                HTTPStatus.REQUEST_ENTITY_TOO_LARGE,
                close_conn=True,
            )
            return
        if raw_bytes is None:
            self._send_json({"ok": False, "error": "Invalid Content-Length"}, HTTPStatus.BAD_REQUEST)
            return

        raw_text = raw_bytes.decode("utf-8", errors="replace")
        ct = (self.headers.get("Content-Type") or "").lower()
        stripped = raw_text.lstrip()
        if "application/json" in ct or stripped.startswith("{"):
            try:
                parsed = json.loads(raw_text)
                if isinstance(parsed, dict) and isinstance(parsed.get("cookies_txt"), str):
                    raw_text = parsed["cookies_txt"]
            except Exception:
                pass

        try:
            res = upload_managed_cookies(raw_text)
            self._send_json(res, HTTPStatus.OK)
        except ValueError as exc:
            self._send_json({"ok": False, "error": str(exc)}, HTTPStatus.BAD_REQUEST)
        except RuntimeError as exc:
            self._send_json({"ok": False, "error": str(exc)}, HTTPStatus.UNPROCESSABLE_ENTITY)

    def _handle_delete_cookies(self):
        self._send_json(clear_managed_cookies(), HTTPStatus.OK)

    # ------------------------------------------------------------------ /api/rss/*
    def _handle_get_rss_channels(self):
        channels = get_db().rss_list_channels()
        circuit_open, retry_in = _rss_circuit_status()
        self._send_json({
            "channels": channels,
            "count": len(channels),
            "circuit_open": circuit_open,
            "circuit_retry_in_s": retry_in,
        })

    def _handle_post_rss_channels(self):
        body = self._read_json_body()
        action = str(body.get("action") or "").strip().lower()
        if action not in ("add", "remove"):
            self._send_json(
                {"ok": False, "error": "action must be add or remove"},
                HTTPStatus.BAD_REQUEST,
            )
            return

        db = get_db()
        if action == "remove":
            raw_cid = str(body.get("channel_id") or body.get("input") or "").strip()
            cid = _extract_uc_from_url_or_id(raw_cid) or raw_cid
            if not cid:
                self._send_json(
                    {"ok": False, "error": "channel_id required"},
                    HTTPStatus.BAD_REQUEST,
                )
                return
            removed = db.rss_remove_channel(cid)
            self._send_json({"ok": True, "removed": removed, "channel_id": cid})
            return

        raw_in = str(body.get("input") or body.get("channel_id") or "").strip()
        if not raw_in:
            self._send_json({"ok": False, "error": "input required"}, HTTPStatus.BAD_REQUEST)
            return
        try:
            cid = _resolve_channel_id(raw_in)
        except ValueError as exc:
            self._send_json({"ok": False, "error": str(exc)}, HTTPStatus.BAD_REQUEST)
            return

        db.rss_add_channels([(cid, "")])
        ch = db.rss_get_channel(cid)
        if ch is not None and not _rss_circuit_status()[0]:
            try:
                _fetch_single_rss_channel(ch)
                ch = db.rss_get_channel(cid) or ch
            except Exception:
                pass

        self._send_json({
            "ok": True,
            "channel_id": cid,
            "title": (ch or {}).get("title", ""),
        })

    def _handle_post_rss_import(self):
        raw_bytes, too_large = self._read_raw_body(_MAX_IMPORT_BYTES)
        if too_large:
            self._send_json(
                {"ok": False, "error": f"Payload too large (max {_MAX_IMPORT_BYTES} bytes)"},
                HTTPStatus.REQUEST_ENTITY_TOO_LARGE,
                close_conn=True,
            )
            return
        if raw_bytes is None:
            self._send_json({"ok": False, "error": "Invalid Content-Length"}, HTTPStatus.BAD_REQUEST)
            return

        raw_text = raw_bytes.decode("utf-8", errors="replace")
        ct = (self.headers.get("Content-Type") or "").lower()
        stripped = raw_text.lstrip()
        if "application/json" in ct or stripped.startswith("{"):
            try:
                parsed_json = json.loads(raw_text)
                if isinstance(parsed_json, dict) and isinstance(parsed_json.get("content"), str):
                    raw_text = parsed_json["content"]
            except Exception as exc:
                self._send_json({"ok": False, "error": f"Invalid JSON: {exc}"}, HTTPStatus.BAD_REQUEST)
                return

        try:
            parsed_imp = _parse_subscriptions_import(raw_text)
        except ValueError as exc:
            self._send_json({"ok": False, "error": str(exc)}, HTTPStatus.BAD_REQUEST)
            return

        db = get_db()
        res = db.rss_add_channels(parsed_imp["channels"])
        if parsed_imp["channels"] and not _rss_circuit_status()[0]:
            _trigger_rss_bg_poll([c for c, _t in parsed_imp["channels"]], force=False)

        self._send_json({
            "added": res["added"],
            "skipped": res["skipped"],
            "malformed": parsed_imp["malformed"],
            "total": db.rss_channel_count(),
        })

    def _handle_get_rss_feed(self, qs: dict):
        refresh = (qs.get("refresh") or ["0"])[0].strip().lower() in ("1", "true", "yes")
        max_raw = (qs.get("max") or ["60"])[0].strip()
        try:
            max_items = max(1, min(300, int(max_raw)))
        except ValueError:
            max_items = 60
        self._send_json(fetch_rss_feed(max_items=max_items, refresh=refresh))

    # ------------------------------------------------------------------ /api/feed
    def _handle_feed(self, qs: dict):
        feed_type = (qs.get("type") or ["rec"])[0].strip().lower()
        if feed_type not in _FEED_TARGETS:
            self._send_json({"error": "type must be rec or subs"}, HTTPStatus.BAD_REQUEST)
            return
        refresh = (qs.get("refresh") or ["0"])[0].strip().lower() in ("1", "true", "yes")
        max_raw = (qs.get("max") or ["60"])[0].strip()
        try:
            max_items = max(20, min(120, int(max_raw)))
        except ValueError:
            max_items = 60
        self._send_json(fetch_feed(feed_type, refresh=refresh, max_items=max_items))

    # ------------------------------------------------------------------ /api/prefetch
    def _handle_prefetch(self, qs: dict, *, from_post: bool = False):
        body = self._read_json_body() if from_post else {}
        vid = (qs.get("id") or [body.get("id") or body.get("url") or ""])[0].strip()
        if not vid:
            self._send_json({"error": "id required"}, HTTPStatus.BAD_REQUEST)
            return
        now = time.monotonic()
        with _tv_lock:
            top = _sorted_tv_devices_unlocked(now)
            default_codec = top[0]["state"].get("codec", "auto") if top else "auto"
        codec = _norm_codec((qs.get("codec") or [body.get("codec") or default_codec])[0])

        global _last_prefetch_req_ts
        now = time.monotonic()
        with _prefetch_rate_lock:
            if now - _last_prefetch_req_ts < 5.0:
                self._send_json({"ok": True, "queued": False, "rate_limited": True}, HTTPStatus.ACCEPTED)
                return
            _last_prefetch_req_ts = now

        queued = schedule_prefetch(vid, codec)
        self._send_json({"ok": True, "queued": queued}, HTTPStatus.ACCEPTED)

    # ------------------------------------------------------------------ /api/progress, history, watch_later
    def _handle_post_progress(self):
        body = self._read_json_body()
        raw_id = str(body.get("id") or "").strip()
        vid = extract_video_id(raw_id)
        if not vid:
            self._send_json({"error": "id required"}, HTTPStatus.BAD_REQUEST)
            return
        try:
            position = max(0.0, float(body.get("position") or 0.0))
        except (TypeError, ValueError):
            self._send_json({"error": "invalid position"}, HTTPStatus.BAD_REQUEST)
            return
        try:
            duration = max(0, int(float(body.get("duration") or 0)))
        except (TypeError, ValueError):
            duration = 0
        title = str(body.get("title") or "")
        channel = str(body.get("channel") or "")
        thumb = str(body.get("thumb") or "")
        force = bool(body.get("force"))
        get_db().record_progress(
            vid,
            position,
            title=title,
            channel=channel,
            thumb=thumb,
            duration=duration,
            force=force,
        )
        self._send_json({"ok": True, "id": vid, "flushed": force})

    def _handle_get_history(self, qs: dict):
        limit_raw = (qs.get("limit") or ["100"])[0].strip()
        try:
            limit = max(1, min(300, int(limit_raw)))
        except ValueError:
            limit = 100
        self._send_json({"items": get_db().get_history(limit)})

    def _handle_delete_history(self, qs: dict):
        raw_id = (qs.get("id") or [""])[0].strip()
        vid = extract_video_id(raw_id)
        if not vid:
            self._send_json({"error": "id required"}, HTTPStatus.BAD_REQUEST)
            return
        get_db().remove_history(vid)
        self._send_json({"ok": True})

    def _handle_post_history_remove(self):
        body = self._read_json_body()
        raw_id = str(body.get("id") or "").strip()
        vid = extract_video_id(raw_id)
        if not vid:
            self._send_json({"error": "id required"}, HTTPStatus.BAD_REQUEST)
            return
        get_db().remove_history(vid)
        self._send_json({"ok": True})

    def _handle_post_history_clear(self):
        get_db().clear_history()
        self._send_json({"ok": True})

    def _handle_get_watch_later(self):
        self._send_json({"items": get_db().get_watch_later()})

    def _handle_post_watch_later(self):
        body = self._read_json_body()
        action = str(body.get("action") or "").strip().lower()
        raw_id = str(body.get("id") or "").strip()
        vid = extract_video_id(raw_id)
        if action not in ("add", "remove", "toggle") or not vid:
            self._send_json(
                {"error": "action (add|remove|toggle) and id required"},
                HTTPStatus.BAD_REQUEST,
            )
            return
        try:
            duration = max(0, int(float(body.get("duration") or 0)))
        except (TypeError, ValueError):
            duration = 0
        in_wl, count = get_db().mutate_watch_later(
            action,
            vid,
            title=str(body.get("title") or ""),
            channel=str(body.get("channel") or ""),
            thumb=str(body.get("thumb") or ""),
            duration=duration,
        )
        self._send_json({"in_watch_later": in_wl, "count": count})

    def _handle_get_progress_map(self):
        self._send_json(get_db().get_progress_map(300))

    # ------------------------------------------------------------------ /api/sponsorblock, subs, suggest
    def _handle_sponsorblock(self, qs: dict):
        raw_id = (qs.get("id") or [""])[0].strip()
        vid = extract_video_id(raw_id)
        if not vid:
            self._send_json({"error": "id required"}, HTTPStatus.BAD_REQUEST)
            return
        self._send_json({"segments": fetch_sponsorblock(vid)})

    def _handle_subs(self, qs: dict):
        raw_id = (qs.get("id") or [""])[0].strip()
        lang = (qs.get("lang") or [""])[0].strip()
        if not raw_id or not lang:
            self._send_json({"error": "id and lang required", "cues": []}, HTTPStatus.BAD_REQUEST)
            return
        auto_raw = (qs.get("auto") or ["0"])[0].strip().lower()
        is_auto = auto_raw in ("1", "true", "yes")
        tlang = (qs.get("tlang") or [""])[0].strip()
        status_code, payload = fetch_subtitles(raw_id, lang, is_auto=is_auto, tlang=tlang)
        self._send_json(payload, HTTPStatus(status_code))

    def _handle_suggest(self, qs: dict):
        q = (qs.get("q") or [""])[0].strip()
        self._send_json(fetch_suggest(q))

    # ------------------------------------------------------------------ /api/video
    def _handle_video(self, qs: dict):
        vid = (qs.get("id") or [""])[0].strip()
        if not vid:
            self._send_json({"error": "id required"}, HTTPStatus.BAD_REQUEST)
            return
        t0 = time.monotonic()
        try:
            codec = _qs_codec(qs)
            alang = _qs_alang(qs)
            max_fps = _qs_max_fps(qs)
            info = fetch_video_info(vid, codec=codec, allow_js_fallback=True)
            resolved_vid = info.get("id") or extract_video_id(vid)
            db = get_db()
            subtitles_meta = info.get("subtitles_meta") or []
            audio_tracks = info.get("audio_tracks") or []

            if info.get("is_live") or info.get("live_status") == "is_live":
                master, heights = _extract_hls(info)
                if not master:
                    self._send_json({"error": "no HLS manifest for live stream"}, HTTPStatus.BAD_GATEWAY)
                    return
                cache_set(f"hls:{resolved_vid}", master)
                self._send_json({
                    "id":             info["id"],
                    "title":          info["title"],
                    "duration":       0,
                    "is_live":        True,
                    "hls_url":        f"/live.m3u8?id={vid}",
                    "qualities":      heights,
                    "video":          None,
                    "audio":          None,
                    "resume_sec":     0.0,
                    "in_watch_later": db.is_in_watch_later(resolved_vid),
                    "subtitles":      subtitles_meta,
                    "audio_tracks":   audio_tracks,
                })
                return

            vfmt, afmt = _pick_streams(info, None, codec, alang, max_fps=max_fps)

            # Register proxy URLs
            video_proxy = (
                register_proxy_url(
                    vfmt["url"],
                    vid=resolved_vid,
                    itag=vfmt.get("format_id"),
                    codec=codec,
                    format_id=vfmt.get("format_id"),
                )
                if vfmt
                else None
            )
            audio_proxy = (
                register_proxy_url(
                    afmt["url"],
                    vid=resolved_vid,
                    itag=afmt.get("format_id"),
                    codec=codec,
                    format_id=afmt.get("format_id"),
                )
                if afmt
                else None
            )

            qualities = _available_qualities(info, codec, max_fps=max_fps)
            alang_qs = f"&alang={urllib.parse.quote(alang)}" if alang != "orig" else ""
            fps_qs = f"&max_fps={int(max_fps) if max_fps.is_integer() else max_fps}" if max_fps is not None else ""

            self._send_json({
                "id":             info["id"],
                "title":          info["title"],
                "duration":       info["duration"],
                "codec":          codec,
                "alang":          alang,
                "max_fps":        max_fps,
                "qualities":      qualities,
                "mpd":            f"/manifest.mpd?id={vid}&codec={codec}{alang_qs}{fps_qs}",
                "remux":          f"/remux?id={vid}&codec={codec}{alang_qs}{fps_qs}",
                "resume_sec":     db.get_resume_sec(resolved_vid, info.get("duration")),
                "in_watch_later": db.is_in_watch_later(resolved_vid),
                "subtitles":      subtitles_meta,
                "audio_tracks":   audio_tracks,
                "video": {
                    "proxy": f"/proxy?k={video_proxy}" if video_proxy else None,
                    "ext":   vfmt.get("ext") if vfmt else None,
                    "height": vfmt.get("height") if vfmt else None,
                    "vcodec": vfmt.get("vcodec") if vfmt else None,
                } if vfmt else None,
                "audio": {
                    "proxy": f"/proxy?k={audio_proxy}" if audio_proxy else None,
                    "ext":   afmt.get("ext") if afmt else None,
                    "acodec": afmt.get("acodec") if afmt else None,
                } if afmt else None,
            })
        finally:
            print(f"[TIMING] /api/video {vid}: {time.monotonic() - t0:.2f}s", flush=True)

    # ------------------------------------------------------------------ HLS (live)
    def _send_playlist(self, text: str, base: str, host: str | None = None):
        data = _rewrite_m3u8(text, base, host).encode()
        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", "application/vnd.apple.mpegurl")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Content-Length", str(len(data)))
        self._cors_headers()
        self.end_headers()
        self.wfile.write(data)

    def _handle_live_m3u8(self, qs: dict):
        vid = (qs.get("id") or [""])[0].strip()
        if not vid:
            self._send_json({"error": "id required"}, HTTPStatus.BAD_REQUEST)
            return
        # Change 5: abs mode for file:// / external clients
        use_abs = self._abs_mode(qs)
        host = self._request_host() if use_abs else None

        url = cache_get(f"hls:{vid}")
        if not url:
            info = fetch_video_info(vid)
            url, _ = _extract_hls(info)
            if not url:
                self._send_json({"error": "no HLS manifest"}, HTTPStatus.NOT_FOUND)
                return
            cache_set(f"hls:{vid}", url)
        try:
            text, _ct, final = _http_get_text(url)
        except Exception:
            # manifest URL may have expired: refresh once
            _evict_video_cache(extract_video_id(vid))
            info = fetch_video_info(vid, force_refresh=True)
            url, _ = _extract_hls(info)
            if not url:
                self._send_json({"error": "no HLS manifest"}, HTTPStatus.NOT_FOUND)
                return
            cache_set(f"hls:{vid}", url)
            text, _ct, final = _http_get_text(url)
        self._send_playlist(text, final, host)

    def _handle_hls_proxy(self, qs: dict):
        tok = (qs.get("u") or [""])[0].strip()
        sig = (qs.get("s") or [""])[0].strip()
        try:
            real_url = _b64u_dec(tok)
            if not _is_valid_http_url(real_url):
                raise ValueError
        except Exception:
            self._send_json({"error": "bad u"}, HTTPStatus.BAD_REQUEST)
            return

        parsed_hls = urllib.parse.urlparse(real_url)
        if not sig or not hmac.compare_digest(sig, _hls_sig(real_url)) or not _is_allowed_hls_host(parsed_hls.hostname):
            self._send_json({"error": "forbidden"}, HTTPStatus.FORBIDDEN)
            return

        # Change 5: abs mode for playlist rewriting
        use_abs = self._abs_mode(qs)
        host = self._request_host() if use_abs else None

        req_headers = {"User-Agent": "Mozilla/5.0"}
        rng = self.headers.get("Range", "")
        if rng:
            req_headers["Range"] = rng

        # Use urllib3 pool if available (Change 2)
        if _POOL is not None:
            resp = None
            stream_complete = False
            try:
                cur_url = real_url
                for _hop in range(4):
                    resp = _POOL.request(
                        "GET",
                        cur_url,
                        headers=req_headers,
                        preload_content=False,
                        redirect=False,
                    )
                    if int(resp.status) in (301, 302, 303, 307, 308):
                        loc = (resp.headers.get("Location") or resp.headers.get("location") or "").strip()
                        try:
                            resp.close()
                        except Exception:
                            pass
                        resp.release_conn()
                        resp = None
                        if not loc:
                            self._send_json({"error": "bad redirect"}, HTTPStatus.BAD_GATEWAY)
                            return
                        next_url = urllib.parse.urljoin(cur_url, loc)
                        next_host = urllib.parse.urlparse(next_url).hostname
                        if not _is_valid_http_url(next_url) or not _is_allowed_hls_host(next_host):
                            self._send_json({"error": "forbidden redirect"}, HTTPStatus.FORBIDDEN)
                            return
                        cur_url = next_url
                        continue
                    break
                else:
                    self._send_json({"error": "too many redirects"}, HTTPStatus.BAD_GATEWAY)
                    return

                ct = resp.headers.get("Content-Type", "application/octet-stream")
                path_l = urllib.parse.urlparse(cur_url).path.lower()
                if "mpegurl" in ct.lower() or path_l.endswith(".m3u8"):
                    text_data = resp.data if hasattr(resp, "data") else b""
                    if not text_data:
                        chunks = []
                        for chunk in resp.stream(PROXY_CHUNK, decode_content=False):
                            chunks.append(chunk)
                        text_data = b"".join(chunks)
                    stream_complete = True
                    text = text_data.decode("utf-8", errors="replace")
                    self._send_playlist(text, cur_url, host)
                    return
                cl = resp.headers.get("Content-Length", "")
                cr = resp.headers.get("Content-Range", "")
                self.send_response(HTTPStatus.PARTIAL_CONTENT if resp.status == 206 else HTTPStatus.OK)
                self.send_header("Content-Type", ct)
                if cl:
                    self.send_header("Content-Length", cl)
                else:
                    self.send_header("Connection", "close")
                    self.close_connection = True
                if cr:
                    self.send_header("Content-Range", cr)
                self.send_header("Cache-Control", "no-cache")
                self._cors_headers()
                self.end_headers()
                try:
                    for chunk in resp.stream(PROXY_CHUNK, decode_content=False):
                        self.wfile.write(chunk)
                    stream_complete = True
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    self.close_connection = True
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                self.close_connection = True
            except Exception:
                try:
                    self.send_response(HTTPStatus.BAD_GATEWAY)
                    self.send_header("Content-Length", "0")
                    self._cors_headers()
                    self.end_headers()
                except Exception:
                    pass
            finally:
                if resp is not None:
                    if not stream_complete:
                        try:
                            resp.close()
                        except Exception:
                            pass
                    resp.release_conn()
            return

        # Fallback: urllib.request
        class _HlsRedirectGuard(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, req_in, fp, code, msg, hdrs_in, newurl):
                if not _is_valid_http_url(newurl) or not _is_allowed_hls_host(urllib.parse.urlparse(newurl).hostname):
                    raise urllib.error.HTTPError(newurl, 403, "Forbidden redirect", hdrs_in, None)
                return super().redirect_request(req_in, fp, code, msg, hdrs_in, newurl)

        opener = urllib.request.build_opener(_HlsRedirectGuard())
        req = urllib.request.Request(real_url, headers=req_headers)
        try:
            with opener.open(req, timeout=30) as up:
                ct = up.headers.get("Content-Type", "application/octet-stream")
                path_l = urllib.parse.urlparse(up.geturl()).path.lower()
                if "mpegurl" in ct.lower() or path_l.endswith(".m3u8"):
                    text = up.read().decode("utf-8", errors="replace")
                    self._send_playlist(text, up.geturl(), host)
                    return
                cl = up.headers.get("Content-Length", "")
                cr = up.headers.get("Content-Range", "")
                self.send_response(HTTPStatus.PARTIAL_CONTENT if up.status == 206 else HTTPStatus.OK)
                self.send_header("Content-Type", ct)
                if cl:
                    self.send_header("Content-Length", cl)
                else:
                    self.send_header("Connection", "close")
                    self.close_connection = True
                if cr:
                    self.send_header("Content-Range", cr)
                self.send_header("Cache-Control", "no-cache")
                self._cors_headers()
                self.end_headers()
                try:
                    while True:
                        chunk = up.read(PROXY_CHUNK)
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    pass
        except urllib.error.HTTPError as exc:
            self.send_response(exc.code)
            self.send_header("Content-Length", "0")
            self._cors_headers()
            self.end_headers()
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass
        except Exception:
            try:
                self.send_response(HTTPStatus.BAD_GATEWAY)
                self.send_header("Content-Length", "0")
                self._cors_headers()
                self.end_headers()
            except Exception:
                pass

    # ------------------------------------------------------------------ /proxy
    def _send_proxy_reinit(self):
        self.send_response(HTTPStatus.GONE)
        self.send_header("X-LowTube-Reinit", "1")
        self.send_header("Content-Length", "0")
        self._cors_headers()
        self.end_headers()

    def _send_proxy_retry(self, retry_after: int = 2):
        self.send_response(HTTPStatus.SERVICE_UNAVAILABLE)
        self.send_header("Retry-After", str(retry_after))
        self.send_header("Content-Length", "0")
        self._cors_headers()
        self.end_headers()

    def _recover_proxy_url(self, tok: str, failed_url: str) -> tuple[str | None, str]:
        """Evict stale caches and attempt singleflight lmt-verified URL recovery."""
        meta = resolve_proxy_meta(tok)
        _evict_proxy_cache_for_url(failed_url)
        vid = (meta or {}).get("vid", "")
        if vid:
            _evict_video_cache(vid)
        format_id = (meta or {}).get("format_id", "")
        itag = (meta or {}).get("itag", "")
        if not meta or not vid or (not format_id and not itag):
            return None, "reinit"

        codec = meta.get("codec", "auto")
        try:
            info = fetch_video_info(vid, codec=codec, force_refresh=True, allow_js_fallback=True)
        except Exception:
            return None, "retry"

        new_url = ""
        formats = info.get("formats") or []
        if format_id:
            for fmt in formats:
                if str(fmt.get("format_id") or "") == format_id and fmt.get("url"):
                    new_url = str(fmt["url"])
                    break
        if not new_url and itag and "-" not in format_id:
            for fmt in formats:
                f_url = str(fmt.get("url") or "")
                if f_url and (str(fmt.get("format_id") or "") == itag or _extract_itag(f_url) == itag):
                    new_url = f_url
                    break
        if not new_url:
            return None, "reinit"

        old_lmt = meta.get("lmt", "")
        new_lmt = _extract_lmt(new_url)
        if old_lmt and new_lmt and old_lmt == new_lmt:
            update_proxy_token_url(tok, new_url, new_lmt)
            return new_url, "ok"
        return None, "reinit"

    def _handle_proxy(self, qs: dict):
        tok = (qs.get("k") or [""])[0].strip()
        if not tok:
            self._send_json({"error": "k required"}, HTTPStatus.BAD_REQUEST)
            return
        real_url = resolve_proxy_token(tok)
        if not real_url:
            self._send_json({"error": "unknown token"}, HTTPStatus.NOT_FOUND)
            return
        if not _is_valid_http_url(real_url):
            self._send_json({"error": "invalid upstream url"}, HTTPStatus.FORBIDDEN)
            return

        range_hdr = self.headers.get("Range", "")
        upstream_headers = {"User-Agent": "Mozilla/5.0"}
        if range_hdr:
            upstream_headers["Range"] = range_hdr

        meta = resolve_proxy_meta(tok)
        vid = (meta or {}).get("vid", "")
        parsed_range = _MEDIA_PREFETCH_CACHE.parse_byte_range(range_hdr)
        prefetch_eligible = (
            _MEDIA_PREFETCH_CACHE.enabled
            and parsed_range is not None
            and parsed_range[1] is not None
        )
        if prefetch_eligible:
            r_start, r_end = parsed_range[0], parsed_range[1]
            assert r_end is not None
            _MEDIA_PREFETCH_CACHE.on_request_start(tok, vid, real_url, r_start, r_end)
            cached = _MEDIA_PREFETCH_CACHE.get_cached_range(tok, r_start, r_end)
            if cached is not None:
                c_data, c_ct, c_total = cached
                self.send_response(HTTPStatus.PARTIAL_CONTENT)
                self.send_header("Content-Type", c_ct or "application/octet-stream")
                self.send_header("Content-Length", str(len(c_data)))
                if c_total is not None:
                    self.send_header("Content-Range", f"bytes {r_start}-{r_end}/{c_total}")
                else:
                    self.send_header("Content-Range", f"bytes {r_start}-{r_end}/*")
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("X-LowTube-Cache", "HIT")
                self._cors_headers()
                self.end_headers()
                try:
                    self.wfile.write(c_data)
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    self.close_connection = True
                    _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                return

        # Use urllib3 pool if available (Change 2)
        if _POOL is not None:
            resp = None
            stream_complete = False
            active_url = real_url
            try:
                resp = _POOL.request(
                    "GET",
                    real_url,
                    headers=upstream_headers,
                    preload_content=False,
                    redirect=True,
                )

                # Transparent mid-stream 403/410 lmt-verified recovery
                if resp.status in (403, 410):
                    try:
                        resp.close()
                    except Exception:
                        pass
                    resp.release_conn()
                    resp = None
                    _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                    new_url, rec_status = self._recover_proxy_url(tok, real_url)
                    if rec_status == "retry":
                        self._send_proxy_retry(2)
                        return
                    if rec_status != "ok" or not new_url:
                        self._send_proxy_reinit()
                        return
                    active_url = new_url
                    resp = _POOL.request(
                        "GET",
                        new_url,
                        headers=upstream_headers,
                        preload_content=False,
                        redirect=True,
                    )
                    if resp.status in (403, 410):
                        _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                        self._send_proxy_reinit()
                        return

                ct  = resp.headers.get("Content-Type", "application/octet-stream")
                cl  = resp.headers.get("Content-Length", "")
                cr  = resp.headers.get("Content-Range", "")
                ar  = resp.headers.get("Accept-Ranges", "bytes")

                status = HTTPStatus.PARTIAL_CONTENT if resp.status == 206 else HTTPStatus.OK
                self.send_response(status)
                self.send_header("Content-Type", ct)
                if cl:
                    self.send_header("Content-Length", cl)
                else:
                    # Unknown length — connection must close after body (Change 1)
                    self.send_header("Connection", "close")
                    self.close_connection = True
                if cr:
                    self.send_header("Content-Range", cr)
                self.send_header("Accept-Ranges", ar)
                self._cors_headers()
                self.end_headers()

                try:
                    for chunk in resp.stream(PROXY_CHUNK, decode_content=False):
                        self.wfile.write(chunk)
                    stream_complete = True
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                    self.close_connection = True
                    _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                if stream_complete and prefetch_eligible and status == HTTPStatus.PARTIAL_CONTENT:
                    total_sz = _MEDIA_PREFETCH_CACHE.parse_content_range_total(cr)
                    if total_sz is not None and parsed_range is not None and parsed_range[1] is not None:
                        _MEDIA_PREFETCH_CACHE.record_upstream_and_schedule(
                            tok, vid, active_url, parsed_range[1] + 1, ct, total_sz
                        )
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                self.close_connection = True
                _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
            except Exception:
                _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                try:
                    self.send_response(HTTPStatus.BAD_GATEWAY)
                    self.send_header("Content-Length", "0")
                    self._cors_headers()
                    self.end_headers()
                except Exception:
                    pass
            finally:
                if resp is not None:
                    if not stream_complete:
                        try:
                            resp.close()
                        except Exception:
                            pass
                    resp.release_conn()
            return

        # Fallback: urllib.request
        cur_url = real_url
        for attempt in range(2):
            req = urllib.request.Request(cur_url, headers=upstream_headers)
            try:
                with urllib.request.urlopen(req, timeout=30) as upstream:
                    u_status  = upstream.status
                    u_headers = upstream.headers
                    if u_status in (403, 410):
                        _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                        if attempt == 0:
                            new_url, rec_status = self._recover_proxy_url(tok, cur_url)
                            if rec_status == "retry":
                                self._send_proxy_retry(2)
                                return
                            if rec_status == "ok" and new_url:
                                cur_url = new_url
                                continue
                        self._send_proxy_reinit()
                        return

                    ct  = u_headers.get("Content-Type", "application/octet-stream")
                    cl  = u_headers.get("Content-Length", "")
                    cr  = u_headers.get("Content-Range", "")

                    status = HTTPStatus.PARTIAL_CONTENT if u_status == 206 else HTTPStatus.OK
                    self.send_response(status)
                    self.send_header("Content-Type", ct)
                    if cl:
                        self.send_header("Content-Length", cl)
                    else:
                        self.send_header("Connection", "close")
                        self.close_connection = True
                    if cr:
                        self.send_header("Content-Range", cr)
                    self.send_header("Accept-Ranges", "bytes")
                    self._cors_headers()
                    self.end_headers()

                    stream_ok = False
                    try:
                        while True:
                            chunk = upstream.read(PROXY_CHUNK)
                            if not chunk:
                                break
                            self.wfile.write(chunk)
                        stream_ok = True
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                        _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                    if stream_ok and prefetch_eligible and status == HTTPStatus.PARTIAL_CONTENT:
                        total_sz = _MEDIA_PREFETCH_CACHE.parse_content_range_total(cr)
                        if total_sz is not None and parsed_range is not None and parsed_range[1] is not None:
                            _MEDIA_PREFETCH_CACHE.record_upstream_and_schedule(
                                tok, vid, cur_url, parsed_range[1] + 1, ct, total_sz
                            )
                return
            except urllib.error.HTTPError as exc:
                if exc.code in (403, 410):
                    _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                    if attempt == 0:
                        new_url, rec_status = self._recover_proxy_url(tok, cur_url)
                        if rec_status == "retry":
                            self._send_proxy_retry(2)
                            return
                        if rec_status == "ok" and new_url:
                            cur_url = new_url
                            continue
                    self._send_proxy_reinit()
                    return
                _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                self.send_response(exc.code)
                self.send_header("Content-Length", "0")
                self._cors_headers()
                self.end_headers()
                return
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                _MEDIA_PREFETCH_CACHE.cancel_stream(tok)
                return

    # ------------------------------------------------------------------ HEAD /proxy
    def _handle_proxy_head(self, qs: dict):
        tok = (qs.get("k") or [""])[0].strip()
        if not tok:
            self.send_response(HTTPStatus.BAD_REQUEST)
            self.send_header("Content-Length", "0")
            self._cors_headers()
            self.end_headers()
            return
        real_url = resolve_proxy_token(tok)
        if not real_url:
            self.send_response(HTTPStatus.NOT_FOUND)
            self.send_header("Content-Length", "0")
            self._cors_headers()
            self.end_headers()
            return
        if not _is_valid_http_url(real_url):
            self.send_response(HTTPStatus.FORBIDDEN)
            self.send_header("Content-Length", "0")
            self._cors_headers()
            self.end_headers()
            return

        req = urllib.request.Request(
            real_url,
            headers={"User-Agent": "Mozilla/5.0", "Range": "bytes=0-0"},
            method="HEAD",
        )
        try:
            with urllib.request.urlopen(req, timeout=15) as upstream:
                u_headers = upstream.headers
                ct  = u_headers.get("Content-Type", "application/octet-stream")
                cl  = u_headers.get("Content-Length", "")
                cr  = u_headers.get("Content-Range", "")
                self.send_response(HTTPStatus.OK)
                self.send_header("Content-Type", ct)
                if cl:
                    self.send_header("Content-Length", cl)
                if cr:
                    self.send_header("Content-Range", cr)
                self.send_header("Accept-Ranges", "bytes")
                self._cors_headers()
                self.end_headers()
        except Exception:
            self.send_response(HTTPStatus.BAD_GATEWAY)
            self.send_header("Content-Length", "0")
            self._cors_headers()
            self.end_headers()

    # ------------------------------------------------------------------ /manifest.mpd
    def _handle_mpd(self, qs: dict):
        vid = (qs.get("id") or [""])[0].strip()
        if not vid:
            self._send_json({"error": "id required"}, HTTPStatus.BAD_REQUEST)
            return
        t0 = time.monotonic()
        try:
            h_str = (qs.get("h") or [""])[0].strip()
            max_h = int(h_str) if h_str.isdigit() else None
            max_fps = _qs_max_fps(qs)
            sv_raw = (qs.get("simple_vp9") or [""])[0].strip().lower()
            if sv_raw in ("1", "true", "yes"):
                simple_vp9 = True
            elif sv_raw in ("0", "false", "no"):
                simple_vp9 = False
            else:
                simple_vp9 = _is_legacy_ua(self.headers.get("User-Agent", ""))
            # Change 5: absolute URLs for file:// / external clients
            use_abs = self._abs_mode(qs)
            host = self._request_host() if use_abs else None
            mpd = build_mpd(
                vid,
                max_h,
                _qs_codec(qs),
                host=host,
                alang=_qs_alang(qs),
                max_fps=max_fps,
                simple_vp9=simple_vp9,
            )
            data = mpd.encode()
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "application/dash+xml; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self._cors_headers()
            self.end_headers()
            self.wfile.write(data)
        finally:
            print(f"[TIMING] /manifest.mpd {vid}: {time.monotonic() - t0:.2f}s", flush=True)

    # ------------------------------------------------------------------ /remux
    def _handle_remux(self, qs: dict):
        """Stream a remuxed fragmented MP4 via ffmpeg -c copy (no transcode)."""
        import subprocess

        vid = (qs.get("id") or [""])[0].strip()
        if not vid:
            self._send_json({"error": "id required"}, HTTPStatus.BAD_REQUEST)
            return

        h_str = (qs.get("h") or [""])[0].strip()
        max_h = int(h_str) if h_str.isdigit() else None
        max_fps = _qs_max_fps(qs)

        codec = _qs_codec(qs)
        alang = _qs_alang(qs)
        info = fetch_video_info(vid, codec=codec)
        vfmt, afmt = _pick_streams(info, max_h, codec, alang, max_fps=max_fps)

        ffmpeg_path = _FFMPEG_PATH
        if not ffmpeg_path or not os.path.isfile(ffmpeg_path):
            self._send_json({"error": "ffmpeg not found"}, HTTPStatus.NOT_FOUND)
            return

        cmd = [ffmpeg_path, "-hide_banner", "-loglevel", "error"]

        if vfmt:
            cmd += ["-i", vfmt["url"]]
        if afmt:
            cmd += ["-i", afmt["url"]]

        cmd += ["-c", "copy"]
        if afmt and "opus" in (afmt.get("acodec") or "").lower():
            cmd += ["-strict", "-2"]
        cmd += [
            "-movflags", "frag_keyframe+empty_moov+faststart",
            "-f", "mp4",
            "pipe:1",
        ]

        # Change 1: remux has unknown length → Connection: close
        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("Connection", "close")
        self.close_connection = True
        self._cors_headers()
        self.end_headers()

        try:
            proc = subprocess.Popen(
                cmd,
                stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL,
            )
            try:
                while True:
                    chunk = proc.stdout.read(PROXY_CHUNK)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                pass
            finally:
                proc.stdout.close()
                proc.wait()
        except Exception:
            pass

    # ------------------------------------------------------------------ helpers
    def _cors_preflight(self):
        """Change 4: OPTIONS with full CORS + PNA headers."""
        self.send_response(HTTPStatus.NO_CONTENT)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS, HEAD")
        self.send_header("Access-Control-Allow-Headers", "Range, Content-Type")
        self.send_header("Access-Control-Expose-Headers", "Content-Range, Content-Length, Accept-Ranges, X-LowTube-Reinit")
        self.send_header("Access-Control-Allow-Private-Network", "true")
        self.send_header("Access-Control-Max-Age", "86400")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def _cors_headers(self):
        """Change 4: full CORS + PNA on every response."""
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS, HEAD")
        self.send_header("Access-Control-Allow-Headers", "Range, Content-Type")
        self.send_header("Access-Control-Expose-Headers", "Content-Range, Content-Length, Accept-Ranges, X-LowTube-Reinit")
        self.send_header("Access-Control-Allow-Private-Network", "true")

    def _send_json(self, obj: Any, status: HTTPStatus = HTTPStatus.OK, *, close_conn: bool = False):
        data = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        if close_conn:
            self.send_header("Connection", "close")
            self.close_connection = True
        self._cors_headers()
        self.end_headers()
        self.wfile.write(data)

    def _read_raw_body(self, max_bytes: int) -> tuple[bytes | None, bool]:
        try:
            length = int(self.headers.get("Content-Length", 0))
        except (TypeError, ValueError):
            return None, False
        if length < 0:
            return None, False
        if length > max_bytes:
            return None, True
        if length == 0:
            return b"", False
        return self.rfile.read(length), False

    def _read_json_body(self) -> dict:
        try:
            length = int(self.headers.get("Content-Length", 0))
            if length > 0:
                body = self.rfile.read(length)
                return json.loads(body.decode("utf-8"))
        except Exception:
            pass
        return {}

    def _handle_ping(self):
        self._send_json({
            "app": "LowTube_TV",
            "port": PORT,
            "tv_online": _tv_is_online(),
        })

    def _handle_get_tv_state(self, qs: dict):
        req_dev_raw = (qs.get("device_id") or [""])[0].strip()
        now = time.monotonic()
        with _tv_lock:
            ordered = _sorted_tv_devices_unlocked(now)
            devices = [_device_summary_unlocked(e, now) for e in ordered]
            active_id = ordered[0]["device_id"] if ordered else "default"

            if req_dev_raw:
                target_id = _sanitize_device_id(req_dev_raw)
                entry = _tv_devices.get(target_id)
            else:
                target_id = active_id
                entry = ordered[0] if ordered else None

            if entry is not None:
                st = entry["state"]
                online = (now - entry["last_seen"]) < _TV_DEVICE_ONLINE_TTL
                dev_name = entry["device_name"] or entry["device_id"]
            else:
                st = _make_empty_tv_state()
                online = False
                dev_name = ""

            data = {
                "device_id": target_id,
                "device_name": dev_name,
                "active_device_id": active_id,
                "devices": devices,
                "tv_online": online,
                "video_id": st.get("video_id"),
                "title": st.get("title", ""),
                "thumb": st.get("thumb", ""),
                "playing": st.get("playing", False),
                "current_time": st.get("current_time", 0),
                "duration": st.get("duration", 0),
                "volume": st.get("volume", 1.0),
                "quality": st.get("quality"),
                "qualities": st.get("qualities", []),
                "speed": st.get("speed", 1.0),
                "mode": st.get("mode", "dash"),
                "is_live": bool(st.get("is_live", False)),
                "codec": st.get("codec", "auto"),
                "max_fps": int(st.get("max_fps", 60)) if st.get("max_fps") in (0, 30, 60) else 60,
                "client_caps": st.get("client_caps"),
                "queue": list(_playback_queue),
            }
        self._send_json(data)

    def _handle_post_tv_state(self, qs: dict):
        body = self._read_json_body()
        raw_dev = body.get("device_id") if body.get("device_id") is not None else (qs.get("device_id") or [""])[0]
        dev_id = _sanitize_device_id(raw_dev)
        dev_name = _sanitize_device_name(body.get("device_name"))
        now = time.monotonic()
        prefetch_target: tuple[str, str] | None = None
        with _tv_lock:
            entry = _get_or_create_tv_device_unlocked(dev_id, dev_name)
            entry["last_seen"] = now
            st = entry["state"]
            for k in ("video_id", "title", "thumb", "playing", "current_time",
                      "duration", "volume", "quality", "qualities", "speed", "mode", "is_live", "codec"):
                if k in body:
                    st[k] = body[k]
            if "max_fps" in body:
                raw_fps = body.get("max_fps")
                if raw_fps is not None and not isinstance(raw_fps, bool):
                    try:
                        fps_num = float(raw_fps)
                        if math.isfinite(fps_num) and fps_num.is_integer() and int(fps_num) in (0, 30, 60):
                            st["max_fps"] = int(fps_num)
                    except (TypeError, ValueError):
                        pass
            if "client_caps" in body:
                st["client_caps"] = _sanitize_client_caps(body.get("client_caps"))

            cur_vid = str(st.get("video_id") or "").strip()
            is_live = bool(st.get("is_live", False))
            try:
                dur = float(st.get("duration") or 0)
                cur = float(st.get("current_time") or 0)
            except (TypeError, ValueError):
                dur = 0.0
                cur = 0.0
            if (
                cur_vid
                and not is_live
                and dur > 0
                and cur >= 0
                and (dur - cur) <= 45.0
                and _playback_queue
                and cur_vid not in _prefetch_triggered_for
            ):
                next_id = _playback_queue[0].get("id")
                if next_id:
                    if len(_prefetch_triggered_for) >= 64:
                        _prefetch_triggered_for.clear()
                    _prefetch_triggered_for.add(cur_vid)
                    prefetch_target = (next_id, str(st.get("codec") or "auto"))

        if prefetch_target is not None:
            schedule_prefetch(prefetch_target[0], prefetch_target[1])
        self._send_json({"ok": True, "device_id": dev_id})

    def _handle_get_tv_commands(self, qs: dict):
        dev_id = _sanitize_device_id((qs.get("device_id") or [""])[0])
        has_after = "after" in qs
        after_seq = 0
        if has_after:
            after_str = (qs.get("after") or ["0"])[0].strip()
            try:
                after_seq = int(after_str)
            except ValueError:
                after_seq = 0

        with _tv_lock:
            entry = _tv_devices.get(dev_id)
            if entry is None:
                cmds: list[dict[str, Any]] = []
                latest = 0
            elif not has_after:
                cmds = [dict(c) for c in entry["commands"]]
                entry["commands"].clear()
                latest = entry["command_seq"]
            elif after_seq == -1:
                cmds = []
                latest = entry["command_seq"]
            else:
                cmds = [dict(c) for c in entry["commands"] if c["seq"] > after_seq]
                entry["commands"] = [c for c in entry["commands"] if c["seq"] > after_seq]
                latest = entry["command_seq"]

        self._send_json({
            "commands": cmds,
            "latest_seq": latest,
            "device_id": dev_id,
        })

    def _handle_post_tv_cmd(self, qs: dict):
        cmd = self._read_json_body()
        cmd_type = (cmd.get("type") or cmd.get("action") or cmd.get("command") or cmd.get("cmd") or "").lower()
        if not cmd_type:
            self._send_json({"error": "type required"}, HTTPStatus.BAD_REQUEST)
            return

        cmd["type"] = cmd_type

        if cmd_type == "codec":
            val = str(cmd.get("value") or "").strip().lower()
            if val not in _CODECS:
                self._send_json({"error": "value must be auto|av1|vp9|h264"}, HTTPStatus.BAD_REQUEST)
                return
            cmd["value"] = val
        elif cmd_type == "max_fps":
            raw_fps = cmd.get("value")
            if raw_fps is None or isinstance(raw_fps, bool):
                self._send_json({"error": "value must be 0, 30, or 60"}, HTTPStatus.BAD_REQUEST)
                return
            try:
                fps_num = float(raw_fps)
            except (TypeError, ValueError):
                self._send_json({"error": "value must be 0, 30, or 60"}, HTTPStatus.BAD_REQUEST)
                return
            if not math.isfinite(fps_num) or not fps_num.is_integer() or int(fps_num) not in (0, 30, 60):
                self._send_json({"error": "value must be 0, 30, or 60"}, HTTPStatus.BAD_REQUEST)
                return
            cmd["value"] = int(fps_num)

        # If play command contains a full YouTube URL, extract video ID server-side
        if cmd_type == "play":
            raw_id = cmd.get("id") or cmd.get("url") or ""
            extracted = extract_video_id(raw_id)
            if extracted:
                cmd["id"] = extracted
                if not cmd.get("thumb"):
                    cmd["thumb"] = f"https://i.ytimg.com/vi/{extracted}/mqdefault.jpg"

        raw_dev = cmd.get("device_id") if cmd.get("device_id") is not None else (qs.get("device_id") or [""])[0]
        now = time.monotonic()
        with _tv_lock:
            if str(raw_dev or "").strip():
                target_id = _sanitize_device_id(raw_dev)
            else:
                ordered = _sorted_tv_devices_unlocked(now)
                target_id = ordered[0]["device_id"] if ordered else "default"

            entry = _get_or_create_tv_device_unlocked(target_id)
            if cmd_type == "codec":
                entry["state"]["codec"] = cmd["value"]
            elif cmd_type == "max_fps":
                entry["state"]["max_fps"] = cmd["value"]

            entry["command_seq"] += 1
            seq = entry["command_seq"]
            queued_cmd = dict(cmd)
            queued_cmd["seq"] = seq
            queued_cmd["device_id"] = target_id
            entry["commands"].append(queued_cmd)
            if len(entry["commands"]) > 50:
                entry["commands"].pop(0)

        self._send_json({"ok": True, "seq": seq, "device_id": target_id})

    def _handle_post_tv_queue(self):
        body = self._read_json_body()
        action = (body.get("action") or body.get("type") or "").lower()
        item = body.get("item") or {}
        if not item and "id" in body:
            item = {
                "id": body.get("id"),
                "title": body.get("title", ""),
                "thumb": body.get("thumb", ""),
            }

        raw_dev = str(body.get("device_id") or "").strip()
        popped = None
        prefetch_target: tuple[str, str] | None = None
        now = time.monotonic()
        with _tv_lock:
            prev_head_id = _playback_queue[0].get("id") if _playback_queue else None
            if action == "add":
                if item.get("id"):
                    item["id"] = extract_video_id(item["id"])
                    if not item.get("thumb"):
                        item["thumb"] = f"https://i.ytimg.com/vi/{item['id']}/mqdefault.jpg"
                    _playback_queue.append(item)
            elif action == "play_next":
                if item.get("id"):
                    item["id"] = extract_video_id(item["id"])
                    if not item.get("thumb"):
                        item["thumb"] = f"https://i.ytimg.com/vi/{item['id']}/mqdefault.jpg"
                    _playback_queue.insert(0, item)
            elif action == "remove":
                idx = body.get("index")
                if idx is not None and 0 <= idx < len(_playback_queue):
                    _playback_queue.pop(idx)
                elif item.get("id"):
                    target_id = extract_video_id(item["id"])
                    for i, q_item in enumerate(_playback_queue):
                        if q_item.get("id") == target_id:
                            _playback_queue.pop(i)
                            break
            elif action == "clear":
                _playback_queue.clear()
            elif action == "pop_next":
                if _playback_queue:
                    popped = _playback_queue.pop(0)

            if action in ("add", "play_next", "remove", "clear"):
                targets = (
                    [_get_or_create_tv_device_unlocked(_sanitize_device_id(raw_dev))]
                    if raw_dev
                    else list(_tv_devices.values())
                )
                for entry in targets:
                    entry["command_seq"] += 1
                    entry["commands"].append({"seq": entry["command_seq"], "type": "queue_update"})
                    if len(entry["commands"]) > 50:
                        entry["commands"].pop(0)

            new_head_id = _playback_queue[0].get("id") if _playback_queue else None
            if new_head_id and (new_head_id != prev_head_id or action in ("play_next", "pop_next")):
                if raw_dev:
                    dev_entry = _tv_devices.get(_sanitize_device_id(raw_dev))
                else:
                    ordered = _sorted_tv_devices_unlocked(now)
                    dev_entry = ordered[0] if ordered else None
                codec_pref = str(dev_entry["state"].get("codec") or "auto") if dev_entry else "auto"
                prefetch_target = (new_head_id, codec_pref)

            current_queue = list(_playback_queue)

        if prefetch_target is not None:
            schedule_prefetch(prefetch_target[0], prefetch_target[1])

        self._send_json({
            "ok": True,
            "item": popped,
            "queue": current_queue,
        })

    def _handle_get_tv_queue(self):
        with _tv_lock:
            q = list(_playback_queue)
        self._send_json({"ok": True, "queue": q})


class _LowTubeServer(http.server.ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True
    request_queue_size = 64


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------
def _parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="LowTube TV Server")
    parser.add_argument("port", nargs="?", type=int, default=None, help="Listen port")
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--no-account", action="store_true", help="Run anonymously without cookies")
    group.add_argument("--firefox-profile", metavar="NAME_OR_PATH", help="Firefox profile name or directory path")
    group.add_argument("--cookies", metavar="PATH", help="Path to Netscape cookies.txt file")
    js_group = parser.add_mutually_exclusive_group()
    js_group.add_argument("--js-always", action="store_true", help="Always attach JS runtime to yt-dlp")
    js_group.add_argument("--no-js", action="store_true", help="Disable JS runtime completely")
    return parser.parse_args(argv)


def configure_js(args: argparse.Namespace) -> None:
    """Configure yt-dlp JS runtime mode from CLI flags."""
    global _FALLBACK_JS_RUNTIME, _JS_ALWAYS, _JS_MODE
    if args.no_js:
        _FALLBACK_JS_RUNTIME = None
        _JS_ALWAYS = False
        _YDL_OPTS_BASE.pop("js_runtimes", None)
        _JS_MODE = "disabled"
    elif args.js_always:
        _JS_ALWAYS = True
        if _FALLBACK_JS_RUNTIME is not None:
            _YDL_OPTS_BASE["js_runtimes"] = _FALLBACK_JS_RUNTIME
            _JS_MODE = f"always: {next(iter(_FALLBACK_JS_RUNTIME))}"
        else:
            _YDL_OPTS_BASE.pop("js_runtimes", None)
            _JS_MODE = "always: none"
    else:
        _JS_ALWAYS = False
        _YDL_OPTS_BASE.pop("js_runtimes", None)
        _JS_MODE = (
            f"fast/fallback: {next(iter(_FALLBACK_JS_RUNTIME))}"
            if _FALLBACK_JS_RUNTIME
            else "fast/fallback: none"
        )
    _close_all_ydl_lanes()


def get_local_lan_ip() -> str:
    """Return the host's primary private LAN IPv4 address for startup URLs."""
    sock = None
    try:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.connect(("8.8.8.8", 80))
        candidate = sock.getsockname()[0]
        addr = ipaddress.IPv4Address(candidate)
        if not addr.is_unspecified and not addr.is_loopback and not addr.is_link_local:
            return candidate
    except OSError:
        pass
    except ValueError:
        pass
    finally:
        if sock is not None:
            try:
                sock.close()
            except OSError:
                pass

    try:
        infos = socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)
    except OSError:
        infos = []
    for info in infos:
        raw_ip = info[4][0]
        try:
            addr = ipaddress.IPv4Address(raw_ip)
        except ValueError:
            continue
        if addr.is_private and not addr.is_loopback and not addr.is_link_local and not addr.is_unspecified:
            return raw_ip

    return "127.0.0.1"


def format_startup_banner(bind_host: str, port: int) -> list[str]:
    """Build ready-to-open startup URLs without exposing wildcard bind hosts."""
    display_host = get_local_lan_ip() if bind_host in ("0.0.0.0", "", "::") else bind_host
    return [
        f"LowTube TV  →  http://{display_host}:{port}/tv",
        f"Remote UI   →  http://{display_host}:{port}/remote",
        f"Local PC    →  http://127.0.0.1:{port}/tv",
        f"API base    →  http://{display_host}:{port}/api/",
    ]


def main():
    global PORT
    args = _parse_args()
    if args.port is not None:
        PORT = args.port
    configure_js(args)
    configure_account(args)
    get_db()

    start_udp_discovery_responder()
    start_rss_poller()
    bind_host = "0.0.0.0"
    server = _LowTubeServer((bind_host, PORT), LowTubeHandler)
    for line in format_startup_banner(bind_host, PORT):
        print(line)
    print(f"Account     →  {ACCOUNT_INFO['source']} ({ACCOUNT_INFO['label']})")
    print(f"JS runtime  →  {_JS_MODE}")
    print(f"bin PATH    →  {_BIN}")
    print(f"DB path     →  {DB_PATH}")
    print(f"urllib3 pool → {'active (keep-alive)' if _URLLIB3_AVAILABLE else 'unavailable (urllib.request fallback)'}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down.")
    finally:
        server.server_close()
        stop_rss_poller()
        close_db()
        _close_all_ydl_lanes()


if __name__ == "__main__":
    main()
