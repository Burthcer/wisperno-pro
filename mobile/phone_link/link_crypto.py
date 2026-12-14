"""
Wisperno Phone Link - the wire protocol (version 1).

Everything the phone and the laptop say to each other after the first
"hello" is encrypted and authenticated with keys that only the paired phone
and this laptop know. Tailscale already encrypts the network path; this is a
second, independent lock, so even a device that somehow reached the port
could not send audio or read text without the pairing key.

Framing (TCP):  [4-byte big-endian length][frame]
  frame = [1-byte type][8-byte big-endian counter][AES-256-GCM ciphertext+tag]
  Type 0 is the plaintext handshake (JSON, counter 0, no encryption).

Handshake:
  phone  -> laptop  type 0  {"v":1, "op":"hello", "d":<device id>, "cn":<16 random bytes, b64>}
  laptop -> phone   type 0  {"v":1, "op":"challenge", "sn":<16 random bytes, b64>}
  both derive  HKDF-SHA256(ikm=pairing key, salt=cn||sn, info=INFO) -> 64 bytes
               first 32 = phone->laptop key, last 32 = laptop->phone key
  phone  -> laptop  JSON {"op":"auth", ...}   (proves the phone holds the key)
  laptop -> phone   JSON {"op":"ok", ...}     (proves the laptop holds the key)

The laptop's fresh random sn makes every session's keys new, so a recorded
session can never be replayed. Counters must go up by exactly one per frame
in each direction; anything else (reordering, replay, a dropped frame) closes
the connection. The nonce is a 4-byte direction tag plus the 8-byte counter,
and the type byte and counter are bound in as associated data.

The Android app implements the same thing in LinkCrypto.kt; tests/ runs the
two against each other.
"""

import base64
import json
import os
import struct
from typing import Optional, Tuple

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

PROTOCOL_VERSION = 1
INFO = b"wisperno-phone-link v1"
MAX_FRAME = 4 * 1024 * 1024          # 4 MB: a 2-minute audio chunk is far smaller

T_HANDSHAKE = 0
T_JSON = 1
T_AUDIO = 2

_DIR_C2S = b"C2S\x00"
_DIR_S2C = b"S2C\x00"


class LinkError(Exception):
    """Anything wrong on the wire. The connection is always closed after one."""


def b64e(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode("ascii").rstrip("=")


def b64d(text: str) -> bytes:
    text = text.strip()
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def derive_keys(pairing_key: bytes, client_nonce: bytes, server_nonce: bytes) -> Tuple[bytes, bytes]:
    if len(pairing_key) != 32 or len(client_nonce) != 16 or len(server_nonce) != 16:
        raise LinkError("bad key material")
    okm = HKDF(algorithm=hashes.SHA256(), length=64, salt=client_nonce + server_nonce, info=INFO).derive(pairing_key)
    return okm[:32], okm[32:]


class Session:
    """Encrypts what this side sends and decrypts what it receives, with strict counters."""

    def __init__(self, c2s_key: bytes, s2c_key: bytes, is_server: bool):
        if is_server:
            self._send, self._send_dir = AESGCM(s2c_key), _DIR_S2C
            self._recv, self._recv_dir = AESGCM(c2s_key), _DIR_C2S
        else:
            self._send, self._send_dir = AESGCM(c2s_key), _DIR_C2S
            self._recv, self._recv_dir = AESGCM(s2c_key), _DIR_S2C
        self._send_ctr = 0
        self._recv_ctr = 0

    def seal(self, frame_type: int, payload: bytes) -> bytes:
        if frame_type not in (T_JSON, T_AUDIO):
            raise LinkError("bad frame type")
        ctr = self._send_ctr
        self._send_ctr += 1
        header = struct.pack(">BQ", frame_type, ctr)
        nonce = self._send_dir + struct.pack(">Q", ctr)
        return header + self._send.encrypt(nonce, payload, header)

    def seal_json(self, obj: dict) -> bytes:
        return self.seal(T_JSON, json.dumps(obj, separators=(",", ":")).encode("utf-8"))

    def open(self, frame: bytes) -> Tuple[int, bytes]:
        if len(frame) < 9 + 16:
            raise LinkError("frame too short")
        frame_type, ctr = struct.unpack(">BQ", frame[:9])
        if frame_type not in (T_JSON, T_AUDIO):
            raise LinkError("bad frame type")
        if ctr != self._recv_ctr:
            raise LinkError("out-of-order or replayed frame")
        nonce = self._recv_dir + struct.pack(">Q", ctr)
        try:
            payload = self._recv.decrypt(nonce, frame[9:], frame[:9])
        except Exception:
            raise LinkError("frame failed authentication")
        self._recv_ctr += 1
        return frame_type, payload


def encode_handshake(obj: dict) -> bytes:
    return struct.pack(">BQ", T_HANDSHAKE, 0) + json.dumps(obj, separators=(",", ":")).encode("utf-8")


def decode_handshake(frame: bytes) -> dict:
    if len(frame) < 9 or frame[0] != T_HANDSHAKE:
        raise LinkError("expected a handshake frame")
    try:
        obj = json.loads(frame[9:].decode("utf-8"))
    except Exception:
        raise LinkError("bad handshake")
    if not isinstance(obj, dict):
        raise LinkError("bad handshake")
    return obj


def with_length(frame: bytes) -> bytes:
    return struct.pack(">I", len(frame)) + frame


async def read_frame(reader, timeout: Optional[float] = None) -> bytes:
    import asyncio

    async def _read() -> bytes:
        header = await reader.readexactly(4)
        (length,) = struct.unpack(">I", header)
        if length == 0 or length > MAX_FRAME:
            raise LinkError("bad frame length")
        return await reader.readexactly(length)

    if timeout is None:
        return await _read()
    return await asyncio.wait_for(_read(), timeout)


def new_nonce() -> bytes:
    return os.urandom(16)
