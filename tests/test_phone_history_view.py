"""
Phone dictations are listed on the Phone page (search, pin, favourite, delete, saved audio) and never in History.

Run through tests/run_all.py (it uses a throwaway %APPDATA%).
"""

import os
import sys
import tempfile
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ["WISPERNO_PHONE_LINK_HOME"] = tempfile.mkdtemp(prefix="phone-view-")
ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "mobile" / "phone_link"))
sys.path.insert(1, str(ROOT / "mobile" / "phone_link" / ".deps"))  # Phone Link's own packages

from PySide6.QtCore import QObject, Signal  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

import phone_history  # noqa: E402
from src import phone_source  # noqa: E402
from src.database import WispernoDB  # noqa: E402
from src.ui.history_tab import HistoryTab  # noqa: E402
from src.ui.phone_tab import PhoneTab  # noqa: E402


class _Phone(QObject):
    changed = Signal()
    enabled = listening = False
    status = "Off"

    def paired_phones(self):
        return []


class _Engine(QObject):
    retranscribed = Signal(dict)
    retranscribe_failed = Signal(str)
    history_added = Signal(dict)

    def __init__(self, db):
        super().__init__()
        self.db = db
        self.phone = _Phone()


def texts(tab):
    return [r["polished_transcript"] for r in tab._rows]


def say(text, pcm=b"\x00\x00" * 1600, keep=2):
    row = phone_history.add("Phone", "com.whatsapp", {"raw": text.lower(), "text": text, "seconds": 1, "total_ms": 500})
    phone_history.save_audio(row, pcm, keep)
    return row


def main():
    app = QApplication.instance() or QApplication([])
    db = WispernoDB(Path(tempfile.mkdtemp()) / "wisperno.db")
    db.add_history(timestamp="2026-01-01T10:00:00", duration_seconds=1.0, raw_transcript="from the laptop",
                   polished_transcript="From the laptop.", mode_used="raw", latency_ms=10)
    engine = _Engine(db)
    first = say("First.")
    phone_history.toggle(first, "is_pinned")
    second, third, fourth = say("Second."), say("Third."), say("Fourth.")

    # the newest two recordings, plus the pinned one
    assert [phone_history.audio_path(i).exists() for i in (first, second, third, fourth)] == [True, False, True, True]

    tab = PhoneTab(engine)
    assert texts(tab) == ["First.", "Fourth.", "Third.", "Second."], texts(tab)  # pinned first
    phone_history.toggle(third, "is_favorite")
    tab._set_filter("favorites")
    assert texts(tab) == ["Third."]
    tab._set_filter("")
    tab._delete(third)
    assert "Third." not in texts(tab) and not phone_history.audio_path(third).exists()
    phone_history.update_text(fourth, "fourth again", "Fourth again.")
    tab.refresh_list()
    assert "Fourth again." in texts(tab)

    history = HistoryTab(engine)
    assert texts(history) == ["From the laptop."], texts(history)  # phone dictations stay out of History
    assert "phone" not in history._filter_buttons

    phone_history.save_audio(say("Fifth.", keep=0), b"", 0)  # "keep none" clears every recording
    assert not any(phone_history.audio_path(i).exists() for i in (first, fourth))
    assert phone_source.number("phone-7") == 7 and phone_source.number(7) is None

    db.toggle_pin(1)
    assert db.saved_ids() == [1]
    app.processEvents()
    print("ok")


if __name__ == "__main__":
    main()
