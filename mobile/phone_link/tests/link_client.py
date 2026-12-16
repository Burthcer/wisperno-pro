"""A minimal Python Phone Link client, for tests and for trying the laptop side without a phone."""

import asyncio
import json
import os
import socket
import struct
from typing import Optional

from link_crypto import (
    PROTOCOL_VERSION, T_AUDIO, T_JSON, Session, b64d, b64e, decode_handshake, derive_keys, encode_handshake,
    read_frame, with_length,
)


class LinkClient:
    def __init__(self, host: str, port: int, device_id: str, key: bytes, name: str = "Test phone"):
        self.host, self.port, self.device_id, self.key, self.name = host, port, device_id, key, name
        self.reader = self.writer = self.session = None
        self.welcome: Optional[dict] = None

    async def connect(self) -> dict:
        self.reader, self.writer = await asyncio.open_connection(self.host, self.port)
        cn = os.urandom(16)
        self.writer.write(with_length(encode_handshake({"v": PROTOCOL_VERSION, "op": "hello", "d": self.device_id, "cn": b64e(cn)})))
        await self.writer.drain()
        challenge = decode_handshake(await read_frame(self.reader, 5))
        c2s, s2c = derive_keys(self.key, cn, b64d(challenge["sn"]))
        self.session = Session(c2s, s2c, is_server=False)
        await self.send({"op": "auth", "name": self.name})
        self.welcome = await self.recv()
        return self.welcome

    async def send(self, obj: dict) -> None:
        self.writer.write(with_length(self.session.seal_json(obj)))
        await self.writer.drain()

    async def send_audio(self, pcm: bytes) -> None:
        self.writer.write(with_length(self.session.seal(T_AUDIO, pcm)))
        await self.writer.drain()

    async def recv(self, timeout: float = 30) -> dict:
        ftype, payload = self.session.open(await read_frame(self.reader, timeout))
        assert ftype == T_JSON
        return json.loads(payload)

    async def dictate(self, pcm: bytes, mode: str = "clean", style: str = "default", keep_on_pc: bool = False,
                      chunk: int = 6400, transform: str = "") -> dict:
        await self.send({"op": "start", "id": "t1", "mode": mode, "style": style, "keep_on_pc": keep_on_pc, "app": "test.app",
                         **({"transform": transform} if transform else {})})
        for i in range(0, len(pcm), chunk):
            await self.send_audio(pcm[i:i + chunk])
        await self.send({"op": "end"})
        while True:
            msg = await self.recv()
            if msg["op"] in ("result", "error"):
                return msg

    async def ask(self, obj: dict) -> dict:
        await self.send(obj)
        return await self.recv()

    async def close(self) -> None:
        if self.writer:
            self.writer.close()
            try:
                await self.writer.wait_closed()
            except Exception:
                pass
