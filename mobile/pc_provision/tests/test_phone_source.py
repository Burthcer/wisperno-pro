"""Tests for the PC app's phone-dictation reader (src/phone_source.py). Run: python -m unittest discover -s mobile/pc_provision/tests"""

import sqlite3
import sys
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent.parent.parent))  # the repo root, for src/
sys.path.insert(0, str(HERE.parent.parent / "phone_link"))
sys.path.insert(1, str(HERE.parent.parent / "phone_link" / ".deps"))  # Phone Link's own packages

import phone_history  # noqa: E402
from src import phone_source  # noqa: E402


class PhoneSourceTest(unittest.TestCase):
    def setUp(self):
        self.db = Path(tempfile.mkdtemp()) / "phone_dictations.db"

    def test_missing_file_means_no_rows(self):
        self.assertEqual(phone_source.list_rows(path=self.db), [])

    def test_rows_shape_search_and_pins(self):
        phone_history.add("S24 Ultra", "com.whatsapp", {"raw": "um hi", "text": "Hi.", "seconds": 1.2, "total_ms": 900}, path=self.db)
        time.sleep(1.1)
        phone_history.add("S24 Ultra", "", {"raw": "buy milk", "text": "Buy milk.", "seconds": 2, "total_ms": 1100}, path=self.db)
        rows = phone_source.list_rows(path=self.db)
        self.assertEqual([r["polished_transcript"] for r in rows], ["Buy milk.", "Hi."])
        self.assertEqual(rows[0]["entry_type"], "phone")
        self.assertTrue(rows[0]["id"].startswith("phone-"))
        self.assertEqual([r["polished_transcript"] for r in phone_source.list_rows("milk", path=self.db)], ["Buy milk."])
        self.assertEqual(phone_source.list_rows(only="pinned", path=self.db), [])
        oldest = phone_source.number(rows[-1]["id"])
        phone_history.add("S24 Ultra", "", {"raw": "x", "text": "Newest.", "seconds": 1, "total_ms": 1}, path=self.db)
        conn = sqlite3.connect(self.db)
        conn.execute("UPDATE phone_dictations SET is_pinned = 1 WHERE id = ?", (oldest,))
        conn.commit()
        conn.close()
        self.assertEqual(phone_source.list_rows(path=self.db)[0]["polished_transcript"], "Hi.")  # pinned first
        self.assertEqual(len(phone_source.list_rows(only="pinned", path=self.db)), 1)

    def test_damaged_file_is_ignored(self):
        self.db.write_bytes(b"not a database")
        self.assertEqual(phone_source.list_rows(path=self.db), [])


if __name__ == "__main__":
    unittest.main()
