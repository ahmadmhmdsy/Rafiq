"""Server-internal records that are not part of the public contract (never sent to clients)."""

from __future__ import annotations

from pydantic import BaseModel

from rafiq.contracts.models import Device


class TaskRuntime(BaseModel):
    id: str
    agent: str
    repo: str | None
    branch: str | None
    worktree_path: str | None
    acp_session_id: str | None
    base_commit: str | None = None


class ApprovalOption(BaseModel):
    option_id: str
    kind: str
    name: str | None = None


class PairingCode(BaseModel):
    code_hash: str
    created_at: str
    expires_at: str
    used_at: str | None
    failed_attempts: int


class DeviceAuth(BaseModel):
    """A device as seen by the auth layer (includes revocation)."""

    id: str
    revoked_at: str | None
    last_seen_at: str | None
    device: Device
