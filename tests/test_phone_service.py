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

    hotkeys_refreshed = 0

    def refresh_transform_hotkeys(self):
        self.hotkeys_refreshed += 1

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


class Writer:
    """Stands in for the LLM: shows which instruction it was given."""

    llm = object()
    last_fallback_applied = False

    def transform_with_prompt(self, text, prompt, label="custom"):
        return f"[{label}] {prompt.split()[0]}: {text}"


def client_for(payload: str) -> LinkClient:
    info = json.loads(b64d(payload[len("WPL1:"):]))
    return LinkClient(info["h"][0], info["p"], info["d"], b64d(info["k"]), "Test phone")


async def transforms(payload: str, engine):
    client = client_for(payload)
    welcome = await client.connect()
    listed = await client.ask({"op": "transforms"})
    ids = [t["id"] for t in listed["items"]]
    assert welcome["transforms_rev"] == listed["rev"], (welcome, listed["rev"])
    assert ids == [t["id"] for t in engine.db.list_transforms()] + ["style_emojify"], ids

    # add one on the phone: it lands on the PC, then run it over typed text and over speech
    listed = await client.ask({"op": "transform_save", "name": "Pirate", "prompt": "Talk like a pirate."})
    mine = next(t for t in listed["items"] if t["name"] == "Pirate")
    assert not mine["builtin"] and engine.db.get_transform(mine["id"])["system_prompt"] == "Talk like a pirate."
    assert listed["rev"] != welcome["transforms_rev"]
    rewritten = await client.ask({"op": "rewrite", "text": "hello there", "transform": mine["id"]})
    assert rewritten["text"] == f"[{mine['id']}] Talk: hello there", rewritten
    spoken = await client.dictate(np.zeros(32000, dtype="<i2").tobytes(), mode="polish", transform=mine["id"])
    assert spoken["cleanup"] == "transform" and spoken["text"].startswith(f"[{mine['id']}] Talk:"), spoken

    # edit, then delete; built-in ones can't be deleted
    listed = await client.ask({"op": "transform_save", "id": mine["id"], "name": "Sailor", "prompt": "Talk like a sailor."})
    assert [t["name"] for t in listed["items"] if t["id"] == mine["id"]] == ["Sailor"]
    listed = await client.ask({"op": "transform_delete", "id": mine["id"]})
    assert mine["id"] not in [t["id"] for t in listed["items"]]
    listed = await client.ask({"op": "transform_delete", "id": "tone_casual"})
    assert "tone_casual" in [t["id"] for t in listed["items"]]
    assert (await client.ask({"op": "transform_save", "name": "", "prompt": "x"}))["op"] == "error"

    engine.transformer = None  # no room for the AI
    assert (await client.ask({"op": "rewrite", "text": "hi", "transform": "tone_casual"}))["op"] == "error"
    await client.close()


async def dictate(payload: str):
    client = client_for(payload)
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

    engine.transformer = Writer()
    asyncio.run(transforms(code, engine))
    QApplication.processEvents()  # the hotkey refresh is queued from the link's thread
    assert engine.hotkeys_refreshed == 4, engine.hotkeys_refreshed  # save, save, delete, delete

    from src.ui.phone_tab import PhoneTab, qr_pixmap

    engine.phone = service
    tab = PhoneTab(engine)
    tab.show_code()
    assert not tab.qr_label.pixmap().isNull() and tab._code.startswith("WPL1:")
    assert not qr_pixmap(code, 200).isNull()

    # the phone's own swearing setting (optional field on the start message)
    from mobile.phone_link.dictation_engine import DictationEngine as _E
    angry = "what the fuck is this shit"
    assert _E.swearing(angry, "") == angry and _E.swearing(angry, "keep") == angry
    assert "fuck" not in _E.swearing(angry, "soften") and "shit" not in _E.swearing(angry, "soften")
    assert _E.swearing(angry, "mask").startswith("what the f***")
    assert _E.swearing(angry, "remove") == _E.swearing(angry, "soften")  # old phones' "remove" is soften now
    # the sentence stays whole and says the same thing, only milder
    assert _E.swearing("What the actual fuck do you not understand about my goddamn instructions?", "soften") == \
        "What on earth do you not understand about my instructions?"
    assert _E.swearing("Shut the fuck up", "soften") == "Shut up"
    assert _E.swearing("I don't give a shit about it", "soften") == "I don't care about it"
    assert _E.swearing("you are a fucking idiot", "soften") == "you are an idiot"
    assert _E.swearing("Damn, that's good", "soften") == "That's good"

    service.forget(device)
    assert service.paired_phones() == []
    service.stop()
    assert not service.listening and service.status == "Off"
    print("ok")


if __name__ == "__main__":
    main()
