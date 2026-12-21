"""B8: morning list, scheduler timezone, read-only jobs, agent cost rows, GET /v1/costs."""

# ruff: noqa: F811 - make_client and repo are pytest fixtures imported from test_agents

from __future__ import annotations

import asyncio
from datetime import UTC, datetime, timedelta
from unittest.mock import MagicMock

import pytest
from sqlalchemy import select, update
from structlog.testing import capture_logs
from typer.testing import CliRunner

from rafiq.agents.runner import UsageMeter
from rafiq.config import Settings
from rafiq.contracts.models import TaskState
from rafiq.db import ApprovalRepo, ChatRepo, CostRepo, Database, EventRepo, TaskRepo
from rafiq.db.migrate import upgrade_head
from rafiq.db.orm import CostRow, EventRow, TaskRow
from rafiq.db.records import ApprovalOption
from rafiq.events import EventBus, EventLog
from rafiq.ids import iso
from rafiq.schedule import BriefService, Scheduler, build_brief, parse_hhmm
from tests.test_agents import make_client, new_task, repo, wait_state  # noqa: F401 - fixtures

BAGHDAD = "Asia/Baghdad"
OPTIONS = [ApprovalOption(option_id="1", name="Allow", kind="allow_once"),
           ApprovalOption(option_id="2", name="Reject", kind="reject_once")]


@pytest.fixture
async def db():
    settings = Settings()
    await asyncio.to_thread(upgrade_head, settings.database_url)
    database = Database(settings.database_url)
    yield database
    await database.dispose()


async def _set_task(s, task_id: str, ts: datetime) -> None:
    stamp = iso(ts)
    await s.execute(update(TaskRow).where(TaskRow.id == task_id).values(updated_at=stamp, created_at=stamp))


async def seed(db: Database, now: datetime) -> dict[str, str]:
    events = EventLog(db, EventBus())
    async with db.session() as s:
        tasks = TaskRepo(s)
        review = await tasks.create("Fix login bug", "dsh", "app", state=TaskState.NEEDS_YOU)
        await tasks.update(review.id, needs_you_reason="review", summary="2 files changed")
        older = await tasks.create("Old question", "claude", "app", state=TaskState.NEEDS_YOU)
        await tasks.update(older.id, needs_you_reason="question")
        asking = await tasks.create("Add tests", "dsh", "app", state=TaskState.NEEDS_YOU)
        await tasks.update(asking.id, needs_you_reason="approval")
        blocked = await tasks.create("Upgrade deps", "claude", "app", state=TaskState.BLOCKED)
        await tasks.update(blocked.id, summary="The agent stopped unexpectedly (exit code 3).")
        failed = await tasks.create("Refactor API", "dsh", "app", state=TaskState.FAILED)
        old_fail = await tasks.create("Ancient failure", "dsh", "app", state=TaskState.FAILED)
        done = await tasks.create("Write README", "dsh", "app", state=TaskState.DONE)
        old_done = await tasks.create("Done long ago", "dsh", "app", state=TaskState.DONE)
        await tasks.create("Still working", "dsh", "app", state=TaskState.WORKING)
        await _set_task(s, review.id, now - timedelta(hours=1))
        await _set_task(s, older.id, now - timedelta(hours=5))
        await _set_task(s, old_fail.id, now - timedelta(days=3))
        await _set_task(s, old_done.id, now - timedelta(days=2))
        await ApprovalRepo(s).create(
            asking.id, "dsh", "Run pytest", OPTIONS, timedelta(minutes=30), kind="execute"
        )
        costs = CostRepo(s)
        yesterday_noon = (now.astimezone(UTC) - timedelta(days=1)).replace(hour=9, minute=0, second=0)
        await costs.add("coordinator", 0.40, ts=iso(yesterday_noon))
        await costs.add("agent:dsh", 1.10, task_id=done.id, ts=iso(yesterday_noon), seconds=30)
        await costs.add("coordinator", 5.00, ts=iso(now - timedelta(days=5)))  # not yesterday
        await events.append("task.updated", {"task": done.model_dump()}, task_id=done.id, session=s)
    return {"review": review.id, "blocked": blocked.id, "failed": failed.id}


async def test_brief_lists_what_needs_attention(db):
    now = datetime.now(UTC)
    await seed(db, now)
    async with db.session() as s:
        brief = await build_brief(s, BAGHDAD, now)
    text = brief.text
    assert not brief.quiet
    assert text.startswith("Good morning.")
    assert "Waiting on you (3):" in text
    waiting = text.split("Waiting on you")[1].split("Blocked")[0]
    # approvals first, then needs_you tasks oldest first; the approval's own task is not listed twice
    assert waiting.index("Approve? dsh wants to Run pytest (execute)") < waiting.index("Old question")
    assert waiting.index("Old question") < waiting.index("Fix login bug")
    assert "Add tests" not in waiting
    assert "Fix login bug [dsh] (review)" in waiting
    assert "Blocked or failed (2):" in text
    assert "Upgrade deps [claude] (blocked: The agent stopped unexpectedly (exit code 3).)" in text
    assert "Refactor API [dsh] (failed: no reason given)" in text
    assert "Ancient failure" not in text
    assert "Done in the last 24 hours (1):\n- Write README [dsh]" in text
    assert "Done long ago" not in text and "Still working" not in text
    assert "Yesterday's cost: $1.50 (coordinator $0.40, agents $1.10)." in text


async def test_post_stores_chat_message_and_emits_brief_posted(db):
    bus = EventBus()
    sub = bus.subscribe()
    service = BriefService(db, EventLog(db, bus), BAGHDAD)
    message, event = await service.post()
    assert message.role == "assistant" and message.text.startswith("Good morning.")
    assert event.kind == "brief.posted" and event.data["message"]["id"] == message.id
    assert (await asyncio.wait_for(sub.get(), 2)).seq == event.seq
    async with db.session() as s:
        assert (await ChatRepo(s).recent())[-1].id == message.id
        assert (await EventRepo(s).since(0))[-1].kind == "brief.posted"


async def test_nothing_changed_is_one_line(db):
    now = datetime.now(UTC)
    async with db.session() as s:
        brief = await build_brief(s, BAGHDAD, now)
    assert brief.quiet and "\n" not in brief.text
    assert brief.text.endswith("Nothing changed in the last 24 hours.")
    # an earlier brief or a server notice is not a change
    await BriefService(db, EventLog(db, EventBus()), BAGHDAD).post()
    await EventLog(db, EventBus()).append("server.notice", {"level": "info", "text": "hi"})
    async with db.session() as s:
        assert (await build_brief(s, BAGHDAD, now + timedelta(seconds=1))).quiet
        # old changes do not count either, but what still waits is mentioned in the same line
        t = await TaskRepo(s).create("Stale review", "dsh", state=TaskState.NEEDS_YOU)
        await TaskRepo(s).update(t.id, needs_you_reason="review")
        await EventLog(db, EventBus()).append("task.updated", {"task": t.model_dump()}, session=s)
        await s.execute(update(EventRow).where(EventRow.kind == "task.updated")
                        .values(ts=iso(now - timedelta(days=2))))
    async with db.session() as s:
        brief = await build_brief(s, BAGHDAD, now)
    assert brief.quiet and "\n" not in brief.text
    assert brief.text.endswith("Nothing changed in the last 24 hours. 1 item(s) still waiting on you.")


async def test_yesterday_is_the_local_day_in_baghdad(db):
    # 2026-12-19 05:00 UTC is 08:00 in Baghdad (UTC+3). "Yesterday" there is 2026-12-18 local,
    # which runs from 2026-12-17 21:00 UTC to 2026-12-18 21:00 UTC.
    now = datetime(2026, 12, 19, 5, 0, tzinfo=UTC)
    async with db.session() as s:
        costs = CostRepo(s)
        await costs.add("coordinator", 1.00, ts="2026-12-17T20:59:00Z")  # 23:59 on the 17th local: no
        await costs.add("coordinator", 2.00, ts="2026-12-17T21:00:00Z")  # 00:00 on the 18th local: yes
        await costs.add("agent:dsh", 4.00, ts="2026-12-18T20:59:00Z")  # 23:59 on the 18th local: yes
        await costs.add("agent:dsh", 8.00, ts="2026-12-18T21:00:00Z")  # 00:00 on the 19th local: no
        await EventLog(db, EventBus()).append("server.notice", {"level": "info", "text": "x"}, session=s)
        t = await TaskRepo(s).create("Something", "dsh")
        await s.execute(update(TaskRow).where(TaskRow.id == t.id).values(updated_at="2026-12-19T04:00:00Z"))
        await EventLog(db, EventBus()).append("task.created", {"task": t.model_dump()}, session=s)
        await s.execute(update(EventRow).values(ts="2026-12-19T04:00:00Z"))
    async with db.session() as s:
        brief = await build_brief(s, BAGHDAD, now)
        utc = await build_brief(s, "UTC", now)
    assert "Saturday 19 December" in brief.text
    assert "Yesterday's cost: $6.00 (coordinator $2.00, agents $4.00)." in brief.text
    # in UTC "yesterday" is 2026-12-18 00:00-24:00 UTC
    assert "Yesterday's cost: $12.00 (coordinator $0.00, agents $12.00)." in utc.text


def test_scheduler_fires_at_brief_time_in_the_configured_zone():
    sched = Scheduler(MagicMock(), BAGHDAD, "08:00")
    after = datetime(2026, 12, 19, 4, 0, tzinfo=UTC)  # 07:00 Baghdad
    fire = sched.trigger.get_next_fire_time(None, after)
    assert fire.astimezone(UTC) == datetime(2026, 12, 19, 5, 0, tzinfo=UTC)
    fire = sched.trigger.get_next_fire_time(None, datetime(2026, 12, 19, 5, 1, tzinfo=UTC))
    assert fire.astimezone(UTC) == datetime(2026, 12, 20, 5, 0, tzinfo=UTC)
    assert parse_hhmm("7:5") == (7, 5)
    for bad in ("25:00", "08:60", "soon"):
        with pytest.raises(ValueError):
            parse_hhmm(bad)


async def test_brief_blocked_and_failed_use_the_reason(db):
    now = datetime.now(UTC)
    await seed(db, now)
    async with db.session() as s:
        tasks = TaskRepo(s)
        blocked = await tasks.create("Blocked with reason", "dsh", "app", state=TaskState.BLOCKED)
        await tasks.update(blocked.id, needs_you_reason="Agent command not found")
        summary_only = await tasks.create("Blocked with summary", "claude", "app", state=TaskState.BLOCKED)
        await tasks.update(summary_only.id, summary="The agent stopped unexpectedly (exit code 3).")
        failed = await tasks.create("Failed with both", "dsh", "app", state=TaskState.FAILED)
        await tasks.update(failed.id, needs_you_reason="Agent exited with code 1", summary="stderr tail")
        brief = await build_brief(s, BAGHDAD, now)
    text = brief.text
    assert "Blocked with reason [dsh] (blocked: Agent command not found)" in text
    assert "Blocked with summary [claude] (blocked: The agent stopped unexpectedly (exit code 3).)" in text
    assert "Failed with both [dsh] (failed: Agent exited with code 1)" in text
    assert "stderr tail" not in text


async def _seed_brief_event(db: Database, ts: str) -> None:
    async with db.session() as s:
        data = {"message": {"id": "msg_seed"}}
        event = await EventLog(db, EventBus()).append("brief.posted", data, session=s)
        await s.execute(update(EventRow).where(EventRow.id == event.id).values(ts=ts))


async def _brief_count(db: Database) -> int:
    async with db.session() as s:
        return sum(1 for e in await EventRepo(s).since(0) if e.kind == "brief.posted")


async def test_catch_up_posts_missed_brief(db):
    now = datetime(2026, 12, 19, 7, 0, tzinfo=UTC)  # 10:00 in Baghdad
    sched = Scheduler(BriefService(db, EventLog(db, EventBus()), BAGHDAD), BAGHDAD, "07:00", now=lambda: now)
    with capture_logs() as logs:
        await sched.catch_up_brief()
    assert await _brief_count(db) == 1
    entry = [e for e in logs if e["event"] == "brief_catch_up"]
    assert len(entry) == 1 and entry[0]["action"] == "posted"
    assert sum(1 for e in logs if e["event"] == "brief_posted") == 1


async def test_catch_up_skips_already_posted_today(db):
    now = datetime(2026, 12, 19, 7, 0, tzinfo=UTC)  # 10:00 in Baghdad
    # 22:00 UTC on the 18th is 01:00 on the 19th in Baghdad: yesterday in UTC, today locally.
    await _seed_brief_event(db, "2026-12-18T22:00:00Z")
    sched = Scheduler(BriefService(db, EventLog(db, EventBus()), BAGHDAD), BAGHDAD, "07:00", now=lambda: now)
    with capture_logs() as logs:
        await sched.catch_up_brief()
    assert await _brief_count(db) == 1
    entry = [e for e in logs if e["event"] == "brief_catch_up"]
    assert len(entry) == 1 and entry[0]["action"] == "skipped"
    assert entry[0]["reason"] == "already_posted"


async def test_catch_up_skips_before_brief_time(db):
    now = datetime(2026, 12, 19, 3, 0, tzinfo=UTC)  # 06:00 in Baghdad
    sched = Scheduler(BriefService(db, EventLog(db, EventBus()), BAGHDAD), BAGHDAD, "07:00", now=lambda: now)
    with capture_logs() as logs:
        await sched.catch_up_brief()
    assert await _brief_count(db) == 0
    entry = [e for e in logs if e["event"] == "brief_catch_up"]
    assert len(entry) == 1 and entry[0]["action"] == "skipped"
    assert entry[0]["reason"] == "before_brief_time"


async def test_catch_up_yesterday_brief_does_not_count(db):
    now = datetime(2026, 12, 19, 7, 0, tzinfo=UTC)  # 10:00 in Baghdad
    # 20:00 UTC on the 18th is 23:00 on the 18th in Baghdad: before local midnight.
    await _seed_brief_event(db, "2026-12-18T20:00:00Z")
    service = BriefService(db, EventLog(db, EventBus()), BAGHDAD)
    assert await service.posted_today(now) is False
    # 22:00 UTC on the 18th is 01:00 on the 19th locally, so it is today for Baghdad even though
    # its UTC date is yesterday.
    await _seed_brief_event(db, "2026-12-18T22:00:00Z")
    assert await service.posted_today(now) is True
    # At 22:00 UTC on the 19th it is already 01:00 on the 20th in Baghdad; both are yesterday.
    assert await service.posted_today(datetime(2026, 12, 19, 22, 0, tzinfo=UTC)) is False


async def test_catch_up_posts_when_only_yesterdays_brief_exists(db):
    now = datetime(2026, 12, 19, 7, 0, tzinfo=UTC)  # 10:00 in Baghdad
    await _seed_brief_event(db, "2026-12-18T20:00:00Z")
    sched = Scheduler(BriefService(db, EventLog(db, EventBus()), BAGHDAD), BAGHDAD, "07:00", now=lambda: now)
    with capture_logs() as logs:
        await sched.catch_up_brief()
    assert await _brief_count(db) == 2
    entry = [e for e in logs if e["event"] == "brief_catch_up"]
    assert len(entry) == 1 and entry[0]["action"] == "posted"


async def test_catch_up_post_failure_logs_and_does_not_raise(db, monkeypatch):
    now = datetime(2026, 12, 19, 7, 0, tzinfo=UTC)
    service = BriefService(db, EventLog(db, EventBus()), BAGHDAD)

    async def boom(now=None):  # type: ignore[no-untyped-def]
        raise RuntimeError("db gone")

    monkeypatch.setattr(service, "post", boom)
    sched = Scheduler(service, BAGHDAD, "07:00", now=lambda: now)
    with capture_logs() as logs:
        await sched.catch_up_brief()
    failed = [e for e in logs if e["event"] == "brief_failed"]
    assert len(failed) == 1 and (failed[0].get("exc_info") or "exception" in failed[0])
    assert not any(e["event"] == "brief_catch_up" and e.get("action") == "posted" for e in logs)
    assert await _brief_count(db) == 0


async def test_scheduler_schedules_catch_up_job(db):
    now = datetime(2026, 12, 19, 7, 0, tzinfo=UTC)
    sched = Scheduler(BriefService(db, EventLog(db, EventBus()), BAGHDAD), BAGHDAD, "07:00", now=lambda: now)
    sched.start()
    try:
        assert sched._sched is not None
        job = sched._sched.get_job("brief-catch-up")
        assert job is not None
        assert job.trigger.run_date == now + timedelta(seconds=5)
    finally:
        sched.shutdown()


async def test_scheduler_starts_and_stops_in_the_running_loop(db):
    sched = Scheduler(BriefService(db, EventLog(db, EventBus()), BAGHDAD), BAGHDAD, "08:00")
    sched.start()
    try:
        nxt = sched.next_brief_at()
        assert nxt is not None and (nxt.hour, nxt.minute) == (8, 0)
        assert str(nxt.tzinfo) == BAGHDAD
    finally:
        sched.shutdown()
    assert sched.next_brief_at() is None


class Forbidden:
    """Any attribute access fails the test: scheduled jobs must not touch this service."""

    def __init__(self, name: str) -> None:
        self._name = name
        self.touched: list[str] = []

    def __getattr__(self, attr: str):  # type: ignore[no-untyped-def]
        self.touched.append(attr)
        raise AssertionError(f"scheduled job used {self._name}.{attr}")


def test_scheduled_job_is_read_only(make_client):
    c = make_client()
    app = c.app
    forbidden = {name: Forbidden(name) for name in ("tasks", "approvals", "coordinator", "agents")}
    for name, mock in forbidden.items():
        setattr(app.state, name, mock)
    seq_before = c.get("/v1/events?since=0", headers=c.hdr).json()
    c.portal.call(app.state.scheduler.morning_brief)
    after = c.get("/v1/events?since=0", headers=c.hdr).json()
    new = after[len(seq_before):]
    assert [e["kind"] for e in new] == ["brief.posted"]
    assert all(not m.touched for m in forbidden.values())
    # the job's own service holds only the database and the event log
    assert set(vars(app.state.briefs)) == {"db", "events", "tz"}
    assert set(vars(app.state.scheduler)) == {"briefs", "tz", "trigger", "_sched", "_now", "_brief_hhmm"}


def test_scheduler_runs_in_the_app_and_brief_failure_is_logged(make_client):
    c = make_client(brief_time="06:30")
    nxt = c.app.state.scheduler.next_brief_at()
    assert (nxt.hour, nxt.minute) == (6, 30)

    async def boom(now=None):  # type: ignore[no-untyped-def]
        raise RuntimeError("db gone")

    c.app.state.scheduler.briefs.post = boom
    c.portal.call(c.app.state.scheduler.morning_brief)  # does not raise


def test_usage_meter_turns_totals_into_per_turn_amounts():
    m = UsageMeter()
    assert m.take() == (0.0, 0, 0)
    m.cost(MagicMock(amount=0.5, currency="USD"))
    m.tokens(MagicMock(input_tokens=100, output_tokens=10))
    assert m.take() == (0.5, 100, 10)
    m.cost(MagicMock(amount=0.75, currency="usd"))
    m.tokens(MagicMock(input_tokens=150, output_tokens=30))
    assert m.take() == (0.25, 50, 20)
    m.cost(MagicMock(amount=99.0, currency="credits"))  # not money: ignored
    m.cost(None)
    m.tokens(None)
    assert m.take() == (0.0, 0, 0)
    m.cost(MagicMock(amount=0.1, currency="USD"))  # a new session starts from zero
    m.tokens(MagicMock(input_tokens=5, output_tokens=1))
    assert m.take() == (pytest.approx(0.1), 5, 1)


def test_each_agent_turn_writes_a_cost_row(make_client):
    c = make_client()
    task = new_task(c, prompt="cost").json()
    wait_state(c, task["id"], "done", "needs_you")
    plain = new_task(c, prompt="many").json()  # an agent that reports nothing (like dsh)
    wait_state(c, plain["id"], "done", "needs_you")

    async def rows():  # type: ignore[no-untyped-def]
        async with c.app.state.db.session() as s:
            return list(await s.scalars(select(CostRow).order_by(CostRow.id)))

    found = c.portal.call(rows)
    priced = [r for r in found if r.task_id == task["id"]]
    unpriced = [r for r in found if r.task_id == plain["id"]]
    assert len(priced) == 1 and len(unpriced) == 1
    assert priced[0].source == "agent:Fake" and priced[0].usd == pytest.approx(0.25)
    assert (priced[0].input_tokens, priced[0].output_tokens) == (100, 20)
    assert unpriced[0].usd == 0 and unpriced[0].seconds > 0
    assert c.get(f"/v1/tasks/{task['id']}", headers=c.hdr).json()["cost_usd"] == pytest.approx(0.25)

    days = c.get("/v1/costs?days=7", headers=c.hdr).json()
    assert len(days) == 7
    assert [d["day"] for d in days] == sorted(d["day"] for d in days)
    assert len({d["day"] for d in days}) == 7
    assert days[-1]["total_usd"] == pytest.approx(0.25)
    assert days[-1]["tasks"][task["id"]] == pytest.approx(0.25)
    assert len(c.get("/v1/costs", headers=c.hdr).json()) == 7
    assert len(c.get("/v1/costs?days=1", headers=c.hdr).json()) == 1
    assert c.get("/v1/costs?days=0", headers=c.hdr).status_code in (400, 422)
    assert c.get("/v1/costs?days=7").status_code == 401


def test_cli_brief_now_posts_and_notifies(monkeypatch):
    from rafiq import cli

    sent: list[str] = []

    async def fake_notify(db, events, settings, event):  # type: ignore[no-untyped-def]
        sent.append(event.kind)

    monkeypatch.setattr(cli, "_notify_once", fake_notify)
    runner = CliRunner()
    result = runner.invoke(cli.app, ["brief", "--now"])
    assert result.exit_code == 0, result.output
    assert "Good morning." in result.output and "Nothing changed in the last 24 hours." in result.output
    assert sent == ["brief.posted"]
    assert runner.invoke(cli.app, ["brief"]).exit_code == 2


def test_cli_notify_once_sends_to_registered_phones(monkeypatch):
    """_notify_once builds the ntfy notifier itself; with no devices it sends nothing and does not fail."""
    from rafiq import cli

    settings = Settings()
    upgrade_head(settings.database_url)

    async def go() -> None:
        database = Database(settings.database_url)
        events = EventLog(database, EventBus())
        try:
            _msg, event = await BriefService(database, events, BAGHDAD).post()
            await cli._notify_once(database, events, settings, event)
        finally:
            await database.dispose()

    monkeypatch.delenv("TELEGRAM_BOT_TOKEN", raising=False)
    asyncio.run(go())
    assert (settings.data_dir / "vapid_private.pem").exists()
