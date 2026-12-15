"""
A copy of phone dictations on the laptop, listed on the PC app's Phone page.

Kept only when the phone's "Save a copy on the laptop" switch is on. It is a separate
file (%APPDATA%\\WispernoPro\\PhoneLink\\phone_dictations.db), never the PC app's own
history, with the recordings of the newest few (and of saved ones) beside it.
"""

import sqlite3
import threading
import time
import wave
from pathlib import Path
from typing import Dict, List, Optional

from store import home_dir

SCHEMA = """
CREATE TABLE IF NOT EXISTS phone_dictations (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    timestamp TEXT NOT NULL,
    device_name TEXT NOT NULL DEFAULT '',
    target_app TEXT NOT NULL DEFAULT '',
    raw_transcript TEXT NOT NULL DEFAULT '',
    polished_transcript TEXT NOT NULL DEFAULT '',
    duration_seconds REAL NOT NULL DEFAULT 0,
    latency_ms REAL NOT NULL DEFAULT 0,
    cleanup TEXT NOT NULL DEFAULT ''
);
"""

_lock = threading.Lock()


def db_path() -> Path:
    return home_dir() / "phone_dictations.db"


def _open(path: Optional[Path] = None) -> sqlite3.Connection:
    conn = sqlite3.connect(str(path or db_path()))
    conn.executescript(SCHEMA)
    have = {row[1] for row in conn.execute("PRAGMA table_info(phone_dictations)")}
    for column in ("is_pinned", "is_favorite"):
        if column not in have:  # a file from before they existed
            conn.execute(f"ALTER TABLE phone_dictations ADD COLUMN {column} INTEGER NOT NULL DEFAULT 0")
    return conn


def add(device_name: str, target_app: str, result: Dict, path: Optional[Path] = None) -> int:
    with _lock:
        conn = _open(path)
        try:
            cur = conn.execute(
                "INSERT INTO phone_dictations (timestamp, device_name, target_app, raw_transcript, polished_transcript,"
                " duration_seconds, latency_ms, cleanup) VALUES (?,?,?,?,?,?,?,?)",
                (time.strftime("%Y-%m-%dT%H:%M:%S"), device_name[:40], target_app[:120], result.get("raw", ""),
                 result.get("text", ""), float(result.get("seconds", 0)), float(result.get("total_ms", 0)),
                 result.get("cleanup", "")),
            )
            conn.commit()
            return cur.lastrowid
        finally:
            conn.close()


def recent(limit: int = 200, path: Optional[Path] = None) -> List[Dict]:
    p = path or db_path()
    if not p.exists():
        return []
    conn = sqlite3.connect(f"{p.as_uri()}?mode=ro", uri=True)
    conn.row_factory = sqlite3.Row
    try:
        return [dict(r) for r in conn.execute("SELECT * FROM phone_dictations ORDER BY id DESC LIMIT ?", (limit,))]
    finally:
        conn.close()


def _change(sql: str, args: tuple, path: Optional[Path] = None) -> bool:
    if not (path or db_path()).exists():
        return False
    with _lock:
        conn = _open(path)
        try:
            cur = conn.execute(sql, args)
            conn.commit()
            return cur.rowcount > 0
        finally:
            conn.close()


def toggle(row_id: int, column: str) -> None:
    assert column in ("is_pinned", "is_favorite")
    _change(f"UPDATE phone_dictations SET {column} = 1 - {column} WHERE id = ?", (row_id,))


def update_text(row_id: int, raw: str, text: str) -> None:
    _change("UPDATE phone_dictations SET raw_transcript = ?, polished_transcript = ? WHERE id = ?", (raw, text, row_id))


def delete(row_id: int) -> bool:
    audio_path(row_id).unlink(missing_ok=True)
    return _change("DELETE FROM phone_dictations WHERE id = ?", (row_id,))


# --- recordings -----------------------------------------------------------------------------------------------

def audio_path(row_id: int) -> Path:
    return db_path().parent / "recordings" / f"{int(row_id)}.wav"


def save_audio(row_id: int, pcm: bytes, keep: int) -> None:
    """16 kHz mono 16-bit, as the phone sends it. Keeps the newest `keep` and the saved ones; 0 keeps none."""
    if keep > 0 and pcm:
        audio_path(row_id).parent.mkdir(parents=True, exist_ok=True)
        with wave.open(str(audio_path(row_id)), "wb") as wav:
            wav.setnchannels(1)
            wav.setsampwidth(2)
            wav.setframerate(16000)
            wav.writeframes(pcm)
    prune(keep)


def prune(keep: int) -> None:
    folder = db_path().parent / "recordings"
    if not folder.exists():
        return
    clips = sorted((p for p in folder.glob("*.wav") if p.stem.isdigit()), key=lambda p: int(p.stem), reverse=True)
    saved = set()
    if keep > 0 and db_path().exists():
        with _lock:
            conn = _open()
            try:
                saved = {str(r[0]) for r in conn.execute("SELECT id FROM phone_dictations WHERE is_pinned OR is_favorite")}
            finally:
                conn.close()
    for old in clips[max(keep, 0):]:
        if old.stem not in saved:
            old.unlink(missing_ok=True)
