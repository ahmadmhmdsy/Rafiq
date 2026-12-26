"""Pairing: one-time codes become device tokens."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import timedelta
from urllib.parse import quote

import structlog

from rafiq.auth.ratelimit import FailureLimiter
from rafiq.auth.secrets import hashes_equal, new_device_token, new_pairing_code, normalize_code, sha256_hex
from rafiq.contracts.models import PairRequest, PairResponse
from rafiq.db import Database, DeviceRepo
from rafiq.errors import ApiError
from rafiq.ids import now_iso

CODE_TTL = timedelta(minutes=10)
EMULATOR_URL = "http://10.0.2.2:8787"
USED = "This pairing code was already used. Run `rafiqsham pair` again."

log = structlog.get_logger("rafiq.auth")


@dataclass(frozen=True)
class IssuedCode:
    code: str
    link: str
    expires_at: str


def pairing_link(base_url: str, code: str, server_id: str) -> str:
    return f"rafiq://pair?v=1&u={quote(base_url.rstrip('/'), safe='')}&c={code}&s={server_id}"


class PairingService:
    def __init__(self, db: Database, server_id: str, server_name: str,
                 limiter: FailureLimiter | None = None) -> None:
        self.db = db
        self.server_id = server_id
        self.server_name = server_name
        self.limiter = limiter or FailureLimiter()

    async def issue_code(self, base_url: str) -> IssuedCode:
        code = new_pairing_code()
        async with self.db.session() as s:
            stored = await DeviceRepo(s).add_pairing_code(sha256_hex(code), CODE_TTL)
        log.info("pairing_code_issued", expires_at=stored.expires_at)
        return IssuedCode(code=code, link=pairing_link(base_url, code, self.server_id),
                          expires_at=stored.expires_at)

    async def pair(self, req: PairRequest, client_ip: str) -> PairResponse:
        if self.limiter.blocked(client_ip):
            log.warning("pair_rate_limited", client_ip=client_ip)
            raise ApiError(429, "rate_limited", "Too many wrong pairing codes. Wait a minute and try again.")
        name = req.device_name.strip()[:100]
        if not name:
            log.warning("pair_failed", reason="invalid", client_ip=client_ip)
            raise ApiError(422, "invalid", "device_name: must not be empty")

        code_hash = sha256_hex(normalize_code(req.code))
        token = new_device_token()
        async with self.db.session() as s:
            repo = DeviceRepo(s)
            stored = await repo.get_pairing_code(code_hash)
            failure: ApiError | None = None
            if stored is None or not hashes_equal(stored.code_hash, code_hash):
                failure = ApiError(400, "invalid", "Unknown pairing code.")
            elif stored.used_at is not None:
                failure = ApiError(409, "conflict", USED)
            elif stored.expires_at <= now_iso():
                failure = ApiError(410, "expired", "This pairing code expired. Run `rafiqsham pair` again.")
            elif not await repo.mark_pairing_code_used(code_hash):
                failure = ApiError(409, "conflict", USED)
            if failure is not None:
                if stored is not None:
                    await repo.record_pairing_failure(code_hash)
            else:
                device = await repo.create(name, req.platform.strip()[:30] or "android", sha256_hex(token))
        if failure is not None:
            self.limiter.fail(client_ip)
            log.warning("pair_failed", reason=failure.code, client_ip=client_ip)
            raise failure
        log.info("device_paired", device_id=device.id, platform=device.platform, client_ip=client_ip)
        return PairResponse(device_id=device.id, token=token, server_id=self.server_id,
                            server_name=self.server_name)
