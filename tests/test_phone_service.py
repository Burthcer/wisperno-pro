"""
The phone link inside the PC app: a phone pairs with a code from the Phone tab and dictates through the app's
own models. Stand-ins replace the models; the connection, pairing and encryption are real.
"""

import asyncio
import json
import os
import sys
import tempfile
import threading
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ["WISPERNO_PHONE_LINK_HOME"] = tempfile.mkdtemp(prefix="phone-service-")
ROOT = Path(__file__).resolve().parent.parent
for p in (ROOT, ROOT / "mobile" / "phone_link", ROOT / "mobile" / "phone_link" / "tests", ROOT / "mobile" / "phone_link" / ".deps"):
    sys.path.insert(0, str(p))

import numpy as np  # noqa: E402
from PySide6.QtCore import QObject, Signal  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

from link_client import LinkClient  # noqa: E402
from link_crypto import b64d  # noqa: E402
from src.config import AppConfig  # noqa: E402
from src.database import WispernoDB  # noqa: E402
from src.model_lock import one_at_a_time  # noqa: E402
from src.phone_service import PhoneService  # noqa: E402
from src.vocabulary import Vocabulary  # noqa: E402


class Whisper:
    def __init__(self):
        self.seconds = []

    @one_at_a_time
    def transcribe(self, audio):
        self.seconds.append(len(audio) / 16000)
        return "um so so we need to to buy milk"


class Engine(QObject):
    history_added = Signal(dict)

    def __init__(self):
        super().__init__()
        self.config = AppConfig()
        self.db = WispernoDB(Path(tempfile.mkdtemp()) / "wisperno.db")
        self.vocabulary = Vocabulary(db=self.db)
        self.transcriber = Whisper()
        self.transformer = None
        self._engines_ready = True
        self._init_done_event = threading.Event()
        self._init_done_event.set()


async def dictate(payload: str):
    info = json.loads(b64d(payload[len("WPL1:"):]))
    client = LinkClient(info["h"][0], info["p"], info["d"], b64d(info["k"]), "Test phone")
    await client.connect()
    result = await client.dictate(np.zeros(32000, dtype="<i2").tobytes())
    await client.close()
    return result


def main():
    QApplication.instance() or QApplication([])
    engine = Engine()
    service = PhoneService(engine)
    assert not service.enabled and not service.listening  # off until switched on

    service.start(hosts=["127.0.0.1"])
    for _ in range(100):
        if service.listening:
            break
        threading.Event().wait(0.05)
    assert service.listening, service.status

    device, code = service.new_pairing_code()
    result = asyncio.run(dictate(code))
    assert result["op"] == "result" and "milk" in result["text"] and not result["text"].startswith("um"), result
    assert engine.transcriber.seconds == [2.0]  # the app's own model did the work
    assert [d.device_id for d in service.paired_phones()] == [device]
    assert engine.db.list_history() == []  # never in the PC's history

    from src.ui.phone_tab import PhoneTab, qr_pixmap

    engine.phone = service
    tab = PhoneTab(engine)
    tab.show_code()
    assert not tab.qr_label.pixmap().isNull() and tab._code.startswith("WPL1:")
    assert not qr_pixmap(code, 200).isNull()

    service.forget(device)
    assert service.paired_phones() == []
    service.stop()
    assert not service.listening and service.status == "Off"
    print("ok")


if __name__ == "__main__":
    main()
