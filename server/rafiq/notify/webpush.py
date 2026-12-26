"""NtfyNotifier: an encrypted Web Push (RFC 8291) with ids only to every device in mode ntfy.

The endpoint is the device's UnifiedPush endpoint (an ntfy topic URL). 404/410 means the endpoint
is gone: it is cleared and a server.notice tells the owner to open the app. 5xx is retried twice.
"""

from __future__ import annotations

import asyncio
import json
from collections.abc import Callable
from typing import Any
from urllib.parse import urlsplit

import structlog

from rafiq.contracts.models import Event
from rafiq.db import Database, DeviceRepo
from rafiq.events import EventLog
from rafiq.notify.base import push_payload, wants
from rafiq.notify.vapid import VapidKeys

log = structlog.get_logger("rafiq.notify.webpush")

RETRIES = 2
BACKOFF = (0.5, 2.0)
TTL = 24 * 3600
TIMEOUT = 15.0

# send(subscription_info, data, keys, claims) -> HTTP status code (raises on network errors)
Sender = Callable[[dict[str, Any], str, VapidKeys, dict[str, str]], int]


class PushGone(RuntimeError):
    """The endpoint answered 404/410: expected, so no traceback is logged."""


class PushFailed(RuntimeError):
    """Final push failure; the message includes only the status/error type, never endpoint or keys."""


def _host(endpoint: str) -> str:
    """Only the endpoint's host may be logged; never its path, query, userinfo or keys."""
    try:
        return urlsplit(endpoint).hostname or "unknown"
    except ValueError:
        return "unknown"


def pywebpush_send(subscription: dict[str, Any], data: str, keys: VapidKeys, claims: dict[str, str]) -> int:
    from pywebpush import WebPushException, webpush

    try:
        resp = webpush(
            subscription,
            data=data,
            vapid_private_key=keys.vapid,
            vapid_claims=dict(claims),
            ttl=TTL,
            timeout=TIMEOUT,
            headers={"Urgency": "high"},
        )
    except WebPushException as exc:
        if exc.response is not None:
            return int(exc.response.status_code)
        raise
    return int(getattr(resp, "status_code", 201))


class NtfyNotifier:
    name = "ntfy"

    def __init__(
        self,
        db: Database,
        events: EventLog,
        keys: Callable[[], VapidKeys],
        contact: str,
        send: Sender | None = None,
        backoff: tuple[float, ...] = BACKOFF,
    ) -> None:
        self.db = db
        self.events = events
        self._keys = keys
        self.claims = {"sub": contact}
        self.send: Sender = send or pywebpush_send
        self.backoff = backoff

    async def notify(self, event: Event) -> None:
        if not wants(event):
            return
        async with self.db.session() as s:
            targets = await DeviceRepo(s).ntfy_targets()
        if not targets:
            return
        data = push_payload(event).model_dump_json()
        for device_id, device_name, reg in targets:
            await self._send(device_id, device_name, reg, data, kind=event.kind, seq=event.seq)

    async def _send(
        self, device_id: str, device_name: str, reg: Any, data: str, *, kind: str, seq: int
    ) -> None:
        subscription = {"endpoint": reg.endpoint, "keys": {"p256dh": reg.p256dh, "auth": reg.auth}}
        host = _host(reg.endpoint)
        status = 0
        last_error: str | None = None
        for attempt in range(RETRIES + 1):
            try:
                status = await asyncio.to_thread(self.send, subscription, data, self._keys(), self.claims)
            except Exception as exc:  # noqa: BLE001 - network error: retry like a 5xx
                status, last_error = 0, type(exc).__name__
            else:
                last_error = None
            if 200 <= status < 300:
                log.info(
                    "notify_sent",
                    device_id=device_id,
                    kind=kind,
                    seq=seq,
                    status=status,
                    host=host,
                    attempt=attempt + 1,
                )
                return
            if status in (404, 410):
                log.warning(
                    "notify_failed",
                    device_id=device_id,
                    status=status,
                    error=PushGone.__name__,
                    host=host,
                )
                await self._gone(device_id, device_name, host=host)
                return
            if (status == 0 or status >= 500) and attempt < RETRIES:
                await asyncio.sleep(self.backoff[min(attempt, len(self.backoff) - 1)])
                continue
            break
        failure = PushFailed(
            f"web push failed: status={status or 'network'} error={last_error or PushFailed.__name__}"
        )
        try:
            raise failure from None
        except PushFailed:
            log.exception(
                "notify_failed",
                device_id=device_id,
                status=status,
                error=last_error or PushFailed.__name__,
                host=host,
            )

    async def _gone(self, device_id: str, device_name: str, host: str = "unknown") -> None:
        async with self.db.session() as s:
            await DeviceRepo(s).clear_push(device_id)
            await self.events.append(
                "server.notice",
                {
                    "level": "warn",
                    "text": f"Push for {device_name} stopped working. "
                    "Open RafiqSham on it to turn notifications on again.",
                },
                session=s,
            )
        log.info("push_endpoint_gone", device_id=device_id, host=host)


def probe_payload() -> str:
    return json.dumps({"v": 1, "seq": 0, "kind": "server.notice"})
