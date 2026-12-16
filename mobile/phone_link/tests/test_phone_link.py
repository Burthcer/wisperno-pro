"""Phone Link laptop-side tests: protocol, security checks, cleanup pipeline, pairing payload.

Run:  python -m unittest discover -s mobile/phone_link/tests -v
Set WISPERNO_REAL_WHISPER=<model name or path> to also run a real Whisper transcription.
"""

import asyncio
import json
import os
import struct
import sys
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
if (HERE.parent / ".deps").is_dir():  # where the .bat puts Phone Link's extra packages
    sys.path.insert(0, str(HERE.parent / ".deps"))
sys.path.insert(0, str(HERE))
_tmp_home = tempfile.mkdtemp(prefix="phonelink-test-")
os.environ["WISPERNO_PHONE_LINK_HOME"] = _tmp_home

import numpy as np  # noqa: E402

from dictation_engine import DictationEngine, ReadOnlyPcData  # noqa: E402
from link_client import LinkClient  # noqa: E402
from link_crypto import T_JSON, LinkError, Session, b64d, derive_keys, with_length  # noqa: E402
from link_server import PhoneLinkServer  # noqa: E402
from net import is_tailscale_ip  # noqa: E402
from pairing import PAYLOAD_PREFIX, pairing_payload  # noqa: E402
from store import PAIRING_WINDOW_SEC, DeviceStore, Settings  # noqa: E402
import phone_history  # noqa: E402

from src.config import AppConfig  # noqa: E402


class FakeTranscriber:
    """Stands in for Whisper: returns a fixed transcript, records how much audio it got."""

    def __init__(self, text: str):
        self.text = text
        self.seconds = []

    def transcribe(self, audio):
        self.seconds.append(len(audio) / 16000)
        return self.text


def tone_pcm(seconds: float) -> bytes:
    t = np.arange(int(16000 * seconds)) / 16000
    return (np.sin(2 * np.pi * 220 * t) * 8000).astype("<i2").tobytes()


class PhoneLinkTest(unittest.IsolatedAsyncioTestCase):
    RAW = "um so so we need to to buy milk and eggs tomorrow"

    async def asyncSetUp(self):
        self.store = DeviceStore(Path(tempfile.mkdtemp()) / "paired.json")
        self.settings = Settings(port=0, allow_loopback=True)
        self.fake = FakeTranscriber(self.RAW)
        self.engine = DictationEngine(config=AppConfig(), pc_data=ReadOnlyPcData(Path("/nonexistent.db")),
                                      ai_polish="never", transcriber=self.fake)
        self.history_db = Path(tempfile.mkdtemp()) / "phone.db"
        self.server = PhoneLinkServer(self.engine, store=self.store, settings=self.settings, log=lambda *_: None,
                                      history_writer=lambda n, a, r: phone_history.add(n, a, r, path=self.history_db))
        bound = await self.server.start(["127.0.0.1"], port=0)
        self.port = bound[0][1]
        self.dev = self.store.create_pending()

    async def asyncTearDown(self):
        await self.server.close()

    def client(self, key=None, device_id=None):
        return LinkClient("127.0.0.1", self.port, device_id or self.dev.device_id, key or self.dev.key_bytes())

    async def test_dictation_round_trip_cleans_text(self):
        c = self.client()
        welcome = await c.connect()
        self.assertEqual(welcome["op"], "ok")
        self.assertEqual(welcome["engine"], "ready")
        res = await c.dictate(tone_pcm(2.0))
        await c.close()
        self.assertEqual(res["op"], "result")
        self.assertNotIn("um", res["text"].lower().split())
        self.assertTrue(res["text"][0].isupper())
        self.assertTrue(res["text"].endswith("."))
        self.assertAlmostEqual(self.fake.seconds[-1], 2.0, places=2)
        self.assertTrue(self.store.all()[0].paired)

    async def test_raw_mode_and_chat_style(self):
        c = self.client()
        await c.connect()
        raw = await c.dictate(tone_pcm(1.0), mode="raw")
        chat = await c.dictate(tone_pcm(1.0), mode="clean", style="messaging")
        await c.close()
        self.assertEqual(raw["text"], self.RAW)
        self.assertFalse(chat["text"].endswith("."))

    async def test_unknown_phone_is_refused(self):
        c = self.client(device_id="0000000000000000")
        with self.assertRaises((asyncio.IncompleteReadError, ConnectionError, LinkError)):
            await c.connect()

    async def test_wrong_key_is_refused(self):
        c = self.client(key=os.urandom(32))
        with self.assertRaises((asyncio.IncompleteReadError, ConnectionError, LinkError)):
            await c.connect()
        self.assertFalse(self.store.all()[0].paired)

    async def test_replayed_frame_closes_connection(self):
        c = self.client()
        await c.connect()
        frame = c.session.seal_json({"op": "ping"})
        c.writer.write(with_length(frame))
        await c.writer.drain()
        self.assertEqual((await c.recv())["op"], "pong")
        c.writer.write(with_length(frame))  # same counter again
        await c.writer.drain()
        with self.assertRaises((asyncio.IncompleteReadError, ConnectionError)):
            await c.recv(timeout=5)

    async def test_expired_pairing_code_is_refused(self):
        data = json.loads(self.store.path.read_text())
        data["devices"][0]["created"] = time.time() - PAIRING_WINDOW_SEC - 5
        self.store.path.write_text(json.dumps(data))
        with self.assertRaises((asyncio.IncompleteReadError, ConnectionError, LinkError)):
            await self.client().connect()

    async def test_non_tailscale_caller_is_refused(self):
        self.settings.allow_loopback = False
        with self.assertRaises((asyncio.IncompleteReadError, ConnectionError, LinkError)):
            await self.client().connect()

    async def test_phone_dictations_stay_off_laptop_unless_asked(self):
        c = self.client()
        await c.connect()
        await c.dictate(tone_pcm(1.0))
        self.assertEqual(phone_history.recent(path=self.history_db), [])
        await c.dictate(tone_pcm(1.0), keep_on_pc=True)
        await c.close()
        rows = phone_history.recent(path=self.history_db)
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["device_name"], "Test phone")

    async def test_too_short_audio_returns_empty(self):
        c = self.client()
        await c.connect()
        res = await c.dictate(tone_pcm(0.1))
        await c.close()
        self.assertEqual(res["text"], "")


class UnitTests(unittest.TestCase):
    def test_tailscale_ranges(self):
        self.assertTrue(is_tailscale_ip("100.101.2.3"))
        self.assertTrue(is_tailscale_ip("fd7a:115c:a1e0::1"))
        self.assertFalse(is_tailscale_ip("192.168.1.5"))
        self.assertFalse(is_tailscale_ip("127.0.0.1"))
        self.assertFalse(is_tailscale_ip("8.8.8.8"))

    def test_session_tamper_detected(self):
        c2s, s2c = derive_keys(os.urandom(32), os.urandom(16), os.urandom(16))
        phone, laptop = Session(c2s, s2c, is_server=False), Session(c2s, s2c, is_server=True)
        frame = bytearray(phone.seal_json({"op": "ping"}))
        frame[-1] ^= 1
        with self.assertRaises(LinkError):
            laptop.open(bytes(frame))

    def test_directions_use_different_keys(self):
        c2s, s2c = derive_keys(os.urandom(32), os.urandom(16), os.urandom(16))
        phone = Session(c2s, s2c, is_server=False)
        frame = phone.seal_json({"op": "ping"})
        with self.assertRaises(LinkError):
            Session(c2s, s2c, is_server=False).open(frame)  # a phone can't read its own frames reflected back

    def test_pairing_payload(self):
        store = DeviceStore(Path(tempfile.mkdtemp()) / "p.json")
        dev = store.create_pending()
        payload = pairing_payload(dev, ["100.64.1.2", "laptop.tail1234.ts.net"], 47130, "LAPTOP")
        self.assertTrue(payload.startswith(PAYLOAD_PREFIX))
        body = json.loads(b64d(payload[len(PAYLOAD_PREFIX):]))
        self.assertEqual(body["d"], dev.device_id)
        self.assertEqual(len(b64d(body["k"])), 32)
        self.assertEqual(body["h"][0], "100.64.1.2")

    def test_new_qr_replaces_unused_one(self):
        store = DeviceStore(Path(tempfile.mkdtemp()) / "p.json")
        first = store.create_pending()
        second = store.create_pending()
        ids = [d.device_id for d in store.all()]
        self.assertNotIn(first.device_id, ids)
        self.assertIn(second.device_id, ids)


class ModelLoaderTest(unittest.TestCase):
    """The Whisper loader looks in every place a copy may already be, and falls back to the CPU."""

    def test_search_order_and_cpu_fallback(self):
        import faster_whisper
        import dictation_engine

        calls = []

        class FakeModel:
            def __init__(self, name, device, compute_type, download_root, local_files_only):
                calls.append((device, download_root, local_files_only))
                if device == "cuda" or "installed" not in download_root:
                    raise RuntimeError("not here")

        tmp = Path(tempfile.mkdtemp())
        (tmp / "installed").mkdir()
        old_model, old_roots = faster_whisper.WhisperModel, dictation_engine.model_roots
        faster_whisper.WhisperModel = FakeModel
        dictation_engine.model_roots = lambda: [tmp / "missing", tmp / "checkout", tmp / "installed"]
        (tmp / "checkout").mkdir()
        try:
            cfg = AppConfig()
            t = dictation_engine._make_transcriber(cfg.whisper, None)
        finally:
            faster_whisper.WhisperModel, dictation_engine.model_roots = old_model, old_roots
        self.assertEqual(t.loaded_on, "cpu")
        self.assertNotIn(str(tmp / "missing"), [c[1] for c in calls])        # skipped: folder doesn't exist
        self.assertTrue(all(c[2] for c in calls))                           # found locally: no download tried
        self.assertEqual(calls[-1], ("cpu", str(tmp / "installed"), True))


@unittest.skipUnless(os.environ.get("WISPERNO_REAL_WHISPER"), "set WISPERNO_REAL_WHISPER to run real Whisper")
class RealWhisperTest(unittest.IsolatedAsyncioTestCase):
    async def test_real_transcription_over_the_link(self):
        import soundfile  # noqa: F401  (only to fail early with a clear message if missing)

        cfg = AppConfig()
        cfg.whisper.model_name = os.environ["WISPERNO_REAL_WHISPER"]
        cfg.whisper.device, cfg.whisper.compute_type = "cpu", "int8"
        engine = DictationEngine(config=cfg, pc_data=ReadOnlyPcData(Path("/nonexistent.db")), ai_polish="never")
        store = DeviceStore(Path(tempfile.mkdtemp()) / "p.json")
        server = PhoneLinkServer(engine, store=store, settings=Settings(port=0, allow_loopback=True), log=print)
        port = (await server.start(["127.0.0.1"], port=0))[0][1]
        dev = store.create_pending()
        wav = os.environ.get("WISPERNO_TEST_WAV")
        import soundfile as sf

        audio, sr = sf.read(wav, dtype="int16")
        assert sr == 16000
        c = LinkClient("127.0.0.1", port, dev.device_id, dev.key_bytes())
        await c.connect()
        t0 = time.perf_counter()
        res = await c.dictate(audio.tobytes())
        print(f"\nREAL WHISPER RESULT: {res['text']!r}  stt={res['stt_ms']}ms total={res['total_ms']}ms "
              f"round trip={(time.perf_counter() - t0) * 1000:.0f}ms")
        await c.close()
        await server.close()
        self.assertTrue(res["text"].strip())


if __name__ == "__main__":
    unittest.main()
