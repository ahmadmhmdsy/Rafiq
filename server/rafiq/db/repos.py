"""Repositories. Each takes an open AsyncSession (one unit of work) and returns contract models.

No repository has delete methods: tasks, approvals and events are never deleted in v1.
"""

from __future__ import annotations

import json
import re
from collections import defaultdict
from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from rafiq.contracts.models import (
    Approval,
    ApprovalKind,
    ApprovalState,
    ChatMessage,
    CostDay,
    Device,
    Event,
    Location,
    PushMode,
    PushRegistration,
    Task,
    TaskState,
)
from rafiq.db.orm import (
    ApprovalRow,
    ChatMessageRow,
    CostRow,
    DeviceRow,
    EventRow,
    PairingCodeRow,
    TaskRow,
)
from rafiq.db.records import ApprovalOption, DeviceAuth, PairingCode, TaskRuntime
from rafiq.ids import iso, new_id, now_iso

RAW_INPUT_MAX = 4000
RAW_INPUT_HEAD = 2900
RAW_INPUT_TAIL = 900
_CUT_LINE_START = re.compile(r"\[(?=\s*rafiq\s+cut\b)", re.IGNORECASE)


def cut_raw_input(text: str) -> str:
    """Fit `text` into RAW_INPUT_MAX, keeping both ends and saying how much is missing between them.

    The app looks for the cut line to warn the owner (HiddenInput.kt), so the agent's own text must
    never hold one: a copy is relabelled first, also when nothing is cut. N counts the characters
    left out after that relabelling.
    """
    text = _CUT_LINE_START.sub("[text from the agent: ", text)
    if len(text) <= RAW_INPUT_MAX:
        return text
    hidden = len(text) - RAW_INPUT_HEAD - RAW_INPUT_TAIL
    return f"{text[:RAW_INPUT_HEAD]}\n[Rafiq cut {hidden} characters here]\n{text[-RAW_INPUT_TAIL:]}"


class _Repo:
    def __init__(self, session: AsyncSession) -> None:
        self.s = session


# ---------------------------------------------------------------- devices and pairing codes


def _device(r: DeviceRow) -> Device:
    return Device(
        id=r.id,
        name=r.name,
        platform=r.platform,
        created_at=r.created_at,
        last_seen_at=r.last_seen_at,
        push_mode=PushMode(r.push_mode),
    )


class DeviceRepo(_Repo):
    async def create(self, name: str, platform: str, token_hash: str) -> Device:
        row = DeviceRow(
            id=new_id("dev"), name=name, platform=platform, token_hash=token_hash,
            created_at=now_iso(), push_mode=PushMode.NONE.value,
        )
        self.s.add(row)
        await self.s.flush()
        return _device(row)

    async def get(self, device_id: str) -> Device | None:
        row = await self.s.get(DeviceRow, device_id)
        return _device(row) if row and not row.revoked_at else None

    async def auth_by_token_hash(self, token_hash: str) -> DeviceAuth | None:
        row = (await self.s.execute(select(DeviceRow).where(DeviceRow.token_hash == token_hash))).scalar()
        if row is None:
            return None
        return DeviceAuth(id=row.id, revoked_at=row.revoked_at, last_seen_at=row.last_seen_at,
                          device=_device(row))

    async def list_active(self) -> list[Device]:
        rows = await self.s.scalars(
            select(DeviceRow).where(DeviceRow.revoked_at.is_(None)).order_by(DeviceRow.created_at)
        )
        return [_device(r) for r in rows]

    async def revoke(self, device_id: str) -> bool:
        res = await self.s.execute(
            update(DeviceRow)
            .where(DeviceRow.id == device_id, DeviceRow.revoked_at.is_(None))
            .values(revoked_at=now_iso())
        )
        return res.rowcount == 1

    async def touch(self, device_id: str) -> str:
        now = now_iso()
        await self.s.execute(update(DeviceRow).where(DeviceRow.id == device_id).values(last_seen_at=now))
        return now

    async def set_push(self, device_id: str, reg: PushRegistration) -> None:
        await self.s.execute(
            update(DeviceRow)
            .where(DeviceRow.id == device_id)
            .values(push_mode=reg.mode.value, push_endpoint=reg.endpoint, push_p256dh=reg.p256dh,
                    push_auth=reg.auth)
        )

    async def push_targets(self) -> list[PushRegistration]:
        rows = await self.s.scalars(
            select(DeviceRow).where(
                DeviceRow.revoked_at.is_(None), DeviceRow.push_mode != PushMode.NONE.value
            )
        )
        return [
            PushRegistration(mode=PushMode(r.push_mode), endpoint=r.push_endpoint, p256dh=r.push_p256dh,
                             auth=r.push_auth)
            for r in rows
        ]

    async def ntfy_targets(self) -> list[tuple[str, str, PushRegistration]]:
        """(device id, device name, registration) for every active device with a full ntfy setup."""
        rows = await self.s.scalars(
            select(DeviceRow).where(
                DeviceRow.revoked_at.is_(None), DeviceRow.push_mode == PushMode.NTFY.value,
                DeviceRow.push_endpoint.is_not(None),
            )
        )
        return [
            (r.id, r.name, PushRegistration(mode=PushMode.NTFY, endpoint=r.push_endpoint,
                                            p256dh=r.push_p256dh, auth=r.push_auth))
            for r in rows if r.push_p256dh and r.push_auth
        ]

    async def clear_push(self, device_id: str) -> None:
        await self.set_push(device_id, PushRegistration(mode=PushMode.NONE))

    # pairing codes (stored hashed)
    async def record_pairing_failure(self, code_hash: str) -> None:
        await self.s.execute(
            update(PairingCodeRow).where(PairingCodeRow.code_hash == code_hash)
            .values(failed_attempts=PairingCodeRow.failed_attempts + 1)
        )

    async def add_pairing_code(self, code_hash: str, ttl: timedelta) -> PairingCode:
        now = datetime.now(UTC)
        row = PairingCodeRow(code_hash=code_hash, created_at=iso(now), expires_at=iso(now + ttl),
                             failed_attempts=0)
        self.s.add(row)
        await self.s.flush()
        return _code(row)

    async def get_pairing_code(self, code_hash: str) -> PairingCode | None:
        row = await self.s.get(PairingCodeRow, code_hash)
        return _code(row) if row else None

    async def mark_pairing_code_used(self, code_hash: str) -> bool:
        res = await self.s.execute(
            update(PairingCodeRow)
            .where(PairingCodeRow.code_hash == code_hash, PairingCodeRow.used_at.is_(None))
            .values(used_at=now_iso())
        )
        return res.rowcount == 1


def _code(r: PairingCodeRow) -> PairingCode:
    return PairingCode(code_hash=r.code_hash, created_at=r.created_at, expires_at=r.expires_at,
                       used_at=r.used_at, failed_attempts=r.failed_attempts)


# ---------------------------------------------------------------- tasks

_TASK_UPDATABLE = {
    "title", "state", "repo", "branch", "worktree_path", "acp_session_id", "base_commit",
    "needs_you_reason", "summary", "cost_usd",
}


def _task(r: TaskRow) -> Task:
    return Task(
        id=r.id, title=r.title, state=TaskState(r.state), agent=r.agent, repo=r.repo, branch=r.branch,
        created_at=r.created_at, updated_at=r.updated_at, needs_you_reason=r.needs_you_reason,
        summary=r.summary, cost_usd=r.cost_usd,
    )


class TaskRepo(_Repo):
    async def create(
        self, title: str, agent: str, repo: str | None = None, state: TaskState = TaskState.WORKING,
        branch: str | None = None, worktree_path: str | None = None,
    ) -> Task:
        now = now_iso()
        row = TaskRow(id=new_id("tsk"), title=title, state=state.value, agent=agent, repo=repo, branch=branch,
                      worktree_path=worktree_path, cost_usd=0.0, created_at=now, updated_at=now)
        self.s.add(row)
        await self.s.flush()
        return _task(row)

    async def get(self, task_id: str) -> Task | None:
        row = await self.s.get(TaskRow, task_id)
        return _task(row) if row else None

    async def runtime(self, task_id: str) -> TaskRuntime | None:
        r = await self.s.get(TaskRow, task_id)
        if r is None:
            return None
        return TaskRuntime(id=r.id, agent=r.agent, repo=r.repo, branch=r.branch,
                           worktree_path=r.worktree_path, acp_session_id=r.acp_session_id,
                           base_commit=r.base_commit)

    async def list(self, state: TaskState | None = None, limit: int = 100) -> list[Task]:
        q = select(TaskRow).order_by(TaskRow.created_at.desc(), TaskRow.id.desc()).limit(limit)
        if state is not None:
            q = q.where(TaskRow.state == state.value)
        return [_task(r) for r in await self.s.scalars(q)]

    async def update(self, task_id: str, **fields: Any) -> Task:
        unknown = set(fields) - _TASK_UPDATABLE
        if unknown:
            raise ValueError(f"not updatable: {sorted(unknown)}")
        row = await self.s.get(TaskRow, task_id)
        if row is None:
            raise KeyError(task_id)
        for k, v in fields.items():
            setattr(row, k, v.value if isinstance(v, TaskState) else v)
        row.updated_at = now_iso()
        await self.s.flush()
        return _task(row)


# ---------------------------------------------------------------- approvals


def _approval(r: ApprovalRow) -> Approval:
    return Approval(
        id=r.id, task_id=r.task_id, agent=r.agent, title=r.title, kind=ApprovalKind(r.kind),
        raw_input=r.raw_input, locations=[Location(**x) for x in json.loads(r.locations_json)],
        state=ApprovalState(r.state), created_at=r.created_at, expires_at=r.expires_at,
        decided_at=r.decided_at, decided_by=r.decided_by,
    )


def _kind(value: str | None) -> ApprovalKind:
    try:
        return ApprovalKind(value or "other")
    except ValueError:
        return ApprovalKind.OTHER


class ApprovalRepo(_Repo):
    async def create(
        self, task_id: str, agent: str, title: str, options: list[ApprovalOption], expires_in: timedelta,
        kind: str | None = None, raw_input: str | None = None, locations: list[Location] | None = None,
        tool_call_id: str | None = None,
    ) -> Approval:
        now = datetime.now(UTC)
        row = ApprovalRow(
            id=new_id("apr"), task_id=task_id, agent=agent, tool_call_id=tool_call_id, title=title,
            kind=_kind(kind).value,
            raw_input=cut_raw_input(raw_input) if raw_input is not None else None,
            locations_json=json.dumps([loc.model_dump() for loc in (locations or [])], ensure_ascii=False),
            state=ApprovalState.PENDING.value,
            options_json=json.dumps([o.model_dump() for o in options], ensure_ascii=False),
            created_at=iso(now), expires_at=iso(now + expires_in),
        )
        self.s.add(row)
        await self.s.flush()
        return _approval(row)

    async def get(self, approval_id: str) -> Approval | None:
        row = await self.s.get(ApprovalRow, approval_id)
        return _approval(row) if row else None

    async def options(self, approval_id: str) -> list[ApprovalOption]:
        row = await self.s.get(ApprovalRow, approval_id)
        return [ApprovalOption(**o) for o in json.loads(row.options_json)] if row else []

    async def client_decision_id(self, approval_id: str) -> str | None:
        row = await self.s.get(ApprovalRow, approval_id)
        return row.client_decision_id if row else None

    async def list(self, state: ApprovalState | None = None, limit: int = 200) -> list[Approval]:
        q = select(ApprovalRow).order_by(ApprovalRow.created_at.desc(), ApprovalRow.id.desc()).limit(limit)
        if state is not None:
            q = q.where(ApprovalRow.state == state.value)
        return [_approval(r) for r in await self.s.scalars(q)]

    async def resolve(
        self, approval_id: str, state: ApprovalState, decided_by: str, client_decision_id: str | None = None,
    ) -> Approval | None:
        """Pending -> state, only if still pending. Returns None if it was already resolved."""
        res = await self.s.execute(
            update(ApprovalRow)
            .where(ApprovalRow.id == approval_id, ApprovalRow.state == ApprovalState.PENDING.value)
            .values(state=state.value, decided_at=now_iso(), decided_by=decided_by,
                    client_decision_id=client_decision_id)
        )
        if res.rowcount != 1:
            return None
        row = await self.s.get(ApprovalRow, approval_id)
        await self.s.refresh(row)
        return _approval(row)

    async def by_client_decision_id(self, client_decision_id: str) -> Approval | None:
        q = select(ApprovalRow).where(ApprovalRow.client_decision_id == client_decision_id)
        row = await self.s.scalar(q)
        return _approval(row) if row else None

    async def pending_for_task(self, task_id: str) -> list[Approval]:
        rows = await self.s.scalars(
            select(ApprovalRow).where(ApprovalRow.task_id == task_id,
                                      ApprovalRow.state == ApprovalState.PENDING.value)
        )
        return [_approval(r) for r in rows]

    async def due_for_expiry(self, now: str | None = None) -> list[Approval]:
        rows = await self.s.scalars(
            select(ApprovalRow).where(ApprovalRow.state == ApprovalState.PENDING.value,
                                      ApprovalRow.expires_at <= (now or now_iso()))
        )
        return [_approval(r) for r in rows]


# ---------------------------------------------------------------- chat


def _chat(r: ChatMessageRow) -> ChatMessage:
    return ChatMessage(id=r.id, role=r.role, text=r.text, created_at=r.created_at, task_id=r.task_id)


class ChatRepo(_Repo):
    async def add(
        self, role: str, text: str, task_id: str | None = None, message_id: str | None = None,
        client_msg_id: str | None = None,
    ) -> ChatMessage:
        row = ChatMessageRow(id=message_id or new_id("msg"), role=role, text=text, task_id=task_id,
                             created_at=now_iso(), client_msg_id=client_msg_id)
        self.s.add(row)
        await self.s.flush()
        return _chat(row)

    async def by_client_msg_id(self, client_msg_id: str) -> ChatMessage | None:
        row = await self.s.scalar(select(ChatMessageRow).where(ChatMessageRow.client_msg_id == client_msg_id))
        return _chat(row) if row is not None else None

    async def recent(self, limit: int = 20) -> list[ChatMessage]:
        """The last `limit` messages, oldest first (the coordinator's history)."""
        return list(reversed(await self.list(limit=limit)))

    async def list(self, before: str | None = None, limit: int = 50) -> list[ChatMessage]:
        """Newest first. `before` is a message id (exclusive)."""
        q = select(ChatMessageRow).order_by(ChatMessageRow.created_at.desc(), ChatMessageRow.id.desc())
        if before:
            pivot = await self.s.get(ChatMessageRow, before)
            if pivot is not None:
                q = q.where(
                    (ChatMessageRow.created_at < pivot.created_at)
                    | ((ChatMessageRow.created_at == pivot.created_at) & (ChatMessageRow.id < pivot.id))
                )
        return [_chat(r) for r in await self.s.scalars(q.limit(limit))]


# ---------------------------------------------------------------- events (append lives in EventLog)


def event_from_row(r: EventRow) -> Event:
    return Event(seq=r.seq, id=r.id, ts=r.ts, kind=r.kind, task_id=r.task_id, data=json.loads(r.data_json))


class EventRepo(_Repo):
    async def since(self, seq: int = 0, limit: int = 500) -> list[Event]:
        rows = await self.s.scalars(
            select(EventRow).where(EventRow.seq > seq).order_by(EventRow.seq).limit(limit)
        )
        return [event_from_row(r) for r in rows]

    async def for_task(self, task_id: str, since: int = 0, limit: int = 2000) -> list[Event]:
        rows = await self.s.scalars(
            select(EventRow).where(EventRow.task_id == task_id, EventRow.seq > since)
            .order_by(EventRow.seq).limit(limit)
        )
        return [event_from_row(r) for r in rows]

    async def last_seq(self) -> int:
        row = (await self.s.execute(select(EventRow.seq).order_by(EventRow.seq.desc()).limit(1))).scalar()
        return row or 0


# ---------------------------------------------------------------- costs


class CostRepo(_Repo):
    async def add(
        self, source: str, usd: float, model: str | None = None,
        input_tokens: int = 0, output_tokens: int = 0, task_id: str | None = None, ts: str | None = None,
        seconds: float = 0.0,
    ) -> None:
        self.s.add(CostRow(ts=ts or now_iso(), task_id=task_id, source=source, model=model,
                           input_tokens=input_tokens, output_tokens=output_tokens, usd=usd, seconds=seconds))
        if task_id and usd:
            await self.s.execute(
                update(TaskRow).where(TaskRow.id == task_id).values(cost_usd=TaskRow.cost_usd + usd)
            )
        await self.s.flush()

    async def days(self, days: int = 7, tz: str = "UTC") -> list[CostDay]:
        """Per local day (oldest first), with per-task totals; coordinator spend has no task."""
        from zoneinfo import ZoneInfo

        zone = ZoneInfo(tz)
        today = datetime.now(zone).date()
        first = today - timedelta(days=days - 1)
        start_utc = datetime(first.year, first.month, first.day, tzinfo=zone).astimezone(UTC)
        rows = await self.s.scalars(select(CostRow).where(CostRow.ts >= iso(start_utc)))
        totals: dict[str, float] = defaultdict(float)
        per_task: dict[str, dict[str, float]] = defaultdict(lambda: defaultdict(float))
        for r in rows:
            day = datetime.strptime(r.ts, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=UTC).astimezone(zone).date()
            key = day.isoformat()
            totals[key] += r.usd
            if r.task_id:
                per_task[key][r.task_id] += r.usd
        out = []
        for i in range(days):
            key = (first + timedelta(days=i)).isoformat()
            out.append(CostDay(day=key, total_usd=round(totals[key], 6),
                               tasks={k: round(v, 6) for k, v in per_task[key].items()}))
        return out
