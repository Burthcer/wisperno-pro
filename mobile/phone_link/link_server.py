"""
The Phone Link server: answers only paired phones, only through Tailscale.

One dictation = one short connection. The phone connects the moment you tap the
mic (the handshake happens while you're already talking), streams audio as you
speak, and gets the text back as soon as you stop. Nothing is left listening on
your home Wi-Fi or the internet: the socket is bound to the Tailscale address.
"""

import asyncio
import json
import time
from concurrent.futures import ThreadPoolExecutor
from functools import partial
from typing import List, Optional

from link_crypto import (
    PROTOCOL_VERSION, T_AUDIO, T_JSON, LinkError, Session, b64d, b64e, decode_handshake, derive_keys,
    encode_handshake, new_nonce, read_frame, with_length,
)
from net import is_tailscale_ip
from store import DeviceStore, Settings, laptop_name

MAX_AUDIO_BYTES = 16000 * 2 * 60 * 10     # 10 minutes of 16 kHz 16-bit mono
HANDSHAKE_TIMEOUT = 8.0
IDLE_TIMEOUT = 120.0
MAX_TEXT_CHARS = 20000                    # a rewrite request
TRANSFORM_OPS = ("transforms", "transform_save", "transform_delete", "rewrite")


class PhoneLinkServer:
    def __init__(self, engine, store: Optional[DeviceStore] = None, settings: Optional[Settings] = None,
                 log=print, history_writer=None):
        self.engine = engine
        self.store = store or DeviceStore()
        self.settings = settings or Settings.load()
        self.log = log
        self.history_writer = history_writer
        self._pool = ThreadPoolExecutor(max_workers=1, thread_name_prefix="phone-link-engine")
        self._servers: List[asyncio.base_events.Server] = []
        self.dictations = 0

    # --- start/stop ------------------------------------------------------------------------------------------

    async def start(self, hosts: List[str], port: Optional[int] = None) -> List[tuple]:
        port = port if port is not None else self.settings.port
        bound = []
        for host in hosts:
            server = await asyncio.start_server(self._handle, host=host, port=port)
            self._servers.append(server)
            bound.extend(s.getsockname()[:2] for s in server.sockets)
        loop = asyncio.get_running_loop()
        loop.run_in_executor(self._pool, self._preload)
        if self.settings.unload_after_minutes > 0:
            asyncio.ensure_future(self._idle_unloader())
        return bound

    async def close(self) -> None:
        for s in self._servers:
            s.close()
            await s.wait_closed()
        self._pool.shutdown(wait=False, cancel_futures=True)

    def _preload(self) -> None:
        try:
            t0 = time.perf_counter()
            self.engine.load()
            self.log(f"  Speech engine ready ({(time.perf_counter() - t0):.1f} s).")
        except Exception as e:
            self.log(f"  Speech engine failed to load: {e}")

    async def _idle_unloader(self) -> None:
        while True:
            await asyncio.sleep(30)
            idle = time.time() - self.engine.last_used
            if self.engine.ready and idle > self.settings.unload_after_minutes * 60:
                await asyncio.get_running_loop().run_in_executor(self._pool, self.engine.unload)
                self.log("  Freed graphics memory after a quiet spell. The next dictation reloads it.")

    def _peer_allowed(self, ip: str) -> bool:
        if is_tailscale_ip(ip):
            return True
        return self.settings.allow_loopback and ip in ("127.0.0.1", "::1", "::ffff:127.0.0.1")

    # --- one connection --------------------------------------------------------------------------------------

    async def _handle(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        peer = (writer.get_extra_info("peername") or ("?",))[0]
        try:
            if not self._peer_allowed(peer):
                return
            session, device = await self._handshake(reader, writer)
            await self._serve(session, device, reader, writer)
        except (LinkError, asyncio.TimeoutError, asyncio.IncompleteReadError, ConnectionError) as e:
            if not isinstance(e, asyncio.IncompleteReadError):
                self.log(f"  Closed a connection from {peer}: {e or type(e).__name__}")
        except Exception as e:
            self.log(f"  Unexpected error with {peer}: {e}")
        finally:
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass

    async def _handshake(self, reader, writer):
        hello = decode_handshake(await read_frame(reader, HANDSHAKE_TIMEOUT))
        if hello.get("op") != "hello" or hello.get("v") != PROTOCOL_VERSION:
            raise LinkError("not a Phone Link hello")
        device = self.store.get_usable(str(hello.get("d", "")))
        if device is None:
            await asyncio.sleep(1.0)  # an unknown phone learns nothing, slowly
            raise LinkError("unknown or expired phone")
        client_nonce = b64d(str(hello.get("cn", "")))
        server_nonce = new_nonce()
        writer.write(with_length(encode_handshake({"v": PROTOCOL_VERSION, "op": "challenge", "sn": b64e(server_nonce)})))
        await writer.drain()
        c2s, s2c = derive_keys(device.key_bytes(), client_nonce, server_nonce)
        session = Session(c2s, s2c, is_server=True)
        ftype, payload = session.open(await read_frame(reader, HANDSHAKE_TIMEOUT))
        auth = json.loads(payload) if ftype == T_JSON else {}
        if auth.get("op") != "auth":
            raise LinkError("bad auth")
        first_time = not device.paired
        self.store.mark_seen(device.device_id, str(auth.get("name", "")) or None)
        if first_time:
            self.log(f"  New phone paired: {auth.get('name') or 'Phone'}.")
        welcome = {"op": "ok", "v": PROTOCOL_VERSION, "laptop": laptop_name(), "engine": self.engine.status(),
                   "ai": self.settings.ai_polish != "never"}
        rev = getattr(self.engine, "transforms_rev", None)  # optional: older phones ignore it
        if rev is not None:
            welcome["transforms_rev"] = rev()
        writer.write(with_length(session.seal_json(welcome)))
        await writer.drain()
        device.name = str(auth.get("name", "")) or device.name
        return session, device

    def _transform_op(self, op: str, msg: dict) -> dict:
        """List, add, edit or delete transforms, or run one over text already typed. Runs on the engine thread."""
        try:
            if op == "rewrite":
                text = str(msg.get("text", ""))
                if not text.strip() or len(text) > MAX_TEXT_CHARS:
                    raise ValueError("Select some text first." if not text.strip() else "That's too much text at once.")
                self.engine.refresh_pc_data()
                return {"op": "result", "text": self.engine.rewrite(text, str(msg.get("transform", "")))}
            if op == "transform_save":
                self.engine.save_transform(msg)
            elif op == "transform_delete":
                self.engine.delete_transform(str(msg.get("id", "")))
            return {"op": "transforms", "rev": self.engine.transforms_rev(), "items": self.engine.transforms()}
        except Exception as e:
            return {"op": "error", "message": str(e)[:200]}

    async def _serve(self, session: Session, device, reader, writer) -> None:
        loop = asyncio.get_running_loop()
        audio = bytearray()
        job: Optional[dict] = None
        while True:
            ftype, payload = session.open(await read_frame(reader, IDLE_TIMEOUT))
            if ftype == T_AUDIO:
                if job is None:
                    raise LinkError("audio before start")
                if len(audio) + len(payload) > MAX_AUDIO_BYTES:
                    raise LinkError("dictation too long")
                audio.extend(payload)
                continue
            msg = json.loads(payload)
            op = msg.get("op")
            if op == "ping":
                writer.write(with_length(session.seal_json({"op": "pong", "engine": self.engine.status()})))
            elif op == "start":
                audio.clear()
                job = {"id": str(msg.get("id", ""))[:64], "mode": msg.get("mode", "clean"),
                       "style": msg.get("style", "default"), "keep_on_pc": bool(msg.get("keep_on_pc", False)),
                       "app": str(msg.get("app", ""))[:120], "careful": bool(msg.get("careful", False)), "transform": str(msg.get("transform", ""))[:80],
                       "profanity": str(msg.get("profanity", ""))[:10], "t0": time.perf_counter()}
                if not self.engine.ready:
                    writer.write(with_length(session.seal_json({"op": "status", "engine": self.engine.status()})))
                loop.run_in_executor(self._pool, self.engine.prepare, job["mode"])  # load while you talk
            elif op == "cancel":
                audio.clear()
                job = None
            elif op == "end":
                if job is None:
                    raise LinkError("end before start")
                pcm = bytes(audio)
                audio.clear()
                current, job = job, None
                try:
                    await loop.run_in_executor(self._pool, self.engine.refresh_pc_data)
                    extra = {k: current[k] for k in ("careful", "transform", "profanity") if current[k]}
                    result = await loop.run_in_executor(
                        self._pool, partial(self.engine.process, pcm, current["mode"], current["style"], **extra))
                except Exception as e:
                    writer.write(with_length(session.seal_json({"op": "error", "id": current["id"], "message": str(e)[:200]})))
                    await writer.drain()
                    continue
                result.update({"op": "result", "id": current["id"],
                               "server_ms": round((time.perf_counter() - current["t0"]) * 1000)})
                writer.write(with_length(session.seal_json(result)))
                self.dictations += 1
                how = result["cleanup"]
                if current["mode"] == "polish" and how == "rules":
                    how = "rules: no room on the graphics card for AI polish"
                self.log(f"  Phone dictation: {result['seconds']:.1f} s of speech, text ready {result['total_ms']} ms "
                         f"after you stopped ({how}).")
                if current["keep_on_pc"] and result.get("text") and self.history_writer:
                    try:
                        self.history_writer(device.name, current["app"], {**result, "pcm": pcm})
                    except Exception as e:
                        self.log(f"  Couldn't keep a copy on the laptop: {e}")
            elif op in TRANSFORM_OPS:
                reply = await loop.run_in_executor(self._pool, self._transform_op, op, msg)
                writer.write(with_length(session.seal_json(reply)))
            elif op == "bye":
                return
            else:
                raise LinkError(f"unknown op {op!r}")
            await writer.drain()
