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


def test_prompt_upgrade_keeps_edited_prompts() -> None:
    """v1.12 adds 'fix first' rules to Grammar Correct and the tones: an untouched older prompt is upgraded, an edited one is not."""
    from src.database import _GRAMMAR_FIX_SUFFIX, _TONE_FIX_SUFFIX

    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as d:
        db = WispernoDB(os.path.join(d, "t.db"))
        new_grammar = db.get_transform("grammar_correct")["system_prompt"]
        assert new_grammar.endswith(_GRAMMAR_FIX_SUFFIX) and db.get_transform("tone_polite")["system_prompt"].endswith(_TONE_FIX_SUFFIX)
        db.update_transform("grammar_correct", system_prompt=new_grammar[: -len(_GRAMMAR_FIX_SUFFIX)])  # a pre-1.12 install
        db.update_transform("tone_casual", system_prompt="my own casual prompt")
        with db._cursor() as cur:
            cur.execute("DELETE FROM settings WHERE key = 'transform_prompts_v112'")
        assert db.upgrade_transform_prompts_v112() is True
        assert db.get_transform("grammar_correct")["system_prompt"] == new_grammar
        assert db.get_transform("tone_casual")["system_prompt"] == "my own casual prompt"
        assert db.upgrade_transform_prompts_v112() is False, "runs once"
        db.close()
    print("PASS: the prompt upgrade replaces untouched defaults and leaves edited prompts alone.")


def test_adapter_is_off_for_transforms_only() -> None:
    """The personal Auto-clean adapter must not shape transforms (it made them return text almost unchanged)."""
    import src.transformer as tr

    calls = []
    fake_cpp = types.SimpleNamespace(
        llama_adapter_lora_p_ctypes=type("A", (), {"__mul__": lambda self, n: (lambda *a: list(a))})(),
        llama_set_adapters_lora=lambda ctx, ad, n, scales: calls.append(scales[0]) or 0,
    )
    t = tr.Transformer.__new__(tr.Transformer)
    t.adapter_active, t._adapter_on = True, True
    t.llm = types.SimpleNamespace(_lora_adapter=object(), lora_scale=1.0, _ctx=types.SimpleNamespace(ctx=0), reset=lambda: None)
    sys.modules["llama_cpp"] = fake_cpp
    try:
        t._use_adapter(False)
        t._use_adapter(False)
        t._use_adapter(True)
    finally:
        del sys.modules["llama_cpp"]
        sys.modules.setdefault("llama_cpp", types.SimpleNamespace(Llama=object))
    assert calls == [0.0, 1.0], calls
    t.adapter_active = False
    t._use_adapter(False)
    assert calls == [0.0, 1.0], "no adapter loaded: nothing to switch"
    print("PASS: the adapter is switched off for transforms, back on for Auto-clean, and only when it changed.")


if __name__ == "__main__":
    test_prompt_upgrade_keeps_edited_prompts()
    test_adapter_is_off_for_transforms_only()
    test_tone_rewrites_are_not_thrown_away()
    test_writing_styles_share_the_tone_prompts()
    test_seed_once_and_respect_choices()
