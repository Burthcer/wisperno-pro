"""
Phone dictations for the PC app's History (Settings -> "Show phone dictations in History", off by default).

Reads the separate database Phone Link writes when the phone's "Keep a copy on the laptop" is on; it never
touches wisperno.db. Rows are shaped like history rows, with entry_type="phone" and a "phone-<n>" id.
See mobile/pc_provision/DESIGN.md.
"""

import os
import sqlite3
from pathlib import Path
from typing import Dict, List, Optional


def default_path() -> Path:
    base = os.environ.get("WISPERNO_PHONE_LINK_HOME")
    if base:
        return Path(base) / "phone_dictations.db"
    return Path(os.environ.get("APPDATA", str(Path.home()))) / "WispernoPro" / "PhoneLink" / "phone_dictations.db"


def list_rows(search: Optional[str] = None, limit: int = 500, path: Optional[Path] = None) -> List[Dict]:
    """Phone dictations, newest first. Never raises: a missing or damaged file just means none."""
    p = path or default_path()
    if not p.exists():
        return []
    try:
        conn = sqlite3.connect(f"{p.as_uri()}?mode=ro", uri=True)
    except sqlite3.Error:
        return []
    conn.row_factory = sqlite3.Row
    try:
        sql = "SELECT * FROM phone_dictations"
        args: list = []
        if search:
            sql += " WHERE polished_transcript LIKE ? OR raw_transcript LIKE ?"
            args += [f"%{search}%", f"%{search}%"]
        sql += " ORDER BY id DESC LIMIT ?"
        args.append(limit)
        rows = conn.execute(sql, args).fetchall()
    except sqlite3.Error:
        return []
    finally:
        conn.close()
    return [{
        "id": f"phone-{r['id']}",
        "timestamp": r["timestamp"],
        "raw_transcript": r["raw_transcript"],
        "polished_transcript": r["polished_transcript"],
        "duration_seconds": r["duration_seconds"],
        "latency_ms": r["latency_ms"],
        "entry_type": "phone",
        "word_count": len(r["polished_transcript"].split()),
        "source": "phone",
        "source_device": r["device_name"],
        "target_app": r["target_app"],
        "is_pinned": 0,
        "is_favorite": 0,
        "mode_used": "",
    } for r in rows]


def merge_by_time(pc_rows: List[Dict], phone_rows: List[Dict]) -> List[Dict]:
    """For the "All" filter when the setting is on: pinned first (as History does), then newest first."""
    return sorted(pc_rows + phone_rows, key=lambda r: (r.get("is_pinned") or 0, str(r.get("timestamp", ""))), reverse=True)


def delete(row_id: str, path: Optional[Path] = None) -> bool:
    if not str(row_id).startswith("phone-"):
        return False
    p = path or default_path()
    if not p.exists():
        return False
    conn = sqlite3.connect(str(p))
    try:
        cur = conn.execute("DELETE FROM phone_dictations WHERE id = ?", (int(str(row_id)[6:]),))
        conn.commit()
        return cur.rowcount > 0
    finally:
        conn.close()
