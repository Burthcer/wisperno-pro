"""
Startup (src/engine.py): dictation works as soon as the mic and shortcuts are
up, before Whisper and the LLM finish loading. What is said in that window
waits in the queue and runs once the models are ready; the pill's "idle"
never lands on top of a recording.

Run: python tests/test_dictate_while_loading.py
"""

import sys
import types
from pathlib import Path
from unittest import mock

import numpy as np
from loguru import logger

BASE_DIR = Path(__file__).resolve().parent.parent
if str(BASE_DIR) not in sys.path:
    sys.path.insert(0, str(BASE_DIR))

sys.modules.setdefault("src.hotkey_manager", types.SimpleNamespace(HotkeyManager=object))

from PySide6.QtCore import QCoreApplication, QObject  # noqa: E402

APP = QCoreApplication.instance() or QCoreApplication([])


def _loading_engine():
    from src.config import AppConfig
    from src.engine import WispernoEngine

    engine = WispernoEngine.__new__(WispernoEngine)
    QObject.__init__(engine)
    engine.config = AppConfig()
    engine.config.audio.post_roll_ms = 0
    engine.config.audio_cues_enabled = False
    engine._engines_ready, engine._recorder_ready = False, True  # mic up, models still loading
    engine._processing, engine._live_worker, engine._active_transform_id = False, None, None
    engine._queued_dictations = []
    engine._cpu_compat_mode = engine._retired_preset_migrated = False
    engine.audio_worker = mock.Mock()
    engine.audio_worker.recorder.is_recording = False
    engine.audio_worker.recorder.last_duration_seconds = 2.0
    engine.hotkey_worker = None
    engine.active_mode = "polish"
    engine._begin_recording = mock.Mock()
    engine._start_dictation_worker = mock.Mock()
    return engine


def test_dictation_waits_for_models_then_runs() -> None:
    logger.info("--- Testing a dictation recorded while the models load ---")
    engine = _loading_engine()
    states = []
    engine.state_changed.connect(states.append)

    engine._on_ptt_press()
    assert engine._begin_recording.called, "press ignored while models load"

    audio = np.ones(32000, dtype=np.float32)
    engine.audio_worker.stop_recording.return_value = audio
    engine._on_ptt_release()
    assert len(engine._queued_dictations) == 1, "dictation not queued"
    assert not engine._start_dictation_worker.called, "ran before the models were loaded"
    assert states[-1] == "processing", states

    engine._engines_ready = True
    engine._on_models_ready(True)
    engine._start_dictation_worker.assert_called_once()
    assert engine._start_dictation_worker.call_args[0][0] is audio
    assert engine._queued_dictations == []


def test_ready_does_not_clobber_a_live_recording() -> None:
    logger.info("--- Testing models finishing mid-recording leave the pill alone ---")
    engine = _loading_engine()
    engine.audio_worker.recorder.is_recording = True
    states = []
    engine.state_changed.connect(states.append)
    engine._engines_ready = True
    engine._on_models_ready(True)
    assert states == [], f"pill state changed during a recording: {states}"


def test_nothing_records_before_the_mic_is_up() -> None:
    engine = _loading_engine()
    engine._recorder_ready = False
    states = []
    engine.state_changed.connect(states.append)
    engine._on_ptt_press()
    assert not engine._begin_recording.called


if __name__ == "__main__":
    test_dictation_waits_for_models_then_runs()
    test_ready_does_not_clobber_a_live_recording()
    test_nothing_records_before_the_mic_is_up()
    logger.success("DICTATE-WHILE-LOADING TESTS PASSED")
