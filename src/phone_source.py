"""
Phone dictations for the Phone page. They live in the separate database Phone Link writes when the
phone's "Save a copy on the laptop" is on; this never touches wisperno.db, so they never show in History.

Rows are shaped like history rows, with entry_type="phone" and a "phone-<n>" id.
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


def number(row_id) -> Optional[int]:
    """The database id inside "phone-<n>", or None for anything else."""
    text = str(row_id)
    return int(text[6:]) if text.startswith("phone-") else None


def list_rows(search: Optional[str] = None, only: str = "", limit: int = 500, path: Optional[Path] = None) -> List[Dict]:
    """Pinned first, then newest. `only`: "", "pinned" or "favorites". A missing or damaged file means none."""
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
        sql += " ORDER BY id DESC"
        rows = [dict(r) for r in conn.execute(sql, args).fetchall()]
    except sqlite3.Error:
        return []
    finally:
        conn.close()
    out = [{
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
        "is_pinned": r.get("is_pinned", 0),
        "is_favorite": r.get("is_favorite", 0),
        "mode_used": "",
    } for r in rows]
    if only == "pinned":
        out = [r for r in out if r["is_pinned"]]
    elif only == "favorites":
        out = [r for r in out if r["is_favorite"]]
    return sorted(out, key=lambda r: not r["is_pinned"])[:limit]  # stable: newest first within each half
