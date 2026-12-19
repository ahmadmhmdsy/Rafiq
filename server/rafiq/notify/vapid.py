"""The server's VAPID key pair, created on first start in <data_dir>/vapid_private.pem.

The private key never leaves that file: it is not logged, returned or put in an event.
"""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path

from cryptography.hazmat.primitives import serialization
from py_vapid import Vapid02
from py_vapid.utils import b64urlencode

FILE_NAME = "vapid_private.pem"


@dataclass(frozen=True)
class VapidKeys:
    vapid: Vapid02
    public_key: str  # base64url uncompressed P-256 point: the applicationServerKey

    def __repr__(self) -> str:  # never show the private key
        return f"VapidKeys(public_key={self.public_key!r})"


def _public(v: Vapid02) -> str:
    raw = v.public_key.public_bytes(serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint)
    return b64urlencode(raw)


def ensure_vapid(data_dir: Path) -> VapidKeys:
    path = data_dir / FILE_NAME
    if path.exists():
        v = Vapid02.from_file(str(path))
    else:
        data_dir.mkdir(parents=True, exist_ok=True)
        v = Vapid02()
        v.generate_keys()
        pem = v.private_pem()
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_BINARY", 0), 0o600)
        with os.fdopen(fd, "wb") as f:
            f.write(pem)
    return VapidKeys(v, _public(v))
