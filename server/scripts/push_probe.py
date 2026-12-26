"""Send one encrypted Web Push to an endpoint, to check the ntfy path before relying on it.

Usage (in server/):
    uv run python scripts/push_probe.py --new-topic
    uv run python scripts/push_probe.py --endpoint https://ntfy.sh/<topic> [--p256dh KEY --auth SECRET]

Without --p256dh/--auth a throwaway phone key pair is made: the push is still encrypted
exactly as RafiqSham sends it, so the ntfy app shows that a message arrived but cannot read it.
That is enough to prove the endpoint, VAPID and encryption are accepted. The VAPID key is
the server's own (<data_dir>/vapid_private.pem, created if missing); it is never printed.
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import secrets
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from cryptography.hazmat.primitives import serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import ec  # noqa: E402

from rafiq.config import get_settings  # noqa: E402
from rafiq.notify.vapid import ensure_vapid  # noqa: E402
from rafiq.notify.webpush import pywebpush_send  # noqa: E402


def _b64(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()


def throwaway_keys() -> tuple[str, str]:
    priv = ec.generate_private_key(ec.SECP256R1())
    pub = priv.public_key().public_bytes(
        serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint
    )
    return _b64(pub), _b64(os.urandom(16))


def main(argv: list[str] | None = None, send=pywebpush_send) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--endpoint", help="the push endpoint, e.g. https://ntfy.sh/<topic>")
    p.add_argument("--p256dh", help="the phone's public key (base64url)")
    p.add_argument("--auth", help="the phone's auth secret (base64url)")
    p.add_argument("--new-topic", action="store_true", help="print a fresh random ntfy topic URL and exit")
    args = p.parse_args(argv)

    if args.new_topic:
        print(f"https://ntfy.sh/rafiq-probe-{secrets.token_hex(8)}")
        return 0
    if not args.endpoint or not args.endpoint.startswith("https://"):
        p.error("--endpoint must be an https:// URL")
    if bool(args.p256dh) != bool(args.auth):
        p.error("give both --p256dh and --auth, or neither")
    p256dh, auth = (args.p256dh, args.auth) if args.p256dh else throwaway_keys()

    settings = get_settings()
    keys = ensure_vapid(settings.data_dir)
    payload = json.dumps({"v": 1, "seq": 0, "kind": "server.notice"})
    sub = {"endpoint": args.endpoint, "keys": {"p256dh": p256dh, "auth": auth}}
    start = time.monotonic()
    try:
        status = send(sub, payload, keys, {"sub": settings.push_contact})
    except Exception as exc:  # noqa: BLE001
        print(f"FAILED: {type(exc).__name__}: {exc}")
        return 1
    ms = int((time.monotonic() - start) * 1000)
    ok = 200 <= status < 300
    print(f"{'OK' if ok else 'FAILED'}: HTTP {status} in {ms} ms")
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
