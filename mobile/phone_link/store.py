"""
Where Phone Link keeps its own files: paired phones and its settings.

They live in %APPDATA%\\WispernoPro\\PhoneLink - next to, but never inside,
the PC app's own settings and history. Nothing here reads or writes the PC
app's files except the read-only dictionary/snippets lookup in
dictation_engine.py.
"""

import json
import os
import secrets
import socket
import threading
import time
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Dict, List, Optional

from link_crypto import b64d, b64e

PAIRING_WINDOW_SEC = 10 * 60   # a QR code that was never scanned and used stops working after this
DEFAULT_PORT = 47130


def home_dir() -> Path:
    override = os.environ.get("WISPERNO_PHONE_LINK_HOME")
    if override:
        path = Path(override)
    else:
        base = Path(os.environ.get("APPDATA", str(Path.home())))
        path = base / "WispernoPro" / "PhoneLink"
    path.mkdir(parents=True, exist_ok=True)
    return path


def _atomic_write(path: Path, data: str) -> None:
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(data, encoding="utf-8")
    os.replace(tmp, path)


@dataclass
class Settings:
    port: int = DEFAULT_PORT
    # Free the graphics memory Phone Link's Whisper uses after this many idle minutes (0 = keep it loaded,
    # fastest). The next dictation after an unload waits a few seconds while it loads again.
    unload_after_minutes: int = 0
    # "auto": AI polish only when the graphics card has room for it next to the PC app. "never": rules only.
    ai_polish: str = "auto"
    # TEST ONLY, set by --test-local and never read from settings.json: answer on 127.0.0.1 too.
    allow_loopback: bool = False

    @classmethod
    def load(cls) -> "Settings":
        path = home_dir() / "settings.json"
        if not path.exists():
            s = cls()
            s.save()
            return s
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            known = {k: v for k, v in data.items() if k in cls.__dataclass_fields__ and k != "allow_loopback"}
            return cls(**known)
        except Exception:
            return cls()

    def save(self) -> None:
        _atomic_write(home_dir() / "settings.json", json.dumps(asdict(self), indent=2))


@dataclass
class Device:
    device_id: str
    name: str
    key: str                       # base64url, 32 bytes
    created: float
    paired: bool = False           # becomes True on the phone's first successful connection
    last_seen: float = 0.0

    def key_bytes(self) -> bytes:
        return b64d(self.key)


class DeviceStore:
    """paired_phones.json - read fresh on every connection, so pairing from another window just works."""

    _lock = threading.Lock()

    def __init__(self, path: Optional[Path] = None):
        self.path = path or (home_dir() / "paired_phones.json")

    def _read(self) -> Dict[str, Device]:
        if not self.path.exists():
            return {}
        try:
            raw = json.loads(self.path.read_text(encoding="utf-8"))
            return {d["device_id"]: Device(**d) for d in raw.get("devices", [])}
        except Exception:
            return {}

    def _write(self, devices: Dict[str, Device]) -> None:
        _atomic_write(self.path, json.dumps({"devices": [asdict(d) for d in devices.values()]}, indent=2))

    def all(self) -> List[Device]:
        with self._lock:
            return list(self._read().values())

    def get_usable(self, device_id: str) -> Optional[Device]:
        """A paired phone, or one whose QR code was made in the last PAIRING_WINDOW_SEC."""
        with self._lock:
            dev = self._read().get(device_id)
        if dev is None:
            return None
        if not dev.paired and time.time() - dev.created > PAIRING_WINDOW_SEC:
            return None
        return dev

    def create_pending(self, name: str = "Phone") -> Device:
        with self._lock:
            devices = self._read()
            # Unused QR codes from earlier attempts are dropped, so only one can ever be waiting.
            devices = {k: v for k, v in devices.items() if v.paired}
            dev = Device(device_id=secrets.token_hex(8), name=name, key=b64e(secrets.token_bytes(32)), created=time.time())
            devices[dev.device_id] = dev
            self._write(devices)
            return dev

    def mark_seen(self, device_id: str, name: Optional[str] = None) -> None:
        with self._lock:
            devices = self._read()
            dev = devices.get(device_id)
            if dev is None:
                return
            dev.paired = True
            dev.last_seen = time.time()
            if name:
                dev.name = name[:40]
            self._write(devices)

    def forget(self, device_id: str) -> bool:
        with self._lock:
            devices = self._read()
            if device_id not in devices:
                return False
            del devices[device_id]
            self._write(devices)
            return True


def laptop_name() -> str:
    return socket.gethostname()[:40] or "Laptop"
