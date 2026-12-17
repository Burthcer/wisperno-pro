"""
Repeat guard: Whisper sometimes loops on one phrase ("I am not sure, but I am not sure, ..."). The loop is cut
down to two copies; real repetition ("no no no", a phrase said twice) and paragraph breaks are left alone.

Run: python tests/test_repeat_guard.py
"""

import sys
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent.parent
if str(BASE_DIR) not in sys.path:
    sys.path.insert(0, str(BASE_DIR))

from src.transcriber import collapse_runaway_repeats as collapse


def test_repeat_guard() -> None:
    loop = "I am not sure, but " * 40
    out = collapse(f"First part.\n\nSuppose I clicked a photo. {loop}fucking, I guess you could call it a pet peeve.\n\nNext.")
    assert out == ("First part.\n\nSuppose I clicked a photo. I am not sure, but I am not sure, but "
                   "fucking, I guess you could call it a pet peeve.\n\nNext."), out
    assert collapse("one two " * 30).strip() == "one two one two"           # two-word loop
    assert collapse("no " * 30).strip() == "no no"                          # single-word loop
    for keep in ("no no no no no, I said no", "I am not sure, but I am not sure, but I am not sure, but I will go",
                 "Hello.\n\nWorld.", "", "ha " * 5):
        assert collapse(keep) == keep, keep                                  # real speech untouched
    print("PASS")


if __name__ == "__main__":
    test_repeat_guard()
