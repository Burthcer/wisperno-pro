"""
The laptop half of a phone dictation: audio in, clean text out.

It reuses Wisperno Pro's own engine code from src/ (the same Whisper setup,
dictionary, self-correction, rule-based cleanup, lists, profanity filter and,
when there's room on the graphics card, the same AI polish), but runs in its
own process. So the PC app's code, settings and history are never changed:
the PC app's config.yaml, dictionary and snippets are only ever read.
"""

import hashlib
import json
import os
import sqlite3
import sys
import threading
import time
from pathlib import Path
from typing import Dict, List, Optional

import numpy as np

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from loguru import logger  # noqa: E402

from src.app_context import apply_app_style  # noqa: E402
from src.config import AppConfig, load_config  # noqa: E402
from src.direct_formatter import format_direct  # noqa: E402
from src.paragraphing import split_into_paragraphs  # noqa: E402
from src.ramble_trim import trim_rambling  # noqa: E402
from src.self_correction import apply_self_correction  # noqa: E402
from src.swear_filter import apply_profanity_filter, neutralize_profanity  # noqa: E402
from src.vocabulary import Vocabulary  # noqa: E402
from src.writing_styles import WRITING_STYLES_BY_ID  # noqa: E402

SAMPLE_RATE = 16000
LLM_MIN_FREE_MB = 3200   # the Smart preset needs ~2.5 GB plus working room
STYLES = ("default", "messaging", "code")
EMOJIFY = "style_emojify"   # the one Writing Style (Alt+V) that isn't also a transform
NO_AI = "The laptop's AI has no room on the graphics card right now."


class ReadOnlyPcData:
    """The PC app's dictionary and snippets, opened read-only. Missing or locked = just no extras."""

    def __init__(self, db_path: Optional[Path] = None):
        if db_path is None:
            from src.branding import APP_DATA_DIR_NAME

            db_path = Path(os.environ.get("APPDATA", str(Path.home()))) / APP_DATA_DIR_NAME / "wisperno.db"
        self.db_path = db_path

    def _query(self, sql: str) -> List[Dict]:
        if not self.db_path.exists():
            return []
        try:
            conn = sqlite3.connect(f"{self.db_path.as_uri()}?mode=ro", uri=True, timeout=2)
            conn.row_factory = sqlite3.Row
            try:
                return [dict(r) for r in conn.execute(sql).fetchall()]
            finally:
                conn.close()
        except Exception as e:
            logger.warning(f"Could not read the PC app's dictionary/snippets (read-only): {e}")
            return []

    def transforms(self) -> List[Dict]:
        return self._query("SELECT * FROM transforms WHERE is_active = 1 ORDER BY sort_order, title COLLATE NOCASE")

    def list_dictionary(self) -> List[Dict]:
        return self._query("SELECT * FROM dictionary ORDER BY word COLLATE NOCASE")

    def snippets(self) -> Dict[str, str]:
        rows = self._query("SELECT trigger_phrase, expansion_text FROM snippets WHERE is_active = 1")
        return {r["trigger_phrase"].strip().lower().rstrip(".!? "): r["expansion_text"] for r in rows}


def model_roots() -> List[Path]:
    """Where Whisper's files may already be: this checkout, then the installed Wisperno Pro."""
    roots = [REPO_ROOT / "models"]
    local = os.environ.get("LOCALAPPDATA")
    if local:
        roots.append(Path(local) / "Programs" / "Wisperno Pro" / "models")
    extra = os.environ.get("WISPERNO_MODELS_DIR")
    if extra:
        roots.insert(0, Path(extra))
    return roots


def free_gpu_mb() -> Optional[float]:
    try:
        import pynvml

        pynvml.nvmlInit()
        handle = pynvml.nvmlDeviceGetHandleByIndex(0)
        return pynvml.nvmlDeviceGetMemoryInfo(handle).free / (1024 * 1024)
    except Exception:
        return None


def _warm_up(transcriber) -> None:
    """One throwaway pass, so the first real dictation doesn't pay for the graphics card's set-up (~3 s)."""
    try:
        noise = np.random.default_rng(0).normal(0, 0.01, SAMPLE_RATE).astype(np.float32)
        segments, _ = transcriber.model.transcribe(noise, language="en", vad_filter=False, beam_size=1)
        list(segments)
    except Exception as e:
        logger.warning(f"Speech engine warm-up failed (non-fatal): {e}")


def _make_transcriber(config, vocabulary):
    from faster_whisper import WhisperModel

    from src.transcriber import Transcriber

    class PhoneTranscriber(Transcriber):
        """Wisperno Pro's Transcriber, looking for the model in every place it may already be."""

        def _load_model(self) -> WhisperModel:
            last_error: Optional[Exception] = None
            for local_only in (True, False):  # a download only if no copy exists anywhere
                for root in model_roots():
                    if local_only and not root.exists():
                        continue
                    for device, compute in ((self.config.device, self.config.compute_type), ("cpu", "int8")):
                        try:
                            t0 = time.perf_counter()
                            model = WhisperModel(self.config.model_name, device=device, compute_type=compute,
                                                 download_root=str(root), local_files_only=local_only)
                            logger.info(f"Whisper '{self.config.model_name}' on {device} from {root} "
                                        f"in {(time.perf_counter() - t0) * 1000:.0f} ms")
                            self.loaded_on = device
                            return model
                        except Exception as e:
                            last_error = e
                    if not local_only:
                        break
            raise RuntimeError(f"Could not load Whisper '{self.config.model_name}': {last_error}")

    return PhoneTranscriber(config=config, vocabulary=vocabulary)


class DictationEngine:
    """Thread-safe: one dictation at a time goes through the models (the GPU would serialize them anyway)."""

    def __init__(self, config: Optional[AppConfig] = None, pc_data: Optional[ReadOnlyPcData] = None,
                 ai_polish: str = "auto", transcriber=None):
        self.config = config or load_config()
        self.pc_data = pc_data or ReadOnlyPcData()
        self.ai_polish = ai_polish
        self._transcriber = transcriber
        self._transformer = None
        self._llm_failed = False
        self._lock = threading.Lock()
        self._loading = threading.Event()
        self.last_used = time.time()
        self.vocabulary = Vocabulary(db=None)
        self.vocabulary.db = self.pc_data
        self.vocabulary.reload()
        self.snippets = self.pc_data.snippets()

    # --- lifecycle -------------------------------------------------------------------------------------------

    @property
    def ready(self) -> bool:
        return self._transcriber is not None

    def status(self) -> str:
        if self.ready:
            return "ready"
        return "loading" if self._loading.is_set() else "idle"

    def load(self) -> None:
        with self._lock:
            self._load_locked()

    def _load_locked(self) -> None:
        if self._transcriber is not None:
            return
        self._loading.set()
        try:
            from src.cuda_runtime import add_cuda_dll_dirs

            add_cuda_dll_dirs()
            transcriber = _make_transcriber(self.config.whisper, self.vocabulary)
            _warm_up(transcriber)
            self._transcriber = transcriber
        finally:
            self._loading.clear()

    def prepare(self, mode: str) -> None:
        """Called when a dictation starts, so loading happens while you're still talking."""
        with self._lock:
            self._load_locked()
            if mode != "polish" or self._transformer is not None:
                return
            llm = self._llm()
            if llm is None:
                return
            try:
                llm.clean("so um this is a quick warm up sentence")  # reads the whole prompt once
            except Exception as e:
                logger.warning(f"AI polish warm-up failed: {e}")

    def unload(self) -> None:
        with self._lock:
            self._transcriber = None
            self._transformer = None
        import gc

        gc.collect()
        logger.info("Phone Link unloaded its models to free graphics memory.")

    def refresh_pc_data(self) -> None:
        """Pick up dictionary/snippet changes made in the PC app (cheap, read-only)."""
        self.vocabulary.reload()
        self.snippets = self.pc_data.snippets()

    # --- transforms: the PC app's Transforms page, plus Emojify ----------------------------------------------

    def _transform_rows(self) -> List[Dict]:
        return self.pc_data.transforms()

    def transforms(self) -> List[Dict]:
        items = [{"id": r["id"], "name": r["title"], "about": r["description"] or "", "prompt": r["system_prompt"],
                  "builtin": bool(r["is_default"])} for r in self._transform_rows()]
        items.append({"id": EMOJIFY, "name": "Emojify", "about": "Lively, with a few well-placed emojis.",
                      "prompt": "", "builtin": True, "locked": True})
        return items

    def transforms_rev(self) -> str:
        """Changes whenever the list does, so the phone only fetches it when it has to."""
        return hashlib.sha1(json.dumps(self.transforms(), sort_keys=True).encode("utf-8")).hexdigest()[:12]

    def _prompt(self, transform_id: str) -> str:
        if transform_id == EMOJIFY:
            return WRITING_STYLES_BY_ID["emojify"].system_prompt
        return next((r["system_prompt"] for r in self._transform_rows() if r["id"] == transform_id), "")

    def rewrite(self, text: str, transform_id: str) -> str:
        """Text already typed, run through a transform (the PC app's wand button)."""
        prompt = self._prompt(transform_id)
        if not prompt:
            raise RuntimeError("That transform is no longer on the laptop.")
        with self._lock:
            self.last_used = time.time()
            llm = self._llm()
            if llm is None:
                raise RuntimeError(NO_AI)
            out = llm.transform_with_prompt(text, prompt, label=transform_id)
            if llm.last_fallback_applied:
                raise RuntimeError("The laptop's AI couldn't rewrite that one. Your text is unchanged.")
            return out

    def save_transform(self, data: Dict) -> None:
        raise RuntimeError("Open Wisperno Pro on the laptop to change transforms.")

    def delete_transform(self, transform_id: str) -> None:
        raise RuntimeError("Open Wisperno Pro on the laptop to change transforms.")

    def _llm(self):
        if self.ai_polish == "never" or self._llm_failed:
            return None
        if self._transformer is not None:
            return self._transformer
        free = free_gpu_mb()
        if free is None or free < LLM_MIN_FREE_MB:
            logger.info(f"AI polish skipped: {free if free is not None else 'unknown'} MB free on the graphics card "
                        f"(needs {LLM_MIN_FREE_MB}). Using the quick rule-based cleanup.")
            return None
        try:
            from src.transformer import Transformer

            self._transformer = Transformer(config=self.config.llm, prompts=self.config.prompts,
                                            profanity_filter=self.config.profanity_filter, vocabulary=self.vocabulary)
            return self._transformer
        except Exception as e:
            logger.warning(f"AI polish unavailable ({e}); using the rule-based cleanup.")
            self._llm_failed = True
            return None

    # --- the dictation itself --------------------------------------------------------------------------------

    @staticmethod
    def pcm16_to_float(pcm: bytes) -> np.ndarray:
        if len(pcm) % 2:
            pcm = pcm[:-1]
        return np.frombuffer(pcm, dtype="<i2").astype(np.float32) / 32768.0

    def process(self, pcm: bytes, mode: str = "clean", style: str = "default", careful: bool = False,
                transform: str = "", profanity: str = "") -> Dict:
        """mode: 'clean' (fast rules), 'polish' (AI when there's room, else rules), 'raw' (Whisper only).
        [transform] is a transform's id: its own prompt is used instead, when the AI has room."""
        t0 = time.perf_counter()
        audio = self.pcm16_to_float(pcm)
        seconds = len(audio) / SAMPLE_RATE
        with self._lock:
            self._load_locked()
            self.last_used = time.time()
            if seconds < self.config.audio.min_duration_sec:
                return {"text": "", "raw": "", "seconds": seconds, "stt_ms": 0, "total_ms": 0, "cleanup": "none"}
            t_stt = time.perf_counter()
            raw = (self._transcriber.transcribe(audio, careful=True) if careful else self._transcriber.transcribe(audio)) or ""
            stt_ms = (time.perf_counter() - t_stt) * 1000
            text, cleanup = self._clean(raw, mode, style, transform)
            text = self.swearing(text, profanity)
        total_ms = (time.perf_counter() - t0) * 1000
        return {"text": text, "raw": raw, "seconds": round(seconds, 2), "stt_ms": round(stt_ms),
                "total_ms": round(total_ms), "cleanup": cleanup}

    @staticmethod
    def swearing(text: str, how: str) -> str:
        """The phone's own swearing setting: "soften" (neutral wording that keeps the sentence whole) or "mask" (f***).
        "remove" is what older phone apps sent; it now means the same as soften, because deleting a word outright left
        broken sentences. Anything else, or nothing, leaves the text as the laptop's own setting made it."""
        if how in ("soften", "remove"):
            return neutralize_profanity(text)
        if how == "mask":
            return apply_profanity_filter(text, "censor")
        return text

    def _clean(self, raw: str, mode: str, style: str, transform: str = ""):
        raw = raw.strip()
        if not raw:
            return "", "none"
        if mode == "raw":
            return raw, "raw"
        cfg = self.config
        if cfg.self_correction:
            corrected = apply_self_correction(raw)
            if not corrected.strip():
                return "", "none"
            raw = corrected
        if cfg.trim_rambling:
            raw = trim_rambling(raw)
        normalized = raw.lower().rstrip(".!? ")
        if normalized in self.snippets:
            return self.snippets[normalized], "snippet"
        cleanup = "rules"
        text = None
        prompt = self._prompt(transform) if transform else ""
        if prompt:
            llm = self._llm()
            if llm is not None:
                try:
                    out = llm.transform_with_prompt(raw, prompt, label=transform)
                    if not llm.last_fallback_applied:
                        text, cleanup = out, "transform"
                except Exception as e:
                    logger.warning(f"Transform '{transform}' failed ({e}); using the usual clean-up.")
        if text is None and mode == "polish":
            llm = self._llm()
            if llm is not None:
                try:
                    text = llm.clean(raw)
                    cleanup = "ai"
                except Exception as e:
                    logger.warning(f"AI polish failed ({e}); falling back to rules.")
        if text is None:
            text = apply_profanity_filter(format_direct(raw), cfg.profanity_filter)
        style = style if style in STYLES else "default"
        if style != "default":
            text = apply_app_style(text, style)
        elif cfg.auto_paragraphs and cleanup != "transform":
            text = split_into_paragraphs(text)
        return text, cleanup
