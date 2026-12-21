"""FastAPI dependency: Bearer device token -> Device."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import structlog
from fastapi import Request
from starlette.requests import HTTPConnection

from rafiq.auth.secrets import TOKEN_PREFIX, sha256_hex
from rafiq.contracts.models import Device
from rafiq.db import Database, DeviceRepo
from rafiq.errors import unauthorized
from rafiq.ids import parse_iso

log = structlog.get_logger("rafiq.auth")

TOUCH_EVERY = timedelta(minutes=1)


def bearer_token(request: HTTPConnection) -> str | None:
    header = request.headers.get("authorization", "")
    scheme, _, value = header.partition(" ")
    value = value.strip()
    if scheme.lower() != "bearer" or not value.startswith(TOKEN_PREFIX):
        return None
    return value


async def device_for_token(db: Database, token: str | None) -> Device | None:
    if not token:
        log.warning("auth_failed", reason="missing_token")
        return None
    async with db.session() as s:
        repo = DeviceRepo(s)
        auth = await repo.auth_by_token_hash(sha256_hex(token))
        if auth is None:
            log.warning("auth_failed", reason="unknown_token")
            return None
        if auth.revoked_at is not None:
            log.warning("auth_failed", reason="revoked", device_id=auth.id)
            return None
        now = datetime.now(UTC)
        if auth.last_seen_at is None or now - parse_iso(auth.last_seen_at) >= TOUCH_EVERY:
            return auth.device.model_copy(update={"last_seen_at": await repo.touch(auth.id)})
        return auth.device


async def current_device(request: Request) -> Device:
    device = await device_for_token(request.app.state.db, bearer_token(request))
    if device is None:
        raise unauthorized()
    return device
