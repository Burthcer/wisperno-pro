"""Tone transforms (Polite / Professional / Casual / Concise): seeded once, deletable, list-safe.

Run: python tests/test_tone_transforms.py
"""
import os
import sys
import tempfile
import types
from pathlib import Path

BASE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(BASE))
sys.modules.setdefault("llama_cpp", types.SimpleNamespace(Llama=object))

from src.database import WispernoDB  # noqa: E402

TONES = ("tone_polite", "tone_professional", "tone_casual", "tone_concise")


def test_seed_once_and_respect_choices() -> None:
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as d:
        db = WispernoDB(os.path.join(d, "t.db"))
        assert all(db.get_transform(t) for t in TONES), "a fresh database ships the tones"
        db.update_transform("tone_casual", is_active=0)
        assert db.seed_tone_transforms() is False, "a fresh database is already flagged as seeded"
        assert db.get_transform("tone_casual")["is_active"] == 0, "a tone you switched off stays off"
        # an existing install (no flag, no tones) gets all four exactly once
        with db._cursor() as cur:
            cur.execute("DELETE FROM transforms WHERE id LIKE 'tone_%'")
            cur.execute("DELETE FROM settings WHERE key = 'seeded_tone_transforms_v1'")
        assert db.seed_tone_transforms() is True
        assert all(db.get_transform(t) for t in TONES)
        db.close()
    print("PASS: tones are seeded once and a switched-off tone stays off.")


def test_tone_rewrites_are_not_thrown_away() -> None:
    """The bug: a rewrite that changed the wording or dropped a swear word was replaced by the untouched original
    ('the transform does nothing'), and a polite rewrite opening with "I'm sorry" was rejected as a reply."""
    from src.transformer import rewrite_check, strip_agreement_opener
    from src.swear_filter import neutralize_profanity

    raw = "this fucking build is kind of shit and i hate it"
    out = "I am not satisfied with this build and I dislike it."
    for label in ("tone_polite", "style_professional", "tone_concise", "polish", "grammar_correct"):
        assert rewrite_check(raw, out, label) is None, label
    assert rewrite_check("i missed your call", "I'm sorry I missed your call.", "tone_polite") is None
    assert rewrite_check("can you check it", "Here's the polished version: Could you check it?", "polish")
    assert rewrite_check("fix it", "", "polish") == "empty answer"
    assert strip_agreement_opener("can you send me the report", "Sure, can you send me the report?") ==         "Can you send me the report?"
    assert strip_agreement_opener("sure, sounds good", "Sure, sounds good.") == "Sure, sounds good."
    assert neutralize_profanity(raw) == "this build is kind of bad and i hate it", neutralize_profanity(raw)
    assert neutralize_profanity("what the fuck is going on") == "what on earth is going on"
    print("PASS: rewrites are kept, an apology opener is fine, an invented 'Sure,' is dropped.")


def test_writing_styles_share_the_tone_prompts() -> None:
    from src.writing_styles import WRITING_STYLES

    prompts = {s.id: s.system_prompt for s in WRITING_STYLES}
    from src.database import _TONE_TRANSFORMS

    tones = {t["id"].replace("tone_", ""): t["system_prompt"] for t in _TONE_TRANSFORMS}
    for sid in ("professional", "polite", "casual", "concise"):
        assert prompts[sid] == tones[sid], sid
    print("PASS: the Alt+V styles use the same prompts as the Transforms-hub tones.")


if __name__ == "__main__":
    test_tone_rewrites_are_not_thrown_away()
    test_writing_styles_share_the_tone_prompts()
    test_seed_once_and_respect_choices()
