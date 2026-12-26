"""ApprovalService: the PermissionGate that turns ACP permission requests into Approvals.

request() stores a pending Approval, moves the task to needs_you/approval, emits
approval.requested and waits on a Future (NotifyHub sends alerts from the event bus, after
commit). decide(), the expiry sweep and release()
resolve it. The agent gets allow_once for approve and reject_once for anything else
(runner.choose_outcome); the *_always options are never chosen.
"""

from __future__ import annotations

import asyncio
import contextlib
import json
from datetime import timedelta
from typing import Any

import structlog
from acp.schema import PermissionOption, ToolCallUpdate
from sqlalchemy.ext.asyncio import AsyncSession

from rafiq.agents.runner import Decision
from rafiq.config import Settings
from rafiq.contracts.models import Approval, ApprovalKind, ApprovalState, DecisionRequest, Location, TaskState
from rafiq.db import ApprovalRepo, Database, TaskRepo
from rafiq.db.records import ApprovalOption
from rafiq.errors import conflict, expired, not_found
from rafiq.events import EventLog
from rafiq.ids import now_iso

log = structlog.get_logger("rafiq.approvals")

APPROVAL = "approval"
RESTARTED = "server restarted"
BY_TIMEOUT = "timeout"
BY_SERVER = "server"  # the task ended or the server restarted before anyone decided
NO_ALLOW_ONCE = (
    "The agent did not offer a one-time allow option for this request, and RafiqSham never grants "
    '"always" permissions. Deny it, or answer the agent another way.'
)


def _kind(value: str | None) -> str:
    return value if value in ApprovalKind._value2member_map_ else ApprovalKind.OTHER.value


def approval_fields(tool_call: ToolCallUpdate) -> dict[str, Any]:
    """Title, kind, raw_input (pretty JSON) and locations for the card, from a merged tool call."""
    raw = tool_call.raw_input
    raw_input = None
    if raw is not None:
        raw_input = (
            raw if isinstance(raw, str) else json.dumps(raw, indent=2, ensure_ascii=False, default=str)
        )
    locations = [Location(path=loc.path, line=loc.line) for loc in (tool_call.locations or [])]
    if isinstance(raw, dict):  # dsh puts the target in raw_input.file_path, not in locations
        for key in ("file_path", "path"):
            path = raw.get(key)
            if isinstance(path, str) and path and all(loc.path != path for loc in locations):
                locations.append(Location(path=path))
    title = tool_call.title or getattr(tool_call, "name", None) or "Permission request"
    return {
        "title": str(title),
        "kind": _kind(tool_call.kind),
        "raw_input": raw_input,
        "locations": locations,
    }


def _decision(state: ApprovalState) -> Decision:
    return "approve" if state == ApprovalState.APPROVED else "deny"


class ApprovalService:
    def __init__(self, settings: Settings, db: Database, events: EventLog) -> None:
        self.settings = settings
        self.db = db
        self.events = events
        self._waiting: dict[str, asyncio.Future[Decision]] = {}
        self._lock = asyncio.Lock()  # one decision at a time
        self._sweeper: asyncio.Task[None] | None = None

    # ------------------------------------------------------------------ PermissionGate

    async def request(
        self, task_id: str, tool_call: ToolCallUpdate, options: list[PermissionOption]
    ) -> Decision:
        fields = approval_fields(tool_call)
        opts = [ApprovalOption(option_id=o.option_id, kind=o.kind, name=o.name) for o in options]
        future: asyncio.Future[Decision] = asyncio.get_running_loop().create_future()
        async with self.db.session() as s:
            task = await TaskRepo(s).get(task_id)
            if task is None or task.state in (TaskState.DONE, TaskState.CANCELLED):
                return "deny"
            approval = await ApprovalRepo(s).create(
                task_id,
                task.agent,
                fields["title"],
                opts,
                timedelta(minutes=self.settings.approval_timeout_min),
                kind=fields["kind"],
                raw_input=fields["raw_input"],
                locations=fields["locations"],
                tool_call_id=tool_call.tool_call_id,
            )
            self._waiting[approval.id] = future
            await self.events.append(
                "approval.requested",
                {"approval": approval.model_dump(mode="json")},
                task_id=task_id,
                session=s,
            )
            await self._set_task(s, task_id, TaskState.NEEDS_YOU, APPROVAL)
        log.info("approval_requested", approval_id=approval.id, task_id=task_id, kind=fields["kind"])
        try:
            return await future
        except asyncio.CancelledError:
            # The agent connection went away while waiting: nobody can act on this card any more.
            try:
                await asyncio.shield(self._expire(approval.id, BY_SERVER))
            except asyncio.CancelledError:
                raise
            except Exception:
                log.exception("approval_expire_on_cancel_failed", approval_id=approval.id)
            raise
        finally:
            self._waiting.pop(approval.id, None)

    async def release(self, task_id: str) -> None:
        """The task's agent is being stopped: expire its pending approvals and answer them with deny."""
        async with self.db.session() as s:
            pending = await ApprovalRepo(s).pending_for_task(task_id)
        for a in pending:
            await self._expire(a.id, BY_SERVER, touch_task=False)

    # ------------------------------------------------------------------ decisions

    async def decide(self, approval_id: str, req: DecisionRequest, decided_by: str) -> Approval:
        async with self._lock:
            async with self.db.session() as s:
                repo = ApprovalRepo(s)
                a = await repo.get(approval_id)
                if a is None:
                    raise not_found("Approval not found.")
                if a.state != ApprovalState.PENDING:
                    return await self._already_decided(repo, a, req, decided_by)
                late = a.expires_at <= now_iso()
                if not late:
                    resolved = await self._decide_pending(s, repo, approval_id, req, decided_by)
            if late:
                await self._expire_locked(approval_id, BY_TIMEOUT)
                raise expired("This approval expired before a decision arrived.")
            # The caller logs approval_decided once per request (API: with request_id; Telegram).
            self._answer(resolved)
            return resolved

    async def _decide_pending(
        self, s: AsyncSession, repo: ApprovalRepo, approval_id: str, req: DecisionRequest, decided_by: str
    ) -> Approval:
        if await repo.by_client_decision_id(req.client_decision_id) is not None:
            raise conflict("This client_decision_id was already used for another approval.")
        if req.decision == "approve" and not any(
            o.kind == "allow_once" for o in await repo.options(approval_id)
        ):
            raise conflict(NO_ALLOW_ONCE)
        state = ApprovalState.APPROVED if req.decision == "approve" else ApprovalState.DENIED
        resolved = await repo.resolve(approval_id, state, decided_by, req.client_decision_id)
        assert resolved is not None  # still pending: decisions hold the lock
        await self._resolved(s, resolved)
        return resolved

    async def _already_decided(
        self, repo: ApprovalRepo, a: Approval, req: DecisionRequest, decided_by: str
    ) -> Approval:
        if a.state == ApprovalState.EXPIRED:
            raise expired("This approval has expired.")
        if await repo.client_decision_id(a.id) == req.client_decision_id:
            return a  # the same decision delivered twice (retry): same result
        log.info("approval_decision_conflict", approval_id=a.id, state=a.state.value, decided_by=decided_by)
        raise conflict(f"This approval was already {a.state.value}.")

    # ------------------------------------------------------------------ expiry and restart

    async def expire_due(self) -> int:
        async with self.db.session() as s:
            due = await ApprovalRepo(s).due_for_expiry()
        n = 0
        for a in due:
            n += await self._expire(a.id, BY_TIMEOUT)
        return n

    async def recover(self) -> int:
        """At startup no agent process survives: pending approvals expire and their tasks are blocked."""
        async with self.db.session() as s:
            repo, tasks = ApprovalRepo(s), TaskRepo(s)
            pending = await repo.list(ApprovalState.PENDING, limit=100_000)
            task_ids: set[str] = set()
            for a in pending:
                resolved = await repo.resolve(a.id, ApprovalState.EXPIRED, BY_SERVER)
                if resolved is not None:
                    log.info(
                        "approval_expired",
                        approval_id=resolved.id,
                        by=BY_SERVER,
                        reason="server_restart",
                    )
                    await self._emit_resolved(s, resolved)
                    task_ids.add(a.task_id)
            for t in await tasks.list(TaskState.NEEDS_YOU, limit=100_000):
                if t.needs_you_reason == APPROVAL:
                    task_ids.add(t.id)
            for task_id in task_ids:
                task = await tasks.get(task_id)
                if task is not None and task.state not in (
                    TaskState.DONE,
                    TaskState.CANCELLED,
                    TaskState.FAILED,
                ):
                    task = await tasks.update(task_id, state=TaskState.BLOCKED, needs_you_reason=RESTARTED)
                    await self.events.append(
                        "task.updated", {"task": task.model_dump(mode="json")}, task_id=task_id, session=s
                    )
                    log.warning("task_blocked", task_id=task_id, reason=RESTARTED)
                    log.info("turn_ended", task_id=task_id, stop_reason="server_restarted", seconds=None)
        return len(pending)

    def start(self) -> None:
        if self._sweeper is None:
            self._sweeper = asyncio.create_task(self._sweep(), name="rafiq-approval-sweeper")

    async def shutdown(self) -> None:
        if self._sweeper is not None:
            self._sweeper.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await self._sweeper
            self._sweeper = None
        for future in self._waiting.values():
            if not future.done():
                future.set_result("deny")

    async def _sweep(self) -> None:
        while True:
            await asyncio.sleep(self.settings.approval_sweep_seconds)
            try:
                await self.expire_due()
            except Exception:  # noqa: BLE001
                log.exception("approval_sweep_failed")

    # ------------------------------------------------------------------ helpers

    async def _expire(self, approval_id: str, by: str, *, touch_task: bool = True) -> int:
        async with self._lock:
            return await self._expire_locked(approval_id, by, touch_task=touch_task)

    async def _expire_locked(self, approval_id: str, by: str, *, touch_task: bool = True) -> int:
        async with self.db.session() as s:
            resolved = await ApprovalRepo(s).resolve(approval_id, ApprovalState.EXPIRED, by)
            if resolved is None:
                return 0
            if touch_task:
                await self._resolved(s, resolved)
            else:
                await self._emit_resolved(s, resolved)
        log.info("approval_expired", approval_id=approval_id, by=by)
        self._answer(resolved)
        return 1

    def _answer(self, approval: Approval) -> None:
        future = self._waiting.get(approval.id)
        if future is not None and not future.done():
            future.set_result(_decision(approval.state))

    async def _emit_resolved(self, s: AsyncSession, approval: Approval) -> None:
        await self.events.append(
            "approval.resolved",
            {"approval": approval.model_dump(mode="json")},
            task_id=approval.task_id,
            session=s,
        )

    async def _resolved(self, s: AsyncSession, approval: Approval) -> None:
        """approval.resolved, and the task goes back to working once no other card is waiting."""
        await self._emit_resolved(s, approval)
        task = await TaskRepo(s).get(approval.task_id)
        if task is None or task.state != TaskState.NEEDS_YOU or task.needs_you_reason != APPROVAL:
            return
        if await ApprovalRepo(s).pending_for_task(approval.task_id):
            return
        await self._set_task(s, approval.task_id, TaskState.WORKING, None)

    async def _set_task(self, s: AsyncSession, task_id: str, state: TaskState, reason: str | None) -> None:
        task = await TaskRepo(s).update(task_id, state=state, needs_you_reason=reason)
        await self.events.append(
            "task.updated", {"task": task.model_dump(mode="json")}, task_id=task_id, session=s
        )
