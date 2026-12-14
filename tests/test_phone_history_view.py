"""
Phone dictations show in the PC History only when "Show phone dictations in History" is on.

Run through tests/run_all.py (it uses a throwaway %APPDATA%).
"""

import os
import sys
import tempfile
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
_home = tempfile.mkdtemp(prefix="phone-view-")
os.environ["WISPERNO_PHONE_LINK_HOME"] = _home
ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "mobile" / "phone_link"))
sys.path.insert(1, str(ROOT / "mobile" / "phone_link" / ".deps"))  # Phone Link's own packages

from PySide6.QtCore import QObject, Signal  # noqa: E402
from PySide6.QtWidgets import QApplication, QLabel  # noqa: E402

import phone_history  # noqa: E402
from src import phone_source  # noqa: E402
from src.database import WispernoDB  # noqa: E402
from src.ui.history_tab import SHOW_PHONE_SETTING, HistoryTab  # noqa: E402


class _Engine(QObject):
    retranscribed = Signal(dict)
    retranscribe_failed = Signal(str)

    def __init__(self, db):
        super().__init__()
        self.db = db


def texts(tab):
    return [r["polished_transcript"] for r in tab._rows]


def main():
    app = QApplication.instance() or QApplication([])
    db = WispernoDB(Path(tempfile.mkdtemp()) / "wisperno.db")
    db.add_history(timestamp="2026-01-01T10:00:00", duration_seconds=1.0, raw_transcript="from the laptop",
                   polished_transcript="From the laptop.", mode_used="raw", latency_ms=10)
    phone_history.add("Phone", "com.whatsapp", {"raw": "from the phone", "text": "From the phone.", "seconds": 1, "total_ms": 500})

    tab = HistoryTab(_Engine(db))
    assert texts(tab) == ["From the laptop."], texts(tab)  # off by default
    assert tab._filter_buttons["phone"].isHidden()

    db.set_setting(SHOW_PHONE_SETTING, "1")
    tab.refresh()
    assert texts(tab) == ["From the phone.", "From the laptop."], texts(tab)
    assert not tab._filter_buttons["phone"].isHidden()
    tab._set_filter("phone")
    assert texts(tab) == ["From the phone."]
    badges = [w.text() for w in tab.list_container.findChildren(QLabel)]
    assert any("PHONE \u00b7 WHATSAPP" == b for b in badges), badges

    row_id = tab._rows[0]["id"]
    tab._delete(row_id)
    assert phone_source.list_rows() == [] and len(db.list_history()) == 1  # only the phone copy went

    phone_history.add("Phone", "", {"raw": "again", "text": "Again.", "seconds": 1, "total_ms": 500})
    db.set_setting(SHOW_PHONE_SETTING, "0")
    tab.refresh()
    assert tab._filter_mode == "all" and texts(tab) == ["From the laptop."]
    app.processEvents()
    print("ok")


if __name__ == "__main__":
    main()
