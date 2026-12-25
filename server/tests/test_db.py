import asyncio
from datetime import timedelta
from pathlib import Path

import pytest
from pydantic import BaseModel
from sqlalchemy import text

from rafiq.config import Settings
from rafiq.contracts.models import (
    Approval,
    ApprovalKind,
    ApprovalState,
    ChatMessage,
    Event,
    Location,
    Task,
    TaskState,
)
from rafiq.db import ApprovalRepo, ChatRepo, CostRepo, Database, DeviceRepo, EventRepo, TaskRepo
from rafiq.db.migrate import upgrade_head
from rafiq.db.orm import Base
from rafiq.db.records import ApprovalOption
from rafiq.events import EventBus, EventLog


@pytest.fixture
async def db():
    settings = Settings()
    await asyncio.to_thread(upgrade_head, settings.database_url)
    database = Database(settings.database_url)
    yield database
    await database.dispose()


def _not_orm(value):
    assert not isinstance(value, Base), f"ORM object leaked: {type(value)}"
    assert isinstance(value, BaseModel)


async def test_migration_creates_db_in_data_dir(db):
    settings = Settings()
    assert " " in str(settings.data_dir)  # conftest uses a path with a space
    assert (Path(settings.data_dir) / "rafiq.db").exists()
    async with db.session() as s:
        mode = (await s.execute(text("PRAGMA journal_mode"))).scalar()
        timeout = (await s.execute(text("PRAGMA busy_timeout"))).scalar()
        tables = set((await s.execute(text("SELECT name FROM sqlite_master WHERE type='table'"))).scalars())
    assert mode == "wal"
    assert timeout == 5000
    assert {"devices", "pairing_codes", "tasks", "approvals", "chat_messages", "events", "costs"} <= tables


async def test_seq_strictly_increasing_under_200_concurrent_appends(db):
    log = EventLog(db, EventBus())
    events = await asyncio.gather(*(log.append("test.tick", {"i": i}) for i in range(200)))
    seqs = sorted(e.seq for e in events)
    assert len(set(seqs)) == 200
    assert seqs == list(range(seqs[0], seqs[0] + 200))
    async with db.session() as s:
        stored = await EventRepo(s).since(0, limit=1000)
    assert [e.seq for e in stored] == seqs
    assert all(a.seq < b.seq for a, b in zip(stored, stored[1:], strict=False))


async def test_since_returns_events_in_order_and_for_task(db):
    log = EventLog(db, EventBus())
    first = await log.append("a", {"n": 1})
    await log.append("b", {"n": 2}, task_id="tsk_1")
    await log.append("c", {"n": 3, "نص": "مرحبا"})
    await log.append("d", {"n": 4}, task_id="tsk_1")
    async with db.session() as s:
        repo = EventRepo(s)
        after_first = await repo.since(first.seq)
        task_events = await repo.for_task("tsk_1")
        task_after = await repo.for_task("tsk_1", since=task_events[0].seq)
        limited = await repo.since(0, limit=2)
    assert [e.kind for e in after_first] == ["b", "c", "d"]
    assert after_first[1].data == {"n": 3, "نص": "مرحبا"}
    assert [e.kind for e in task_events] == ["b", "d"]
    assert [e.kind for e in task_after] == ["d"]
    assert [e.kind for e in limited] == ["a", "b"]
    assert all(isinstance(e, Event) for e in after_first)


async def test_event_published_only_after_commit(db):
    bus = EventBus()
    log = EventLog(db, bus)
    sub = bus.subscribe()
    async with db.session() as s:
        task = await TaskRepo(s).create("t", "dsh", repo="rafiq")
        ev = await log.append("task.created", {"task_id": task.id}, task_id=task.id, session=s)
        assert sub.queue.empty()  # not yet committed
    got = await asyncio.wait_for(sub.get(), 1)
    assert got == ev

    with pytest.raises(RuntimeError):
        async with db.session() as s:
            await log.append("never", {}, session=s)
            raise RuntimeError("rollback")
    assert sub.queue.empty()
    async with db.session() as s:
        assert [e.kind for e in await EventRepo(s).since(0)] == ["task.created"]


async def test_slow_subscriber_dropped_without_blocking_others():
    bus = EventBus(maxsize=5)
    slow = bus.subscribe()
    fast = bus.subscribe()
    received = []

    async def consume():
        while len(received) < 20:
            received.append(await fast.get())

    consumer = asyncio.create_task(consume())
    for i in range(20):
        bus.publish(Event(seq=i + 1, id=f"evt_{i}", ts="2026-12-19T00:00:00Z", kind="k", data={}))
        await asyncio.sleep(0)
    await asyncio.wait_for(consumer, 1)
    assert [e.seq for e in received] == list(range(1, 21))
    assert slow.dropped
    assert bus.subscriber_count == 1
    drained = [slow.queue.get_nowait() for _ in range(slow.queue.qsize())]
    assert drained[-1] is None and len(drained) == 6


async def test_repos_return_contract_models_not_orm(db):
    async with db.session() as s:
        task = await TaskRepo(s).create("إصلاح الاختبارات", "claude", repo="rafiq")
        approval = await ApprovalRepo(s).create(
            task.id, "claude", "Edit app.py",
            options=[ApprovalOption(option_id="allow-once", kind="allow_once"),
                     ApprovalOption(option_id="reject", kind="reject_once")],
            expires_in=timedelta(minutes=30), kind="edit", raw_input="x" * 5000,
            locations=[Location(path="app.py", line=3), Location(path="b.py")], tool_call_id="tc1",
        )
        msg = await ChatRepo(s).add("user", "hello", task_id=task.id)
        device = await DeviceRepo(s).create("Pixel", "android", "hash1")
        await CostRepo(s).add("agent", 0.25, model="m", task_id=task.id)

    async with db.session() as s:
        values = [
            await TaskRepo(s).get(task.id), *(await TaskRepo(s).list()),
            await ApprovalRepo(s).get(approval.id), *(await ApprovalRepo(s).list(ApprovalState.PENDING)),
            *(await ChatRepo(s).list()), await DeviceRepo(s).get(device.id),
            *(await DeviceRepo(s).list_active()),
            *(await CostRepo(s).days(7)),
        ]
        for v in values:
            _not_orm(v)
        got_task = await TaskRepo(s).get(task.id)
        got_apr = await ApprovalRepo(s).get(approval.id)
        opts = await ApprovalRepo(s).options(approval.id)
    assert isinstance(got_task, Task) and got_task.cost_usd == 0.25
    assert isinstance(got_apr, Approval) and got_apr.kind is ApprovalKind.EDIT
    assert len(got_apr.raw_input) <= 4000 and "[Rafiq cut 1200 characters here]" in got_apr.raw_input
    assert len(got_apr.locations) == 2
    assert [o.kind for o in opts] == ["allow_once", "reject_once"]
    assert isinstance(msg, ChatMessage)


async def test_approval_resolve_is_single_shot(db):
    async with db.session() as s:
        task = await TaskRepo(s).create("t", "dsh")
        apr = await ApprovalRepo(s).create(task.id, "dsh", "x", [], timedelta(minutes=1))
    async with db.session() as s:
        first = await ApprovalRepo(s).resolve(apr.id, ApprovalState.APPROVED, "dev_1", "cd_1")
        second = await ApprovalRepo(s).resolve(apr.id, ApprovalState.DENIED, "dev_2", "cd_2")
    assert first.state is ApprovalState.APPROVED and first.decided_by == "dev_1"
    assert second is None


async def test_task_update_and_state_filter(db):
    async with db.session() as s:
        repo = TaskRepo(s)
        t = await repo.create("t", "dsh")
        await repo.update(t.id, state=TaskState.NEEDS_YOU, needs_you_reason="approval")
        with pytest.raises(ValueError):
            await repo.update(t.id, id="other")
        assert [x.id for x in await repo.list(TaskState.NEEDS_YOU)] == [t.id]
        assert await repo.list(TaskState.DONE) == []


def test_no_delete_methods():
    for repo in (TaskRepo, ApprovalRepo, EventRepo, ChatRepo, CostRepo):
        assert not [m for m in dir(repo) if "delete" in m.lower() or m.lower().startswith("remove")]
