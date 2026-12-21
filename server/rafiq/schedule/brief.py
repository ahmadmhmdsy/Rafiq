"""The morning list: a plain template over the database. No LLM, no side effects but the post.

build_brief() only reads. BriefService.post() stores the text as an assistant chat message and
emits brief.posted in the same transaction; the notify hub then sends it to the notifiers. Nothing
here starts tasks, decides approvals or talks to agents.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from rafiq.contracts.models import Approval, ApprovalState, ChatMessage, Event, Task, TaskState
from rafiq.db import ApprovalRepo, ChatRepo, Database, TaskRepo
from rafiq.db.orm import CostRow, EventRow
from rafiq.events import EventLog
from rafiq.ids import iso, parse_iso

QUIET_KINDS = ("brief.posted", "server.notice")  # do not count as "something changed"
MAX_ROWS = 500


@dataclass
class Brief:
    text: str
    quiet: bool  # nothing changed in the last 24 hours


def _money(usd: float) -> str:
    return f"${usd:.2f}"


def _ago(ts: str, now: datetime) -> str:
    minutes = max(0, int((now - parse_iso(ts)).total_seconds() // 60))
    if minutes < 60:
        return f"{minutes} min ago"
    if minutes < 48 * 60:
        return f"{minutes // 60} h ago"
    return f"{minutes // (24 * 60)} days ago"


def _task_line(t: Task, now: datetime, extra: str | None = None) -> str:
    detail = extra or t.needs_you_reason or t.summary
    tail = f" ({detail})" if detail else ""
    return f"- {t.title} [{t.agent}]{tail}, {_ago(t.updated_at, now)}"


def _approval_line(a: Approval, now: datetime) -> str:
    return f"- Approve? {a.agent} wants to {a.title} ({a.kind.value}), {_ago(a.created_at, now)}"


async def _tasks(repo: TaskRepo, state: TaskState) -> list[Task]:
    return sorted(await repo.list(state, limit=MAX_ROWS), key=lambda t: t.updated_at)


async def build_brief(s: AsyncSession, tz: str, now: datetime | None = None) -> Brief:
    zone = ZoneInfo(tz)
    now = (now or datetime.now(UTC)).astimezone(UTC)
    since = iso(now - timedelta(hours=24))
    tasks = TaskRepo(s)

    pending = await ApprovalRepo(s).list(ApprovalState.PENDING, limit=MAX_ROWS)
    approvals = sorted(pending, key=lambda a: a.created_at)
    needs_you = [t for t in await _tasks(tasks, TaskState.NEEDS_YOU) if t.needs_you_reason != "approval"]
    blocked = await _tasks(tasks, TaskState.BLOCKED)
    failed = [t for t in await _tasks(tasks, TaskState.FAILED) if t.updated_at >= since]
    done = [t for t in await _tasks(tasks, TaskState.DONE) if t.updated_at >= since]

    changes = await s.scalar(
        select(func.count()).select_from(EventRow)
        .where(EventRow.ts >= since, EventRow.kind.not_in(QUIET_KINDS))
    )
    local_today = now.astimezone(zone).date()
    yesterday = local_today - timedelta(days=1)
    day_start = datetime(yesterday.year, yesterday.month, yesterday.day, tzinfo=zone).astimezone(UTC)
    rows = (await s.execute(
        select(CostRow.source, func.sum(CostRow.usd))
        .where(CostRow.ts >= iso(day_start), CostRow.ts < iso(day_start + timedelta(days=1)))
        .group_by(CostRow.source)
    )).all()
    coordinator = sum(usd or 0.0 for src, usd in rows if src == "coordinator")
    agents = sum(usd or 0.0 for src, usd in rows if src != "coordinator")

    greeting = f"Good morning. {local_today.strftime('%A %d %B')}."
    waiting = len(approvals) + len(needs_you)
    if not changes:
        line = f"{greeting} Nothing changed in the last 24 hours."
        if waiting:
            line += f" {waiting} item(s) still waiting on you."
        return Brief(line, quiet=True)

    parts = [greeting]
    if waiting:
        parts.append(f"\nWaiting on you ({waiting}):")
        parts += [_approval_line(a, now) for a in approvals]
        parts += [_task_line(t, now) for t in needs_you]
    else:
        parts.append("\nNothing is waiting on you.")
    if blocked or failed:
        parts.append(f"\nBlocked or failed ({len(blocked) + len(failed)}):")
        parts += [_task_line(t, now, "blocked: " + (t.needs_you_reason or t.summary or "no reason given"))
                  for t in blocked]
        parts += [_task_line(t, now, "failed: " + (t.needs_you_reason or t.summary or "no reason given"))
                  for t in failed]
    if done:
        parts.append(f"\nDone in the last 24 hours ({len(done)}):")
        parts += [f"- {t.title} [{t.agent}]" for t in done]
    parts.append(
        f"\nYesterday's cost: {_money(coordinator + agents)} "
        f"(coordinator {_money(coordinator)}, agents {_money(agents)})."
    )
    return Brief("\n".join(parts), quiet=False)


class BriefService:
    def __init__(self, db: Database, events: EventLog, tz: str) -> None:
        self.db = db
        self.events = events
        self.tz = tz

    async def post(self, now: datetime | None = None) -> tuple[ChatMessage, Event]:
        async with self.db.session() as s:
            brief = await build_brief(s, self.tz, now)
            message = await ChatRepo(s).add("assistant", brief.text)
            event = await self.events.append("brief.posted", {"message": message.model_dump()}, session=s)
        return message, event

    async def posted_today(self, now: datetime | None = None) -> bool:
        """Whether a brief.posted event exists since local midnight today in self.tz."""
        now = (now or datetime.now(UTC)).astimezone(UTC)
        midnight = now.astimezone(ZoneInfo(self.tz)).replace(hour=0, minute=0, second=0, microsecond=0)
        start = iso(midnight.astimezone(UTC))
        async with self.db.session() as s:
            found = await s.scalar(
                select(func.count()).select_from(EventRow)
                .where(EventRow.kind == "brief.posted", EventRow.ts >= start)
            )
        return bool(found)
