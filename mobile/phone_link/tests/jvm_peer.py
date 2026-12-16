"""Runs a real Phone Link server (with a stand-in for Whisper) for the Android app's JVM tests.

Prints one line of JSON: {"port": ..., "payload": "WPL1:...", "expired_payload": ..., "stranger_payload": ...}
then serves until its stdin closes. Used by mobile/android/src/test (LinkClientTest.kt).
"""

import asyncio
import json
import os
import sys
import tempfile
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
if (HERE.parent / ".deps").is_dir():  # where the .bat puts Phone Link's extra packages
    sys.path.insert(0, str(HERE.parent / ".deps"))
os.environ["WISPERNO_PHONE_LINK_HOME"] = tempfile.mkdtemp(prefix="phonelink-jvm-")

from dictation_engine import DictationEngine, ReadOnlyPcData  # noqa: E402
from link_server import PhoneLinkServer  # noqa: E402
from pairing import pairing_payload  # noqa: E402
from store import PAIRING_WINDOW_SEC, DeviceStore, Settings  # noqa: E402
from src.config import AppConfig  # noqa: E402

RAW = "um so so we need to to buy milk and eggs tomorrow"


class FakeTranscriber:
    def __init__(self):
        self.calls = 0

    def transcribe(self, audio):
        self.calls += 1
        if len(audio) < 1600:
            return ""
        return RAW


async def main():
    store = DeviceStore(Path(tempfile.mkdtemp()) / "paired.json")
    settings = Settings(port=0, allow_loopback=True)
    engine = DictationEngine(config=AppConfig(), pc_data=ReadOnlyPcData(Path("/nonexistent.db")),
                             ai_polish="never", transcriber=FakeTranscriber())
    server = PhoneLinkServer(engine, store=store, settings=settings, log=lambda *a: print(*a, file=sys.stderr))
    bound = await server.start(["127.0.0.1"], port=0)
    port = bound[0][1]
    good = store.create_pending()
    expired = store.create_pending()  # drops the unused "good" entry, so put it back below
    devs = store._read()
    devs[expired.device_id].created = time.time() - PAIRING_WINDOW_SEC - 5   # a code nobody used in time
    devs[good.device_id] = good
    store._write(devs)
    # a phone the laptop has never heard of (right key, unknown id)
    fake = type(good)(device_id="ffffffffffffffff", name="x", key=good.key, created=time.time())
    out = {
        "port": port,
        "payload": pairing_payload(good, ["10.255.255.1", "127.0.0.1"], port, "Test Laptop"),
        "expired_payload": pairing_payload(expired, ["127.0.0.1"], port, "Test Laptop"),
        "stranger_payload": pairing_payload(fake, ["127.0.0.1"], port, "Test Laptop"),
    }
    print(json.dumps(out), flush=True)
    loop = asyncio.get_running_loop()
    await loop.run_in_executor(None, sys.stdin.read)
    await server.close()


if __name__ == "__main__":
    asyncio.run(main())
