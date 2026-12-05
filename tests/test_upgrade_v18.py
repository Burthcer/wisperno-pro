"""v1.8 upgrade of an existing install: duplicate tone transforms are folded into tone_*, keeping their shortcut; a
config that still names a folded-away transform is pointed at its twin on every launch (the bug: the wand silently
ran Polish because the config said "polite" and that row was gone); auto-stop after silence is switched off once.

Run: python tests/test_upgrade_v18.py
"""
import sys
import tempfile
import types
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.modules.setdefault("llama_cpp", types.SimpleNamespace(Llama=object))
sys.modules.setdefault("src.hotkey_manager", types.SimpleNamespace(HotkeyManager=object))

from src.config import AppConfig  # noqa: E402
from src.database import POLISH_PROMPT, WispernoDB, _OLD_POLISH_PROMPTS  # noqa: E402
from src.engine import WispernoEngine  # noqa: E402


def main() -> None:
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmp:
        db = WispernoDB(Path(tmp) / "w.db")
        polite = dict(db.get_transform("tone_polite"))
        with db._cursor() as cur:  # an older build's plain "polite" row with a shortcut, next to tone_polite
            cur.execute("INSERT INTO transforms (id, title, description, shortcut, system_prompt, is_default, is_active, "
                        "sort_order) VALUES ('polite','Polite','',?,?,1,1,9)", ("alt+1", polite["system_prompt"]))
        db.update_transform("tone_polite", shortcut="")
        db.update_transform("polish", system_prompt=_OLD_POLISH_PROMPTS[1])

        engine = WispernoEngine.__new__(WispernoEngine)
        engine.db = db
        engine.config = AppConfig(active_transform="polite")
        engine.config.audio.auto_silence_seconds = 5
        saved = []
        engine.save_config = lambda: saved.append(True)
        engine._upgrade_to_v18()

        assert db.get_transform("polite") is None and db.get_transform("tone_polite")["shortcut"] == "alt+1"
        assert db.get_transform("polish")["system_prompt"] == POLISH_PROMPT, "an untouched old Polish prompt is upgraded"
        assert engine.config.active_transform == "tone_polite" and saved
        assert engine.config.audio.auto_silence_seconds == 0

        # Already upgraded (by another copy of the app), config still stale: fixed on the next launch anyway.
        engine.config = AppConfig(active_transform="polite")
        engine.config.audio.auto_silence_seconds = 8  # chosen after the upgrade: kept
        engine._upgrade_to_v18()
        assert engine.config.active_transform == "tone_polite"
        assert engine.config.audio.auto_silence_seconds == 8
        db.close()
    print("PASS: tones folded with their shortcut, stale config fixed every launch, auto-stop off once.")


if __name__ == "__main__":
    main()
