"""The stuck-boot recovery only ever switches to an engine preset whose model file is installed.

Run: python tests/test_boot_recovery_preset.py
"""
import sys
import tempfile
import types
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.modules.setdefault("llama_cpp", types.SimpleNamespace(Llama=object))
sys.modules.setdefault("src.hotkey_manager", types.SimpleNamespace(HotkeyManager=object))

from src.engine import WispernoEngine  # noqa: E402
from src.presets import MODEL_PRESETS  # noqa: E402


def _engine(current: str, installed: list):
    engine = WispernoEngine.__new__(WispernoEngine)
    engine.config = types.SimpleNamespace(model_preset=current)
    tmp = Path(tempfile.mkdtemp())
    for name in installed:
        path = tmp / MODEL_PRESETS[name]["model_path"]
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"x")
    return engine, tmp


FAKE = {"a": {"model_path": "models/a.gguf"}, "b": {"model_path": "models/b.gguf"}}


def main() -> None:
    with mock.patch.dict(MODEL_PRESETS, FAKE, clear=True):
        _checks()
    print("PASS: recovery switches only to a preset whose model is on disk.")


def _checks() -> None:
    engine, tmp = _engine("b", ["a"])
    with mock.patch("src.engine.get_base_dir", return_value=tmp):
        assert engine._safe_fallback_preset() == "a", "the installed preset is chosen"
    engine, tmp = _engine("a", ["a"])
    with mock.patch("src.engine.get_base_dir", return_value=tmp):
        assert engine._safe_fallback_preset() is None, "nothing else installed: keep the current preset"
    engine, tmp = _engine("a", ["a", "b"])
    with mock.patch("src.engine.get_base_dir", return_value=tmp):
        assert engine._safe_fallback_preset() == "b"


if __name__ == "__main__":
    main()
