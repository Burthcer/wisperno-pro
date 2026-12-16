"""
Central orchestration controller for Wisperno's Qt UI.

Owns config/database/vocabulary immediately (cheap); everything expensive -
audio device probing, Whisper, the local LLM, and the Win32 hotkey poller - is
constructed on a background thread via load_heavy_engines() so QApplication's
event loop and the floating pill are interactive from the first frame.

Bridges between plain-Python callbacks (HotkeyManager, AudioRecorder) and the
Qt world purely through Signals, which PySide6 marshals thread-safely onto
whichever thread owns the connected slot.
"""

import threading
import time
from typing import Dict, Optional

from PySide6.QtCore import QObject, QTimer, Signal
from loguru import logger

from src import audio_cues
from src.phone_service import PhoneService
from src.__version__ import __version__
from src.config import AppConfig, get_app_data_dir, get_base_dir, get_db_path, load_config, save_config
from src.database import WispernoDB
from src.presets import apply_preset, migrate_removed_preset
from src.vocabulary import Vocabulary
from src.workers import AudioWorker, HotkeyWorker, InferenceWorker, RetranscribeWorker, SelectionPolishWorker, WritingStylesWorker

MODES = ["polish", "prompt_engineer", "bullets", "code", "raw"]

# Muscle-memory alias: "alt+p" ("Polish") triggers the same "polish" transform
# as its configured shortcut, regardless of what that shortcut is - a second
# way in, not a replacement for the user's own binding.
POLISH_HOTKEY_ALIAS = "alt+p"


def _build_transform_hotkeys(db) -> Dict[str, str]:
    hotkeys = {t["id"]: t["shortcut"] for t in db.list_transforms(active_only=True) if t["shortcut"]}
    if "polish" in hotkeys and POLISH_HOTKEY_ALIAS not in hotkeys["polish"].split("|"):
        hotkeys["polish"] += f"|{POLISH_HOTKEY_ALIAS}"
    return hotkeys

# Ceiling for the one-time engine load (Whisper + local LLM). Not the mission's
# literal 15s: a normal combined load on this hardware is already 7-12s, and
# first-run disk-cache misses or a slower GPU eat into that margin fast - 15s
# would fire falsely on hardware only slightly slower than this dev machine.
# 45s was too tight in practice: the first launch right after installing the
# ~8 GB bundle took ~70s on an RTX 4070 laptop (cold disk cache, antivirus
# scanning the fresh files) and showed a false "startup is stuck" toast, even
# though init then finished fine. 180s still catches a genuine hang in well
# under a session, let alone the hours a user waited before reporting this.
INIT_TIMEOUT_SEC = 180.0

# A dictation whose mic hasn't delivered any audio this long after the key
# press is cancelled with a visible "Microphone didn't start" instead of
# silently recording nothing.
MIC_START_TIMEOUT_MS = 2000


class WispernoEngine(QObject):
    state_changed = Signal(str)       # 'loading' | 'idle' | 'recording' | 'processing' | 'typing' | 'success' |
                                       # 'error' | 'selection_processing' | 'selection_success' | 'fallback_warning' |
                                       # 'cpu_mode' (non-blocking startup toast, no dedicated GPU detected)
    level_changed = Signal(float)
    mode_changed = Signal(str)
    history_added = Signal(dict)
    retranscribed = Signal(dict)         # a History row was re-transcribed (carries id + new text)
    retranscribe_failed = Signal(str)
    engines_ready = Signal(bool)
    settings_requested = Signal()
    dashboard_toggle_requested = Signal()
    hotkey_changed = Signal(str)
    live_transcribe_toggle_requested = Signal()   # hotkey/sidebar asked to start OR stop a session
    live_transcribe_state_changed = Signal(str)   # 'listening' | 'cleaning_up' | 'stopped'
    live_transcribe_chunk_received = Signal(str)
    live_transcribe_speculative_changed = Signal(str)  # replaces (never appends) - the current unconfirmed tail
    live_transcribe_session_saved = Signal(dict)  # the finished history row (empty raw = discarded)
    paste_missed = Signal(str)                     # a dictation had no text box to land in - (text) for the Copy card
    writing_styles_no_selection = Signal()         # Alt+V pressed with nothing highlighted - pill toast only
    writing_styles_selection_ready = Signal(str)   # (original_text) - HUD should appear now
    writing_styles_style_ready = Signal(str, str)  # (style_id, styled_text)
    writing_styles_all_done = Signal()

    def __init__(self, config_path: Optional[str] = None):
        super().__init__()
        self.config_path = config_path  # remembered so every save_config() call below writes back to
                                         # THIS engine's config file, not silently falling back to the
                                         # default project config.yaml regardless of what was passed in
        self.config: AppConfig = load_config(config_path)
        self.active_mode: str = self.config.active_mode
        self._engines_ready = False  # both models loaded
        self._recorder_ready = False  # mic + shortcuts up (comes first - see _can_record)
        self._pill_recording = False  # True while a dictation started from the pill's click is recording
        self._processing = False
        self._queued_dictations: list = []  # (audio, duration_ms) finished while the previous one was still typing
        self._ptt_press_time = 0.0
        self._active_transform_id: Optional[str] = None  # set by a per-transform hotkey press, read at release
        self._inference_worker: Optional[InferenceWorker] = None
        self._live_worker = None  # type: Optional["LiveTranscriptionWorker"]
        self._writing_styles_worker = None  # type: Optional["WritingStylesWorker"]
        self._writing_styles_selection = ""  # the raw text a chosen style gets saved against in history
        # A config saved with a since-retired preset (Flagship/Eco/Gemma Beta -
        # see src/presets.py) is moved to its replacement once, here, and
        # the pill says so after the engines load.
        migrated_to = migrate_removed_preset(self.config)
        self._retired_preset_migrated = migrated_to is not None
        if migrated_to:
            logger.warning(f"Engine preset was retired - switched to '{migrated_to}' ({self.config.llm.filename}).")
            self.save_config()

        db_path = get_db_path()
        self.db = WispernoDB(db_path)
        self.db.migrate_dictionary_json(get_base_dir() / self.config.dictionary_path)
        self.db.seed_additional_corrections()
        self.db.seed_additional_corrections_v3()
        self.db.free_up_alt_v_shortcut()
        self.db.seed_grammar_correct_transform()
        self.db.seed_ai_relay_transform()
        self.db.seed_tone_transforms()
        self.db.update_polish_prompt_with_list_rules()
        self._upgrade_to_v18()
        self.vocabulary = Vocabulary(db=self.db)
        self.phone = PhoneService(self)  # off unless switched on in the Phone tab

        self.audio_worker: Optional[AudioWorker] = None
        self.hotkey_worker: Optional[HotkeyWorker] = None
        self.injector = None
        self.transcriber = None
        self.transformer = None
        self._init_done_event = threading.Event()
        self.engines_ready.connect(self._on_models_ready)  # emitted on the loader thread, runs on this (GUI) one
        self._cpu_compat_mode = False  # set by _load_heavy_engines() if no usable GPU was detected

    def _upgrade_to_v18(self) -> None:
        """One-time v1.8 changes to an existing install: the duplicate tone transforms are folded together, and recording
        no longer stops by itself after a pause (stopping is your call: the shortcut again, or the pill's check).
        Choices made after this upgrade are kept. (Retired engine presets move to Smart in migrate_removed_preset.)"""
        changed = False
        self.db.upgrade_transforms_v18()
        self.db.upgrade_transform_prompts_v112()
        # Checked every launch, not once: a config can still name a folded-away transform (e.g. "polite" -> its
        # tone_polite twin) if the database was upgraded by another copy of the app first.
        active = self.config.active_transform
        if active and not self.db.get_transform(active) and self.db.get_transform(f"tone_{active}"):
            self.config.active_transform = f"tone_{active}"
            changed = True
        if not self.db.get_setting("auto_silence_off_v18"):
            self.db.set_setting("auto_silence_off_v18", "1")
            if self.config.audio.auto_silence_seconds:
                self.config.audio.auto_silence_seconds = 0
                changed = True
        if changed:
            self.save_config()

    # --- Startup --------------------------------------------------------------

    @staticmethod
    def _boot_guard_path():
        return get_app_data_dir() / "boot_in_progress.flag"

    def _clear_boot_guard(self) -> None:
        try:
            self._boot_guard_path().unlink(missing_ok=True)
        except Exception:
            pass

    def _safe_fallback_preset(self) -> Optional[str]:
        """A DIFFERENT engine preset whose model file is actually installed, or None. (The recovery used to switch to
        "standard" even when its 3B model was not on disk: the app then had no language model at all, every transform
        silently did nothing, and the graphics-memory gauge showed only Whisper's share.)"""
        from src.presets import MODEL_PRESETS

        base = get_base_dir()
        for name, preset in MODEL_PRESETS.items():
            if name != self.config.model_preset and (base / preset["model_path"]).exists():
                return name
        return None

    def _recover_from_stuck_boot(self) -> None:
        """
        Cross-launch recovery: if the LAST launch's engine load never reached
        its success point (crashed, hung past the watchdog, or was force-quit
        mid-load), the guard file this method finds left over from that
        attempt is proof the CURRENT model/preset config is what's broken -
        a plain relaunch would retry the identical config and hit the same
        failure again, which is exactly the reported "relaunching does not
        clear the hang." Force the known-good Standard preset for this launch
        and persist it, so the loop breaks instead of repeating indefinitely.
        """
        logger.error(
            "Previous launch did not finish initializing (crash, hang, or force-quit mid-load) - "
            "switching to another installed engine preset, if there is one, instead of retrying the same config."
        )
        safe = self._safe_fallback_preset()
        if safe is None:
            logger.warning("No other engine preset is installed, so the current one is kept.")
            self._clear_boot_guard()
            return
        self.config.model_preset = safe
        apply_preset(self.config.llm, safe)
        try:
            save_config(self.config, self.config_path)
        except Exception as e:
            logger.warning(f"Could not persist the safe-mode preset fallback: {e}")

    def start(self) -> None:
        if getattr(self, "phone", None) and self.phone.enabled:
            self.phone.start()
        audio_cues.prime()  # make sure Windows' per-app volume for us isn't 0 (see audio_cues.ensure_audible)
        guard_path = self._boot_guard_path()
        try:
            if guard_path.exists():
                self._recover_from_stuck_boot()
            else:
                guard_path.parent.mkdir(parents=True, exist_ok=True)
            guard_path.touch()
        except Exception as e:
            logger.warning(f"Boot-guard check failed (non-fatal): {e}")

        self.state_changed.emit("loading")
        self._init_done_event.clear()
        threading.Thread(target=self._load_heavy_engines, daemon=True).start()
        threading.Thread(target=self._init_watchdog, daemon=True).start()

    def _init_watchdog(self) -> None:
        """
        Best-effort safety net, not the primary fix: the real bug (a native
        CTranslate2/llama.cpp write blocking forever on an invalid stdout/stderr
        fd in the frozen build) is fixed at its source in main.py, before any
        native library is imported. This just guarantees the pill never sits on
        "Starting..." with zero explanation if init is ever slow for some other
        reason - it can't forcibly abort a stuck native call (unsafe in Python),
        it only makes sure the failure is visible instead of silent. Cross-launch
        recovery (see _recover_from_stuck_boot) is what actually breaks a repeat-
        hang loop; this only guarantees THIS launch's failure is visible, logged,
        and left for the next launch to detect via the still-present guard file.
        """
        if not self._init_done_event.wait(timeout=INIT_TIMEOUT_SEC):
            logger.error(
                f"Engine initialization has not completed after {INIT_TIMEOUT_SEC:.0f}s "
                "(see the log above for the last successful step). It may still finish in the "
                "background, but something is abnormally slow or stuck. If you restart the app, "
                "it will automatically fall back to the Standard preset instead of retrying this."
            )
            self.state_changed.emit("error")

    def _load_heavy_engines(self) -> None:
        try:
            from src.audio_recorder import AudioRecorder  # noqa: F401 (import-time cost check)
            from src.device_manager import detect_gpu_capability
            from src.injector import TextInjector
            from src.cuda_runtime import add_cuda_dll_dirs
            from src import system_monitor

            logger.info("Initializing multi-channel audio capture...")
            self.audio_worker = AudioWorker(self.config.audio)
            self.audio_worker.level_changed.connect(self.level_changed)
            self.audio_worker.auto_silence_triggered.connect(self._on_auto_silence)
            self.audio_worker.mic_live.connect(self._on_mic_live)
            self.audio_worker.mic_failed.connect(self._on_mic_open_failed)  # a bound slot: runs on the GUI thread

            logger.info("Initializing Win32 text injector...")
            self.injector = TextInjector(config=self.config.injector)

            logger.info("Initializing Win32 GetAsyncKeyState hotkey manager...")
            transform_hotkeys = _build_transform_hotkeys(self.db)
            self.hotkey_worker = HotkeyWorker(self.config, transform_hotkeys=transform_hotkeys)
            self.hotkey_worker.recording_started.connect(self._on_ptt_press)
            self.hotkey_worker.recording_stopped.connect(self._on_ptt_release)
            self.hotkey_worker.mode_cycled.connect(self._on_mode_cycle)
            self.hotkey_worker.settings_requested.connect(self.settings_requested)
            self.hotkey_worker.dashboard_toggle_requested.connect(self.dashboard_toggle_requested)
            self.hotkey_worker.live_transcribe_toggle_requested.connect(self.toggle_live_transcription)
            self.hotkey_worker.writing_styles_triggered.connect(self.trigger_writing_styles)
            self.hotkey_worker.transform_press_requested.connect(self._on_transform_press)
            self.hotkey_worker.transform_release_requested.connect(self._on_transform_release)
            self.hotkey_worker.start()

            # Mic and shortcuts are up: dictation can start now. Whatever is said before the models finish loading
            # waits in the dictation queue and runs the moment they are ready (_finish_ptt_release, _on_models_ready).
            self._recorder_ready = True
            self.state_changed.emit("idle")
            logger.info("Mic and shortcuts ready - dictation can start while the models load.")

            # Whisper and the LLM load side by side: each spends most of its time reading its own file and
            # initialising its own CUDA library, so running them together cuts the wait to the slower one.
            add_cuda_dll_dirs()  # once, here: it edits PATH and is not safe to race from two threads
            # Proactive hardware check, before either model is loaded (and after the mic: it
            # loads the speech library and starts CUDA, several seconds on a cold start): integrated
            # graphics or a VRAM-starved GPU can otherwise crash Whisper/llama.cpp's
            # own CUDA init outright rather than falling back cleanly. This override
            # is in-memory only for THIS launch - never written back to config.yaml,
            # so a saved GPU preset/layer-count survives intact for the next launch
            # on hardware that actually has the VRAM for it.
            gpu = detect_gpu_capability()
            self._cpu_compat_mode = not gpu["use_gpu"]
            if self._cpu_compat_mode:
                self.config.whisper.device = "cpu"
                self.config.whisper.compute_type = "int8"
                self.config.llm.n_gpu_layers = 0
            system_monitor.mark_models_loading()
            llm: dict = {}

            def load_llm() -> None:
                try:
                    from src.transformer import Transformer
                    logger.info("Initializing local SLM transform engine...")
                    llm["model"] = Transformer(
                        config=self.config.llm, prompts=self.config.prompts,
                        profanity_filter=self.config.profanity_filter, vocabulary=self.vocabulary,
                    )
                except Exception as exc:  # re-raised below, on the loader thread
                    llm["error"] = exc

            llm_thread = threading.Thread(target=load_llm, daemon=True)
            llm_thread.start()
            from src.transcriber import Transcriber
            logger.info("Initializing Whisper STT engine (this can take a while)...")
            self.transcriber = Transcriber(config=self.config.whisper, vocabulary=self.vocabulary)
            llm_thread.join()
            if "error" in llm:
                raise llm["error"]
            self.transformer = llm["model"]

            system_monitor.mark_models_loaded()
            if self._dictation_queue():
                logger.info("A dictation is already waiting - it warms the models up itself, skipping the warm-up.")
            else:
                self._warm_up_models()

        except Exception as e:
            logger.error(f"Fatal error loading AI engines: {e}", exc_info=True)
            logger.error("The pill is running, but dictation is disabled until this is fixed.")
            self._clear_boot_guard()  # a fast, logged failure isn't the silent-hang case the guard exists for
            self._recorder_ready = False  # no models to run it through: stop taking dictations
            if self._dictation_queue():
                logger.error(f"Dropped {len(self._dictation_queue())} dictation(s) recorded while the models loaded.")
                self._dictation_queue().clear()
            self._init_done_event.set()  # cleared before signaling "done" - no window where a waiter can observe a stale guard
            self.state_changed.emit("error")
            return

        self._engines_ready = True
        self._clear_boot_guard()
        self._init_done_event.set()
        self.engines_ready.emit(True)  # -> _on_models_ready on the GUI thread

        triggers = []
        if self.config.tap_toggle_enabled:
            triggers.append(f"{self.config.tap_toggle_hotkey.upper()} (tap-to-toggle)")
        if self.config.hold_to_talk_enabled:
            triggers.append(f"{self.config.hold_to_talk_hotkey.upper()} (hold-to-talk)")
        logger.success("=" * 70)
        logger.success(f" Wisperno v{__version__} is ACTIVE.")
        logger.success(f" Dictation trigger(s): {', '.join(triggers) if triggers else '(none enabled)'}.")
        logger.success(f" Press [{self.config.cycle_mode_hotkey.upper()}] to cycle transformation modes.")
        logger.success(f" Press [{self.config.settings_hotkey.upper()}] to open the dashboard.")
        logger.success(f" Initial Mode: [{self.active_mode.upper()}]")
        logger.success("=" * 70)

    def _can_record(self) -> bool:
        """Mic and shortcuts are up. True before the models finish loading (see _load_heavy_engines)."""
        return getattr(self, "_recorder_ready", False) or self._engines_ready

    def _on_models_ready(self, ok: bool) -> None:
        """GUI thread, once both models are loaded: settle the pill and run anything said while they loaded. Here
        rather than on the loader thread, so the pill's "idle" can never land on top of a recording that the user
        started in the meantime (presses are handled on this same thread)."""
        if not ok:
            return
        queue = self._dictation_queue()
        if queue and not self._processing:
            audio_array, record_duration_ms = queue.pop(0)
            logger.info("Models ready - running the dictation recorded while they loaded.")
            self._start_dictation_worker(audio_array, record_duration_ms)
            return
        recorder = self.audio_worker.recorder if self.audio_worker else None
        if self._processing or (recorder is not None and recorder.is_recording):
            return
        self.state_changed.emit("idle")
        if self._cpu_compat_mode:
            # Non-blocking "toast": the pill briefly shows this, then auto-collapses
            # back to idle on its own (see floating_pill.py's STATE_CPU_MODE) -
            # nothing in the app is blocked waiting on it being dismissed.
            self.state_changed.emit("cpu_mode")
        if self._retired_preset_migrated:
            self._retired_preset_migrated = False  # once per migration, not on every later engine reload
            self.state_changed.emit("engine_fallback")

    def _warm_up_models(self) -> None:
        """One throwaway pass through each model while the pill still says
        "loading": the first real dictation otherwise pays for CUDA/cuDNN
        kernel setup in Whisper, and for the LLM reading its whole Polish
        prompt (llama.cpp keeps that prompt cached, so later calls reuse it).
        Runs before the engines are marked ready, so it can never overlap a
        real dictation on the same (not thread-safe) model instances."""
        import numpy as np

        t0 = time.perf_counter()
        try:
            self.transcriber.transcribe(np.zeros(16000, dtype=np.float32))
        except Exception as e:
            logger.warning(f"Whisper warm-up failed (non-fatal): {e}")
        t1 = time.perf_counter()
        try:
            if self.transformer is not None and self.transformer.llm is not None:
                self.transformer.transform("the quick brown fox jumps over the lazy dog", mode="polish")
        except Exception as e:
            logger.warning(f"LLM warm-up failed (non-fatal): {e}")
        t2 = time.perf_counter()
        logger.info(f"Models warmed up (Whisper {(t1 - t0) * 1000:.0f}ms, LLM {(t2 - t1) * 1000:.0f}ms).")

    # --- Pipeline --------------------------------------------------------------

    def _after_post_roll(self, finish, *args) -> None:
        """Keep the mic open config.audio.post_roll_ms longer after the key is
        released, then run `finish` - people release the key while the last
        syllable is still coming out, which used to get cut off. A Qt timer,
        not a sleep, so the UI never freezes; presses during that window are
        ignored (see _is_releasing)."""
        delay_ms = self.config.audio.post_roll_ms
        if delay_ms > 0 and self.audio_worker is not None and self.audio_worker.recorder.is_recording:
            self._releasing = True

            def done() -> None:
                self._releasing = False
                finish(*args)

            QTimer.singleShot(delay_ms, done)
        else:
            finish(*args)

    def _is_releasing(self) -> bool:
        return getattr(self, "_releasing", False)

    def _llm_dictation_enabled(self) -> bool:
        """LLM polish for the main dictation hotkey: on unless turned off in
        Settings - but never in CPU Compatibility Mode, where an LLM pass
        takes seconds per dictation (measured ~1.5-2s even on a 4-core CPU
        with the smallest preset) and the instant formatter is the better deal."""
        return self.config.auto_llm_polish and not getattr(self, "_cpu_compat_mode", False)

    def _on_ptt_press(self) -> None:
        if getattr(self, "_pill_recording", False) and self.audio_worker.recorder.is_recording:
            # The pill started this recording, so the toggle hotkey is the
            # matching "stop" (the hotkey manager just flipped its own state
            # to "recording" - pill_finish_dictation resets it).
            self.pill_finish_dictation()
            return
        # A dictation still being typed out doesn't block the next one: it is queued when it stops (see
        # _finish_ptt_release), so the hotkey and the pill always answer.
        if not self._can_record() or self._live_worker is not None or self._is_releasing():
            return
        self._ptt_press_time = time.perf_counter()
        # The badge must reflect what THIS recording will actually do, not
        # just which active_mode preset happens to be selected: with
        # auto_llm_polish off (the default), the main dictation hotkey always
        # runs the zero-LLM src/direct_formatter.py regardless of active_mode,
        # so showing "[POLISH]" there falsely implied an LLM polish pass that
        # never happens.
        badge = self.active_mode.upper() if self._llm_dictation_enabled() else "DIRECT"
        logger.info(f"[RECORDING STARTED] (Mode: {badge})...")
        self._begin_recording(badge)

    def _begin_recording(self, badge: Optional[str]) -> None:
        """Open the mic for one dictation. The pill says "Opening mic..." until
        the first real audio arrives (_on_mic_live), and only then switches to
        "Listening..." - so it never claims to be recording before it is. The
        mic is opened here and closed on release; it is never kept open."""
        self._recording_badge = badge
        self._recording_token = getattr(self, "_recording_token", 0) + 1
        token = self._recording_token
        self.state_changed.emit(self._with_badge("mic_starting"))
        if self.config.audio_cues_enabled:
            audio_cues.play_start_cue(self.config.cue_start_sound)
        if not self.audio_worker.start_recording():
            self._on_mic_failed("the microphone could not be opened")
            return
        QTimer.singleShot(MIC_START_TIMEOUT_MS, lambda: self._check_mic_started(token))

    def _with_badge(self, state: str) -> str:
        badge = getattr(self, "_recording_badge", None)
        return f"{state}:{badge}" if badge else state

    def _on_mic_live(self) -> None:
        """First real audio of this recording arrived (AudioWorker.mic_live)."""
        if self.audio_worker.recorder.is_recording and not self._is_releasing():
            self.state_changed.emit(self._with_badge("recording"))

    def _check_mic_started(self, token: int) -> None:
        if token != self._recording_token:
            return  # a later recording owns the mic now
        recorder = self.audio_worker.recorder
        if recorder.is_recording and not recorder.mic_live and not self._is_releasing():
            self.audio_worker.stop_recording()
            self._on_mic_failed(f"no audio arrived from the microphone within {MIC_START_TIMEOUT_MS / 1000:.0f}s")

    def _on_mic_open_failed(self, reason: str) -> None:
        self._on_mic_failed(f"the microphone could not be opened ({reason})")

    def _on_mic_failed(self, reason: str) -> None:
        logger.error(f"[MIC] {reason} - dictation cancelled. Check the microphone in Settings -> General.")
        self._pill_recording = False
        self._active_transform_id = None
        if self.hotkey_worker:
            self.hotkey_worker.manager.force_stop_active_recording()
        self.state_changed.emit("mic_error")

    def _on_ptt_release(self) -> None:
        if not self._can_record() or self._is_releasing():
            return  # already stopping (e.g. key-up and auto-silence in the same instant)
        self._after_post_roll(self._finish_ptt_release)

    def _finish_ptt_release(self) -> None:
        self._pill_recording = False
        audio_array = self.audio_worker.stop_recording()
        if self.config.audio_cues_enabled:
            audio_cues.play_stop_cue(self.config.cue_stop_sound)  # after the mic closed, so the sound isn't recorded
        # The captured-audio buffer's own length, not press-to-release wall-clock
        # time (which runs ~0.3-0.5s long from stream start/stop overhead and would
        # otherwise be what ends up stored as the history row's duration).
        record_duration_ms = self.audio_worker.recorder.last_duration_seconds * 1000
        if audio_array is None or len(audio_array) == 0:
            logger.info("[RECORDING CANCELLED] Audio duration or energy below threshold.")
            self.state_changed.emit("idle")
            return

        if not self._engines_ready:
            # Recorded during startup: hold it until both models are loaded (_on_models_ready runs it).
            logger.info("Models still loading - this dictation runs as soon as they are ready.")
            self._dictation_queue().append((audio_array, record_duration_ms))
            self.state_changed.emit("processing")
            return
        if self._processing:
            # The previous dictation is still being typed out. Don't drop this one (it used to be thrown away,
            # leaving the pill stranded): line it up, show the busy pill, and run it the moment the pipeline frees up.
            logger.warning("Previous dictation still processing - queued this one to run next.")
            self._dictation_queue().append((audio_array, record_duration_ms))
            self.state_changed.emit("processing")
            return
        self._start_dictation_worker(audio_array, record_duration_ms)

    def _relay_worker_state(self, state: str) -> None:
        """A worker's pill state, unless a new recording is already running: the finished job must not replace the
        live waveform with its "success" tick."""
        recorder = self.audio_worker.recorder if self.audio_worker else None
        if recorder is not None and recorder.is_recording:
            return
        self.state_changed.emit(state)

    def _dictation_queue(self) -> list:
        return self.__dict__.setdefault("_queued_dictations", [])

    def _auto_apply_transform(self) -> Optional[dict]:
        """The Transforms-hub entry every dictation should be run through (the pill's wand menu), or None for
        ordinary dictation. 'polish' is the ordinary path, so picking it - or switching Auto Apply off - means None."""
        if not self.config.dictation_uses_transform or self.config.active_transform in ("", "polish"):
            return None
        transform = self.db.get_transform(self.config.active_transform)
        return transform if transform and transform.get("is_active", 1) else None

    def set_active_transform(self, transform_id: str) -> None:
        self.config.active_transform = transform_id
        self.save_config()

    def set_dictation_uses_transform(self, enabled: bool) -> None:
        self.config.dictation_uses_transform = enabled
        self.save_config()

    def apply_transform_to_selection(self) -> None:
        """The pill's wand button: run the CHOSEN transform on the text currently selected in the active app and
        paste the result over it (the same path as tapping a transform's hotkey with text selected)."""
        if not self._engines_ready or self._processing or self._live_worker is not None or self._is_releasing():
            self.state_changed.emit("idle")
            return
        transform = self.db.get_transform(self.config.active_transform) or self.db.get_transform("polish")
        if not transform:
            return
        self._processing = True
        worker = SelectionPolishWorker(
            self.injector, self.transformer, self.db, mode=transform["id"], system_prompt=transform["system_prompt"],
        )
        worker.state_changed.connect(self._relay_worker_state)
        worker.result_ready.connect(self.history_added)
        worker.finished.connect(self._on_inference_finished)
        self._inference_worker = worker
        worker.start()

    def _start_dictation_worker(self, audio_array, record_duration_ms: float) -> None:
        self._processing = True

        snippets: Dict[str, str] = {
            row["trigger_phrase"]: row["expansion_text"] for row in self.db.list_snippets(active_only=True)
        }

        transform = self._auto_apply_transform()
        worker = InferenceWorker(
            audio_array, self.transcriber, self.transformer, self.injector, self.db,
            snippets, transform["id"] if transform else self.active_mode, record_duration_ms,
            system_prompt=transform["system_prompt"] if transform else None,
            status_label=transform["title"] if transform else None,
            use_direct_formatter=(not self._llm_dictation_enabled()) and transform is None,
            save_recording=self.config.save_recordings_for_testing,
            trailing_space=self.config.injector.trailing_space,
            app_styles=self.config.app_styles if self.config.app_styles_enabled else None,
            keep_recent=self.config.keep_recent_recordings, self_correction=self.config.self_correction,
            auto_paragraphs=self.config.auto_paragraphs, trim_rambling=self.config.trim_rambling,
        )
        worker.recording_saved.connect(lambda _id: self.history_added.emit({}))  # History: show Re-transcribe
        worker.paste_missed.connect(self.paste_missed)
        worker.state_changed.connect(self._relay_worker_state)
        worker.result_ready.connect(self.history_added)
        worker.finished.connect(self._on_inference_finished)
        self._inference_worker = worker
        worker.start()

    def _on_inference_finished(self) -> None:
        self._processing = False
        self._inference_worker = None
        queue = self._dictation_queue()
        if queue:
            audio_array, record_duration_ms = queue.pop(0)
            logger.info("Running the dictation that was queued behind the previous one.")
            self._start_dictation_worker(audio_array, record_duration_ms)

    def retranscribe_history(self, history_id: int) -> bool:
        """History -> Re-transcribe: run a kept recording through the careful Whisper
        method and overwrite that row. Returns False if it can't start right now
        (engines loading, another dictation running, or the audio is gone)."""
        from src import phone_source, recent_audio

        if not self._engines_ready or self._processing or self._live_worker is not None:
            return False
        db = self.db
        phone_id = phone_source.number(history_id)
        if phone_id is None:
            audio = recent_audio.load(history_id)
        else:  # a phone dictation: its audio and text are in Phone Link's own files
            import phone_history
            from src.test_recordings import read_wav

            path = phone_history.audio_path(phone_id)
            audio = read_wav(path) if path.exists() else None

            class db:  # the one call the worker makes
                @staticmethod
                def update_history_text(_row_id, raw, text):
                    phone_history.update_text(phone_id, raw, text)
        if audio is None:
            return False
        self._processing = True
        worker = RetranscribeWorker(history_id, audio, self.transcriber, self.transformer, db)
        worker.result_ready.connect(self.history_added)
        worker.result_ready.connect(self.retranscribed)
        worker.error.connect(self.retranscribe_failed)
        worker.finished.connect(self._on_inference_finished)
        self._inference_worker = worker
        worker.start()
        return True

    def set_keep_recent_recordings(self, count: int) -> None:
        from src import recent_audio

        self.config.keep_recent_recordings = int(count)
        self.save_config()
        recent_audio.prune(int(count), self.db.saved_ids())  # lowering the number deletes the extra clips now
        if getattr(self, "phone", None):
            import phone_history

            phone_history.prune(int(count))

    def set_trim_rambling(self, enabled: bool) -> None:
        self.config.trim_rambling = enabled
        self.save_config()

    def set_auto_paragraphs(self, enabled: bool) -> None:
        self.config.auto_paragraphs = enabled
        self.save_config()

    def set_self_correction(self, enabled: bool) -> None:
        self.config.self_correction = enabled
        self.save_config()

    def _on_auto_silence(self) -> None:
        """Auto-Stop Silence Detection fired (AudioRecorder's own live RMS
        watchdog) - the user paused past their configured threshold. Ends the
        recording and runs the pipeline exactly like a manual stop would,
        through whichever release handler actually owns this recording (the
        main dictation hotkey, or a Transforms-hub hotkey), then tells the
        hotkey manager that trigger is no longer "active" so a later physical
        release/tap doesn't misfire a second, redundant stop on top of this one."""
        if not self._can_record() or not self.audio_worker.recorder.is_recording or self._is_releasing():
            return
        logger.info("[AUTO-SILENCE] Pause threshold reached - auto-stopping and committing dictation.")
        if self.hotkey_worker:
            self.hotkey_worker.manager.force_stop_active_recording()
        if self._active_transform_id is not None:
            self._on_transform_release(self._active_transform_id)
        else:
            self._on_ptt_release()

    # --- Pill-driven dictation (click / check / x on the floating pill) -------
    # Same pipeline as the hotkeys, no key involved. The mic still opens only
    # when a dictation starts and closes when it ends.

    def pill_toggle_dictation(self) -> None:
        """The pill was clicked: start a dictation - or finish the one in progress."""
        recorder = self.audio_worker.recorder if self.audio_worker else None
        if recorder is None:
            return
        if recorder.is_recording:
            self.pill_finish_dictation()
            return
        self._pill_recording = True
        self._on_ptt_press()
        if not recorder.is_recording:
            self._pill_recording = False  # the press was ignored (engines loading, busy, mic failed)

    def pill_finish_dictation(self) -> None:
        """The pill's check (or a hotkey tap): stop and type what was said."""
        if not self._can_record():
            return
        if not self.audio_worker.recorder.is_recording:
            # The pill thinks it is recording but nothing is: tell it the truth instead of leaving it on screen.
            logger.info("[PILL] Finish ignored - nothing is recording; resyncing the pill.")
            self.state_changed.emit("processing" if self._processing else "idle")
            return
        if self._is_releasing():
            logger.info("[PILL] Finish ignored - already stopping.")
            return
        logger.info("[PILL] Finish - committing dictation.")
        if self.hotkey_worker:
            self.hotkey_worker.manager.force_stop_active_recording()
        if self._active_transform_id is not None:
            self._on_transform_release(self._active_transform_id)
        else:
            self._on_ptt_release()

    def pill_cancel_dictation(self) -> None:
        """The pill's x: stop recording and throw the audio away - nothing is typed."""
        recorder = self.audio_worker.recorder if self.audio_worker else None
        if recorder is None or not recorder.is_recording or self._is_releasing():
            return
        logger.info("[PILL] Cancel - recording discarded.")
        self._pill_recording = False
        self._active_transform_id = None
        if self.hotkey_worker:
            self.hotkey_worker.manager.force_stop_active_recording()
        self.audio_worker.stop_recording()
        self.state_changed.emit("idle")

    def set_pill_click_action(self, action: str) -> None:
        self.config.pill_click_action = action
        self.save_config()

    def set_pill_shape(self, shape: str) -> None:
        self.config.pill_shape = shape
        self.save_config()

    def set_pill_position(self, x: Optional[int], y: Optional[int]) -> None:
        self.config.pill_position = None if x is None or y is None else [int(x), int(y)]
        self.save_config()

    def _on_transform_press(self, transform_id: str) -> None:
        """A per-transform hotkey (e.g. Alt+X) was pressed - same as the main PTT press, just tagged."""
        if not self._engines_ready or self._processing or self._live_worker is not None or self._is_releasing():
            return
        self._active_transform_id = transform_id
        self._ptt_press_time = time.perf_counter()
        logger.info(f"[RECORDING STARTED] (Transform: {transform_id.upper()})...")
        self._begin_recording(None)

    def _on_transform_release(self, transform_id: str) -> None:
        """
        Released a per-transform hotkey. If real speech was captured, dictate
        with that transform's own prompt (Section 4.1). If nothing usable was
        recorded - the hallmark of a quick tap rather than a held recording -
        fall back to polishing whatever's currently selected with that same
        transform instead of silently discarding (Section 4.2's "highlight
        text, tap the transform's hotkey" behavior), reusing the exact
        no-selection/short-selection guard SelectionPolishWorker already has.
        """
        if not self._engines_ready or self._is_releasing():
            return  # already stopping (e.g. key-up and auto-silence in the same instant)
        self._after_post_roll(self._finish_transform_release, transform_id)

    def _finish_transform_release(self, transform_id: str) -> None:
        self._active_transform_id = None
        audio_array = self.audio_worker.stop_recording()
        if self.config.audio_cues_enabled and audio_array is not None and len(audio_array) > 0:
            audio_cues.play_stop_cue(self.config.cue_stop_sound)  # skipped on a quick tap (no real recording) - see the selection-polish fallback below
        # The captured-audio buffer's own length, not press-to-release wall-clock time - see _on_ptt_release.
        record_duration_ms = self.audio_worker.recorder.last_duration_seconds * 1000
        transform = self.db.get_transform(transform_id)
        if not transform:
            logger.warning(f"Transform '{transform_id}' no longer exists - ignoring.")
            self.state_changed.emit("idle")
            return

        if self._processing:
            logger.warning("Pipeline is already processing a previous utterance. Skipping.")
            return
        self._processing = True

        if audio_array is not None and len(audio_array) > 0:
            snippets: Dict[str, str] = {
                row["trigger_phrase"]: row["expansion_text"] for row in self.db.list_snippets(active_only=True)
            }
            worker = InferenceWorker(
                audio_array, self.transcriber, self.transformer, self.injector, self.db,
                snippets, transform_id, record_duration_ms, system_prompt=transform["system_prompt"],
                status_label=transform["title"],
                save_recording=self.config.save_recordings_for_testing,
                trailing_space=self.config.injector.trailing_space,
                app_styles=self.config.app_styles if self.config.app_styles_enabled else None,
                keep_recent=self.config.keep_recent_recordings, self_correction=self.config.self_correction,
                auto_paragraphs=self.config.auto_paragraphs, trim_rambling=self.config.trim_rambling,
            )
            worker.recording_saved.connect(lambda _id: self.history_added.emit({}))
            worker.paste_missed.connect(self.paste_missed)
        else:
            logger.info(f"[TRANSFORM] No speech captured for '{transform_id}' - trying selected text instead.")
            worker = SelectionPolishWorker(
                self.injector, self.transformer, self.db, mode=transform_id,
                system_prompt=transform["system_prompt"],
            )

        worker.state_changed.connect(self._relay_worker_state)
        worker.result_ready.connect(self.history_added)
        worker.finished.connect(self._on_inference_finished)
        self._inference_worker = worker
        worker.start()

    def refresh_transform_hotkeys(self) -> None:
        """Re-read the DB's transform shortcuts into the live hotkey poller (after the Transforms tab edits one)."""
        if self.hotkey_worker:
            self.hotkey_worker.set_transform_hotkeys(_build_transform_hotkeys(self.db))

    # --- Live Transcription (src/live_transcriber.py) --------------------------
    # Mutually exclusive with the normal dictation pipeline, deliberately: both
    # would otherwise call the SAME shared Transcriber/WhisperModel instance
    # concurrently from different threads, and faster-whisper's CTranslate2
    # backend is not documented as safe for that. _on_ptt_press()/
    # _on_transform_press() already refuse to start while self._live_worker is
    # set (above); the guard here is the mirror image for the other direction.

    def toggle_live_transcription(self) -> None:
        if self._live_worker is not None:
            self.stop_live_transcription()
        else:
            self.start_live_transcription()

    def start_live_transcription(self) -> None:
        if not self._engines_ready or self._processing or self._live_worker is not None:
            logger.warning("Live Transcription: cannot start - engines not ready or another pipeline is active.")
            return
        from src.live_transcriber import LiveTranscriptionWorker

        logger.info("[LIVE] Starting Live Transcription session...")
        worker = LiveTranscriptionWorker(self.transcriber, self.config.audio, transformer=self.transformer)
        worker.text_chunk_received.connect(self.live_transcribe_chunk_received)
        worker.speculative_text_changed.connect(self.live_transcribe_speculative_changed)
        worker.state_changed.connect(self.live_transcribe_state_changed)
        worker.session_stopped.connect(self._on_live_session_stopped)
        worker.finished.connect(self._on_live_worker_finished)
        self._live_worker = worker
        worker.start_session()

    def pause_live_transcription(self) -> None:
        if self._live_worker is not None:
            self._live_worker.pause()

    def resume_live_transcription(self) -> None:
        if self._live_worker is not None:
            self._live_worker.resume()

    def stop_live_transcription(self) -> None:
        if self._live_worker is not None:
            self._live_worker.stop_and_save()

    def discard_live_transcription(self) -> None:
        if self._live_worker is not None:
            self._live_worker.discard()

    # --- Writing Styles (src/writing_styles.py) ---------------------------------
    # Uses the same shared Transformer.llm instance InferenceWorker/SelectionPolishWorker
    # do, so it's gated by the same self._processing single-flight guard those use -
    # not a separate flag, to actually prevent a concurrent LLM call, not just look like it.

    def trigger_writing_styles(self) -> None:
        if not self._engines_ready or self._processing or self._live_worker is not None:
            logger.warning("Writing Styles: cannot start - engines not ready or another pipeline is active.")
            return
        self._processing = True
        worker = WritingStylesWorker(self.injector, self.transformer)
        worker.no_selection.connect(self._on_writing_styles_no_selection)
        worker.selection_captured.connect(self._on_writing_styles_selection_captured)
        worker.style_ready.connect(self.writing_styles_style_ready)
        worker.all_styles_done.connect(self.writing_styles_all_done)
        worker.finished.connect(self._on_writing_styles_worker_finished)
        self._writing_styles_worker = worker
        worker.start()

    def _on_writing_styles_no_selection(self) -> None:
        logger.info("[WRITING STYLES] No text selected - nothing to show.")
        self.writing_styles_no_selection.emit()

    def _on_writing_styles_selection_captured(self, text: str) -> None:
        self._writing_styles_selection = text
        self.writing_styles_selection_ready.emit(text)

    def _on_writing_styles_worker_finished(self) -> None:
        self._writing_styles_worker = None
        self._processing = False

    def select_writing_style(self, style_id: str, styled_text: str) -> None:
        """The user picked a style card (click or number-key) - paste it over
        the original selection and record it to history, tagged so History's
        badge reads e.g. '[Style: Professional]'."""
        from src.writing_styles import WRITING_STYLES_BY_ID

        injected = self.injector.inject_text(styled_text)
        title = WRITING_STYLES_BY_ID[style_id].title if style_id in WRITING_STYLES_BY_ID else style_id
        try:
            self.db.add_history(
                timestamp=time.strftime("%Y-%m-%dT%H:%M:%S"),
                duration_seconds=0.0,
                raw_transcript=self._writing_styles_selection,
                polished_transcript=styled_text,
                mode_used=f"style_{style_id}",
                latency_ms=0.0,
                source="writing_style",
            )
        except Exception as e:
            logger.warning(f"Could not write history row for writing style: {e}")
        self.history_added.emit({
            "raw_transcript": self._writing_styles_selection, "polished_transcript": styled_text,
            "mode_used": f"style_{style_id}", "latency_ms": 0.0,
        })
        logger.info(f"[WRITING STYLES] Applied '{title}' style (injected={injected}).")

    def dismiss_writing_styles(self) -> None:
        if self._writing_styles_worker is not None:
            self._writing_styles_worker.cancel()

    def _on_live_session_stopped(self, result: dict) -> None:
        if not result or not result.get("raw", "").strip():
            logger.info("[LIVE] Session discarded or empty - nothing saved.")
            self.live_transcribe_session_saved.emit({})
            return
        try:
            history_id = self.db.add_live_transcript(
                timestamp=time.strftime("%Y-%m-%dT%H:%M:%S"),
                duration_seconds=result["duration_seconds"],
                raw_transcript=result["raw"],
                polished_transcript=result["cleaned"],
            )
            logger.success(
                f"[LIVE] Session saved (#{history_id}, {result['duration_seconds']:.0f}s, {result['word_count']} words)."
            )
        except Exception as e:
            logger.error(f"[LIVE] Could not write live-transcript history row: {e}")
        self.history_added.emit({
            "raw_transcript": result["raw"], "polished_transcript": result["cleaned"],
            "mode_used": "live", "latency_ms": 0.0,
        })
        self.live_transcribe_session_saved.emit(result)

    def _on_live_worker_finished(self) -> None:
        self._live_worker = None

    def _on_mode_cycle(self, mode: str) -> None:
        self.active_mode = mode
        self.mode_changed.emit(mode)
        logger.info(f">>> Active Mode Changed to: [{self.active_mode.upper()}] <<<")

    # --- Controller interface (tray / settings / dashboard) --------------------

    def get_active_mode(self) -> str:
        return self.active_mode

    def set_active_mode(self, mode: str) -> None:
        self._on_mode_cycle(mode)

    def cycle_active_mode(self) -> None:
        idx = MODES.index(self.active_mode) if self.active_mode in MODES else 0
        self._on_mode_cycle(MODES[(idx + 1) % len(MODES)])

    def _dictation_hotkey_label(self) -> str:
        """Idle-pill label reflecting whichever dictation trigger(s) are enabled."""
        labels = []
        if self.config.tap_toggle_enabled:
            labels.append(self.config.tap_toggle_hotkey.upper())
        if self.config.hold_to_talk_enabled:
            labels.append(self.config.hold_to_talk_hotkey.upper())
        return " / ".join(labels) if labels else "No dictation hotkey enabled"

    # --- Dictation trigger settings: each auto-saves immediately (Settings ->
    # General has no manual Save button - see settings_tab.py) and rebinds the
    # live hotkey poller on the fly, no engine restart needed. ---

    def set_tap_toggle_hotkey(self, hotkey_str: str) -> None:
        self.config.tap_toggle_hotkey = hotkey_str.lower()
        if self.hotkey_worker:
            self.hotkey_worker.set_tap_toggle_hotkey(self.config.tap_toggle_hotkey)
        self.hotkey_changed.emit(self._dictation_hotkey_label())
        self.save_config()

    def set_tap_toggle_enabled(self, enabled: bool) -> None:
        self.config.tap_toggle_enabled = enabled
        if self.hotkey_worker:
            self.hotkey_worker.set_tap_toggle_enabled(enabled)
        self.hotkey_changed.emit(self._dictation_hotkey_label())
        self.save_config()

    def set_hold_to_talk_hotkey(self, hotkey_str: str) -> None:
        self.config.hold_to_talk_hotkey = hotkey_str.lower()
        if self.hotkey_worker:
            self.hotkey_worker.set_hold_to_talk_hotkey(self.config.hold_to_talk_hotkey)
        self.hotkey_changed.emit(self._dictation_hotkey_label())
        self.save_config()

    def set_hold_to_talk_enabled(self, enabled: bool) -> None:
        self.config.hold_to_talk_enabled = enabled
        if self.hotkey_worker:
            self.hotkey_worker.set_hold_to_talk_enabled(enabled)
        self.hotkey_changed.emit(self._dictation_hotkey_label())
        self.save_config()

    def set_minimize_to_tray(self, enabled: bool) -> None:
        self.config.minimize_to_tray = enabled
        self.save_config()

    def set_audio_device(self, device_index: Optional[int]) -> None:
        self.config.audio.device_index = device_index
        if self.audio_worker:
            self.audio_worker.set_device_index(device_index)
        self.save_config()

    def set_auto_silence_seconds(self, seconds: int) -> None:
        self.config.audio.auto_silence_seconds = seconds
        if self.audio_worker:
            self.audio_worker.set_auto_silence_seconds(seconds)
        self.save_config()

    def set_profanity_filter(self, mode: str) -> None:
        self.config.profanity_filter = mode
        if self.transformer:
            self.transformer.set_profanity_filter(mode)
        self.save_config()

    def set_auto_llm_polish(self, enabled: bool) -> None:
        """Read fresh on every dictation release - no restart needed, see _on_ptt_release."""
        self.config.auto_llm_polish = enabled
        self.save_config()

    def set_audio_cues_enabled(self, enabled: bool) -> None:
        self.config.audio_cues_enabled = enabled
        self.save_config()

    def set_cue_sounds(self, start: str = None, stop: str = None) -> None:
        if start is not None:
            self.config.cue_start_sound = start
        if stop is not None:
            self.config.cue_stop_sound = stop
        self.save_config()

    def set_app_styles_enabled(self, enabled: bool) -> None:
        self.config.app_styles_enabled = enabled
        self.save_config()

    def set_app_style(self, app: str, style: Optional[str]) -> None:
        """style=None removes the app from the table (it then gets 'default')."""
        app = app.strip().lower()
        if not app:
            return
        if style is None:
            self.config.app_styles.pop(app, None)
        else:
            self.config.app_styles[app] = style
        self.save_config()

    def set_trailing_space(self, enabled: bool) -> None:
        self.config.injector.trailing_space = enabled
        self.save_config()

    def set_save_recordings_for_testing(self, enabled: bool) -> None:
        self.config.save_recordings_for_testing = enabled
        self.save_config()

    def set_auto_copy_to_clipboard(self, enabled: bool) -> None:
        self.config.injector.auto_copy_to_clipboard = enabled
        self.save_config()

    def save_config(self) -> None:
        save_config(self.config, self.config_path)

    def restart_engines(self) -> None:
        logger.info("Restarting AI engines...")
        self._engines_ready = False
        self._recorder_ready = False
        if self.hotkey_worker:
            self.hotkey_worker.stop()
        self.transcriber = None
        self.transformer = None
        self.state_changed.emit("loading")
        self._init_done_event.clear()
        threading.Thread(target=self._load_heavy_engines, daemon=True).start()
        threading.Thread(target=self._init_watchdog, daemon=True).start()

    def stop(self) -> None:
        if getattr(self, "phone", None):  # tests build a bare engine
            self.phone.stop()
        if self.hotkey_worker:
            self.hotkey_worker.stop()
        if self._live_worker is not None:
            # Shutdown, not a user-requested stop: discard() is the only safe
            # choice here (stop_and_save() still needs the worker thread to
            # run its cleanup pass and emit session_stopped, which nothing
            # can wait on mid-teardown) - and wait for the native audio
            # stream it owns to actually close, same reasoning as the
            # audio_worker check below.
            self._live_worker.discard()
            self._live_worker.wait(2000)
        if self._writing_styles_worker is not None:
            self._writing_styles_worker.cancel()
            self._writing_styles_worker.wait(2000)
        # A recording left open at shutdown (app closed mid-dictation, before
        # the hotkey was released) leaves sounddevice's native PortAudio
        # callback thread running - that thread is outside Python's threading
        # module entirely, so nothing about `daemon=True` stops it, and it can
        # keep the OS process alive (observed as "Suspended" in Task Manager)
        # long after every Python thread has exited. Best-effort: closing it
        # here is cheap and safe even if nothing was recording.
        if self.audio_worker and self.audio_worker.recorder.is_recording:
            try:
                self.audio_worker.stop_recording(wait=True)
            except Exception as e:
                logger.warning(f"Error stopping in-flight recording during shutdown: {e}")
        self.db.close()
        logger.info("Wisperno engine stopped gracefully.")
