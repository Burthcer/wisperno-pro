"""
TEST ONLY. The PC app's phone link for the Android emulator tests: real Whisper, a throwaway database and
pairing folder, and a stand-in for the AI that just SHOUTS what it was asked to rewrite, so a test can tell.

    python emulator_server.py code.txt      writes the pairing code to code.txt, then serves until stopped
"""

import os
import sys
import tempfile
import threading
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
for p in (ROOT, HERE.parent, HERE.parent / ".deps"):
    sys.path.insert(0, str(p))
os.environ["WISPERNO_PHONE_LINK_HOME"] = tempfile.mkdtemp(prefix="phone-emulator-")

from PySide6.QtCore import QCoreApplication, QObject, Signal  # noqa: E402

from dictation_engine import _make_transcriber  # noqa: E402
from pairing import pairing_payload  # noqa: E402
from src.config import load_config  # noqa: E402
from src.database import WispernoDB  # noqa: E402
from src.phone_service import PhoneService  # noqa: E402
from src.vocabulary import Vocabulary  # noqa: E402
from store import DeviceStore, laptop_name  # noqa: E402


class Shouter:
    llm = object()
    last_fallback_applied = False

    def transform_with_prompt(self, text, prompt, label="custom"):
        return text.upper()

    def clean(self, text):
        return text


class Engine(QObject):
    history_added = Signal(dict)

    def __init__(self):
        super().__init__()
        from src.cuda_runtime import add_cuda_dll_dirs

        add_cuda_dll_dirs()
        self.config = load_config()
        self.db = WispernoDB(Path(tempfile.mkdtemp()) / "wisperno.db")
        self.vocabulary = Vocabulary(db=self.db)
        self.transcriber = _make_transcriber(self.config.whisper, self.vocabulary)
        self.transformer = Shouter()
        self._engines_ready = True
        self._init_done_event = threading.Event()
        self._init_done_event.set()

    def refresh_transform_hotkeys(self):
        pass


import socket  # noqa: E402
socket.gethostname = lambda: "MY-LAPTOP"  # screenshots are public: never show this PC's real name

def main():
    app = QCoreApplication([])
    service = PhoneService(Engine())
    service.start(hosts=["127.0.0.1"])
    for _ in range(200):
        if service.listening:
            break
        threading.Event().wait(0.05)
    assert service.listening, service.status
    code = pairing_payload(DeviceStore().create_pending(), ["10.0.2.2"], service.port, laptop_name())
    Path(sys.argv[1]).write_text(code, encoding="utf-8")
    print("serving", flush=True)
    app.exec()


if __name__ == "__main__":
    main()
