"""
The phone link inside the PC app: the Wisperno Android app dictates through the models already loaded here.

It is mobile/phone_link's server (same pairing, encryption and Tailscale-only rules) running on its own
thread, with this app's Whisper and LLM instead of a second copy of them. Off until switched on in the
Phone tab. Phone dictations are not added to this PC's History: the Phone tab lists them (src/phone_source.py).
"""

import asyncio
import sys
import threading
from pathlib import Path
from typing import Dict, List, Optional

from loguru import logger
from PySide6.QtCore import QObject, Signal

if not getattr(sys, "frozen", False):  # from source; the built app has these modules bundled
    _link = Path(__file__).resolve().parent.parent / "mobile" / "phone_link"
    if str(_link) not in sys.path:
        sys.path.insert(1, str(_link))

SETTING = "phone_link_enabled"
ENGINE_WAIT_SEC = 120


def _phone_engine(app_engine, transforms_changed=lambda: None):
    """Phone Link's dictation pipeline, fed by the PC app's loaded models, dictionary, snippets and settings."""
    from dictation_engine import DictationEngine

    class _NoData:
        def list_dictionary(self):
            return []

        def snippets(self):
            return {}

    class AppModels(DictationEngine):
        def __init__(self):
            super().__init__(config=app_engine.config, pc_data=_NoData())
            self.vocabulary = app_engine.vocabulary
            self.refresh_pc_data()

        @property
        def ready(self):
            return app_engine._engines_ready

        def status(self):
            return "ready" if app_engine._engines_ready else "loading"

        def load(self):
            app_engine._init_done_event.wait(ENGINE_WAIT_SEC)

        def _load_locked(self):
            app_engine._init_done_event.wait(ENGINE_WAIT_SEC)
            self._transcriber = app_engine.transcriber  # looked up every time: "restart engines" replaces it
            if self._transcriber is None:
                raise RuntimeError("Wisperno on the laptop hasn't loaded its speech engine yet.")

        def _transform_rows(self):
            return app_engine.db.list_transforms(active_only=True)

        def save_transform(self, data):
            tid = str(data.get("id", ""))
            name = str(data.get("name", "")).strip()[:60]
            about = str(data.get("about", "")).strip()[:200]
            prompt = str(data.get("prompt", "")).strip()[:8000]
            if not name or not prompt:
                raise ValueError("A transform needs a name and an instruction.")
            if not tid:
                app_engine.db.add_transform(name, about, "", prompt)
            elif app_engine.db.get_transform(tid):
                app_engine.db.update_transform(tid, title=name, description=about, system_prompt=prompt)
            else:
                raise ValueError("That transform is no longer on the laptop.")
            transforms_changed()

        def delete_transform(self, transform_id):
            app_engine.db.delete_transform(transform_id)  # built-in ones are kept
            transforms_changed()

        def _llm(self):
            llm = app_engine.transformer
            return llm if llm is not None and llm.llm is not None else None

        def prepare(self, mode):
            pass  # the app has everything loaded already

        def unload(self):
            pass  # not ours to unload

        def refresh_pc_data(self):
            self.snippets = {r["trigger_phrase"].strip().lower().rstrip(".!? "): r["expansion_text"]
                             for r in app_engine.db.list_snippets(active_only=True)}

    return AppModels()


class PhoneService(QObject):
    changed = Signal()  # status text or paired phones may differ now
    transforms_changed = Signal()  # the phone added, edited or deleted a transform

    def __init__(self, app_engine):
        super().__init__()
        self.engine = app_engine
        self.status = "Off"
        self.hosts: List[str] = []  # addresses a phone can use, once listening
        self.port = 0
        self._thread: Optional[threading.Thread] = None
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._stop: Optional[asyncio.Event] = None
        self.transforms_changed.connect(self._reload_transforms)  # queued onto the app's own thread

    def _reload_transforms(self) -> None:
        self.engine.refresh_transform_hotkeys()

    # --- on/off ----------------------------------------------------------------------------------------------

    @property
    def enabled(self) -> bool:
        return self.engine.db.get_setting(SETTING) == "1"

    @property
    def listening(self) -> bool:
        return bool(self.hosts)

    def set_enabled(self, on: bool) -> None:
        self.engine.db.set_setting(SETTING, "1" if on else "0")
        if on:
            self.start()
        else:
            self.stop()

    def start(self, hosts: Optional[List[str]] = None) -> None:
        """[hosts] is for tests; normally it listens on this laptop's Tailscale address only."""
        if self._thread is not None:
            return
        self._set("Starting…")
        ready = threading.Event()
        self._thread = threading.Thread(target=self._run, args=(hosts, ready), name="phone-link", daemon=True)
        self._thread.start()
        ready.wait(5)

    def stop(self) -> None:
        thread, loop, stop = self._thread, self._loop, self._stop
        if thread is None:
            return
        if loop is not None and stop is not None:
            try:
                loop.call_soon_threadsafe(stop.set)
            except RuntimeError:
                pass  # the loop already ended on its own
        thread.join(5)
        self._thread = self._loop = self._stop = None
        self.hosts = []
        self._set("Off")

    def _set(self, status: str) -> None:
        self.status = status
        self.changed.emit()

    def _run(self, hosts, ready: threading.Event) -> None:
        loop = asyncio.new_event_loop()
        self._loop = loop
        try:
            loop.run_until_complete(self._serve(hosts, ready))
        except Exception as e:
            logger.error(f"Phone link stopped: {e}")
            self.hosts = []
            self._set(f"Couldn't start: {e}")
        finally:
            ready.set()
            loop.close()

    async def _serve(self, hosts, ready: threading.Event) -> None:
        from link_server import PhoneLinkServer
        from net import tailscale_dns_name, tailscale_ipv4
        from store import DeviceStore, Settings

        self._stop = asyncio.Event()
        settings = Settings.load()
        if hosts is not None:  # tests
            settings.allow_loopback = True
            settings.port = 0
        address = hosts or [h for h in [tailscale_ipv4()] if h]
        ready.set()
        while not address:
            self._set("Waiting for Tailscale. Open Tailscale on this laptop and make sure it says Connected.")
            try:
                await asyncio.wait_for(self._stop.wait(), 10)
                return
            except asyncio.TimeoutError:
                address = [h for h in [tailscale_ipv4()] if h]
        server = PhoneLinkServer(_phone_engine(self.engine, self.transforms_changed.emit), store=DeviceStore(), settings=settings,
                                 log=lambda line: logger.info(str(line).strip()), history_writer=self._keep)
        try:
            bound = await server.start(address)
        except OSError as e:
            logger.warning(f"Phone link can't listen on {address}: {e}")
            self._set("Couldn't start: is the separate Phone Link window open? Close it, then switch this off and on.")
            return
        self.port = bound[0][1]
        self.hosts = list(address) if hosts else [*address, *[n for n in [tailscale_dns_name()] if n]]
        self._set("On. Your phone can reach this laptop over Tailscale.")
        try:
            await self._stop.wait()
        finally:
            await server.close()

    def _keep(self, device_name: str, target_app: str, result: Dict) -> None:
        import phone_history

        row_id = phone_history.add(device_name, target_app, result)
        phone_history.save_audio(row_id, result.get("pcm", b""), self.engine.config.keep_recent_recordings)
        self.engine.history_added.emit({})  # the Phone tab redraws

    # --- pairing ---------------------------------------------------------------------------------------------

    def new_pairing_code(self):
        """(device id, "WPL1:..." code). The key is in the code: show it, never log it."""
        from pairing import pairing_payload
        from store import DeviceStore, laptop_name

        device = DeviceStore().create_pending()
        return device.device_id, pairing_payload(device, self.hosts, self.port, laptop_name())

    def paired_phones(self):
        from store import DeviceStore

        return [d for d in DeviceStore().all() if d.paired]

    def forget(self, device_id: str) -> None:
        from store import DeviceStore

        DeviceStore().forget(device_id)
        self.changed.emit()
