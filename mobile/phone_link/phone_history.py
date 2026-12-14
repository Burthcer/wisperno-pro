"""
Optional: a copy of phone dictations on the laptop, for a future "Phone" view in the PC app.

Off unless the phone's "Also keep on laptop" switch is on. It is a separate file
(%APPDATA%\\WispernoPro\\PhoneLink\\phone_dictations.db), never the PC app's own
history, so the PC app keeps showing only laptop dictations until someone wires in
the provision described in mobile/pc_provision/DESIGN.md.
"""

import sqlite3
import threading
import time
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


def add(device_name: str, target_app: str, result: Dict, path: Optional[Path] = None) -> None:
    with _lock:
        conn = sqlite3.connect(str(path or db_path()))
        try:
            conn.executescript(SCHEMA)
            conn.execute(
                "INSERT INTO phone_dictations (timestamp, device_name, target_app, raw_transcript, polished_transcript,"
                " duration_seconds, latency_ms, cleanup) VALUES (?,?,?,?,?,?,?,?)",
                (time.strftime("%Y-%m-%dT%H:%M:%S"), device_name[:40], target_app[:120], result.get("raw", ""),
                 result.get("text", ""), float(result.get("seconds", 0)), float(result.get("total_ms", 0)),
                 result.get("cleanup", "")),
            )
            conn.commit()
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
