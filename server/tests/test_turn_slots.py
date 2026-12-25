"""A task that waits for the owner's decision gives its turn slot to other tasks."""

# ruff: noqa: F811 - make_client and repo are pytest fixtures imported from test_agents

from __future__ import annotations

import asyncio
import random
from pathlib import Path
from types import SimpleNamespace

import pytest
from acp.schema import ToolCallUpdate
from fastapi.testclient import TestClient
from structlog.testing import capture_logs

from rafiq.agents import service as service_module
from rafiq.agents.runner import UsageMeter
from rafiq.agents.service import QUEUED, TaskService, _TurnSlot
from rafiq.config import Settings
from rafiq.contracts.models import NewTaskRequest, TaskState
from rafiq.db import Database, TaskRepo
from rafiq.db.migrate import upgrade_head
from rafiq.events import EventBus, EventLog
from tests.test_agents import (  # noqa: F401 - make_client and repo are fixtures
    events,
    fake_agent,
    make_client,
    new_task,
    repo,
    runner_alive,
    wait_for,
    wait_state,
)
from tests.test_approvals import decide, pending, worktree


def get(c: TestClient, task_id: str) -> dict:
    return c.get(f"/v1/tasks/{task_id}", headers=c.hdr).json()


def cancel(c: TestClient, task_id: str) -> None:
    assert c.post(f"/v1/tasks/{task_id}/cancel", headers=c.hdr).status_code == 200


def free(c: TestClient) -> int:
    return c.app.state.tasks._slots._value


def hold_a_slot(c: TestClient) -> str:
    task_id = new_task(c, "hang").json()["id"]
    wait_for(lambda: runner_alive(c, task_id) and events(c, task_id, "task.output"))
    return task_id


# ---------------------------------------------------------------- with the approval engine


def test_three_waiting_tasks_leave_room_for_a_fourth(make_client):
    c = make_client(max_parallel_tasks=3)
    waiting = [new_task(c).json()["id"] for _ in range(3)]
    cards = [pending(c, t) for t in waiting]
    assert free(c) == 3
    wait_state(c, new_task(c, "env").json()["id"], "done", timeout=20)

    for card in cards:
        assert decide(c, card["id"], "approve", f"cid-{card['id']}").status_code == 200
    for t in waiting:
        wait_for(lambda t=t: get(c, t)["needs_you_reason"] == "review")
    wait_for(lambda: free(c) == 3)


def test_the_limit_still_holds_for_tasks_that_run(make_client):
    c = make_client(max_parallel_tasks=1)
    first = hold_a_slot(c)
    second = new_task(c, "env").json()["id"]
    wait_for(lambda: get(c, second)["summary"] == QUEUED)
    assert not runner_alive(c, second)
    cancel(c, first)
    wait_state(c, second, "done")


def test_two_requests_in_one_task(make_client):
    c = make_client(max_parallel_tasks=1)
    task = new_task(c, "two").json()["id"]

    def cards() -> list[dict]:
        return c.get("/v1/approvals", params={"state": "pending"}, headers=c.hdr).json()

    wait_for(lambda: len(cards()) == 2)
    first, second = cards()
    assert free(c) == 1
    decide(c, first["id"], "approve", "cid-1")
    # The agent has its first answer, but the task still waits for the owner: the slot stays free.
    wait_for(lambda: any(": once" in e["data"]["text"] for e in events(c, task, "task.output")))
    assert get(c, task)["state"] == "needs_you" and free(c) == 1

    other = hold_a_slot(c)  # takes the only slot
    decide(c, second["id"], "deny", "cid-2")
    wait_for(lambda: get(c, task)["summary"] == QUEUED)
    cancel(c, other)
    wait_state(c, task, "done")
    wait_for(lambda: free(c) == 1)


def test_approved_while_every_slot_is_taken(make_client):
    c = make_client(max_parallel_tasks=1)
    task = new_task(c, "env").json()["id"]
    earlier = wait_state(c, task, "done")["summary"]
    assert earlier
    c.post(f"/v1/tasks/{task}/messages", headers=c.hdr, json={"text": "please edit"})
    card = pending(c, task)
    other = hold_a_slot(c)

    assert decide(c, card["id"], "approve", "cid-1").status_code == 200
    wait_for(lambda: get(c, task)["summary"] == QUEUED)
    assert get(c, task)["state"] == "working"
    # The agent hasn't got the answer yet, so nothing is written.
    assert not (worktree(c, task) / "notes.md").exists()

    cancel(c, other)
    wait_for(lambda: get(c, task)["needs_you_reason"] == "review")
    assert (worktree(c, task) / "notes.md").read_text(encoding="utf-8") == "written (once)\n"
    shown = [e["data"]["task"]["summary"] for e in events(c, task, "task.updated")]
    assert shown[shown.index(QUEUED) + 1] == earlier  # the earlier summary came back
    assert shown[-1] == "I wrote notes.md."
    wait_for(lambda: free(c) == 1)


def test_follow_up_that_waits_for_a_slot_keeps_the_earlier_summary(make_client):
    c = make_client(max_parallel_tasks=1)
    task = new_task(c, "env").json()["id"]
    earlier = wait_state(c, task, "done")["summary"]
    other = hold_a_slot(c)
    c.post(f"/v1/tasks/{task}/messages", headers=c.hdr, json={"text": "hang"})
    wait_for(lambda: get(c, task)["summary"] == QUEUED)
    cancel(c, task)
    assert get(c, task)["summary"] == earlier and get(c, task)["state"] == "cancelled"
    cancel(c, other)
    assert free(c) == 1


@pytest.mark.parametrize("how", ["cancel", "done", "deny", "expire", "agent dies"])
def test_every_way_out_of_waiting_leaves_the_count_right(make_client, how: str):
    c = make_client(max_parallel_tasks=2)
    task = new_task(c).json()["id"]
    card = pending(c, task)
    assert free(c) == 2
    if how == "cancel":
        cancel(c, task)
    elif how == "done":
        assert c.post(f"/v1/tasks/{task}/done", headers=c.hdr).status_code == 200
    elif how == "deny":
        decide(c, card["id"], "deny", "cid-1")
        wait_state(c, task, "done")
    elif how == "expire":
        c.portal.call(c.app.state.approvals._expire, card["id"], "timeout")
        wait_state(c, task, "done")
    else:
        c.app.state.tasks._runners[task].proc.kill()
        wait_state(c, task, "blocked")
    wait_for(lambda: not c.app.state.tasks._turns.get(task))
    assert free(c) == 2
    assert get(c, task)["summary"] != QUEUED
    assert not (worktree(c, task) / "notes.md").exists()
    wait_state(c, new_task(c, "env").json()["id"], "done")


def test_server_closing_while_tasks_wait(make_client):
    c = make_client(max_parallel_tasks=1)
    task = new_task(c).json()["id"]
    pending(c, task)
    c.portal.call(c.app.state.tasks.shutdown)
    assert free(c) == 1 and not c.app.state.tasks._turns.get(task)


@pytest.mark.parametrize("how", ["cancel", "done"])
def test_ended_after_approval_while_waiting_for_a_slot_never_acts(make_client, how: str):
    c = make_client(max_parallel_tasks=1)
    task = new_task(c).json()["id"]
    card = pending(c, task)
    other = hold_a_slot(c)
    decide(c, card["id"], "approve", "cid-1")
    wait_for(lambda: get(c, task)["summary"] == QUEUED)
    with capture_logs() as logs:
        assert c.post(f"/v1/tasks/{task}/{how}", headers=c.hdr).status_code == 200
        cancel(c, other)
        wait_for(lambda: free(c) == 1)
    assert not (worktree(c, task) / "notes.md").exists()
    assert get(c, task)["state"] == ("cancelled" if how == "cancel" else "done")
    assert get(c, task)["summary"] != QUEUED
    assert not [e for e in logs if e["event"] == "queued_label_failed"]


async def test_queued_label_goes_away_even_when_interrupted_twice(tmp_path: Path):
    settings = Settings(agents={"fake": fake_agent()}, max_parallel_tasks=1)
    await asyncio.to_thread(upgrade_head, settings.database_url)
    db = Database(settings.database_url)
    svc = TaskService(settings, db, EventLog(db, EventBus()))
    async with db.session() as s:
        task = await TaskRepo(s).create("T", "fake", "test")
        await TaskRepo(s).update(task.id, summary="earlier")
    async with svc._slots:
        slot = _TurnSlot(svc._slots)
        slot.acquire()
        turn = asyncio.create_task(svc._wait_for_slot(task.id, slot))
        while (await svc.get(task.id)).summary != QUEUED:
            await asyncio.sleep(0.01)
        turn.cancel()
        await asyncio.sleep(0)  # the label is being taken off now
        turn.cancel()
        with pytest.raises(asyncio.CancelledError):
            await turn
        slot.close()
        await svc.shutdown()
    assert (await svc.get(task.id)).summary == "earlier"
    await db.dispose()


# ---------------------------------------------------------------- idle agents


def test_idle_agent_is_stopped_and_a_message_starts_a_new_one(make_client):
    c = make_client(agent_idle_min=0.5 / 60)
    task = new_task(c).json()["id"]
    decide(c, pending(c, task)["id"], "approve", "cid-1")
    wait_for(lambda: get(c, task)["needs_you_reason"] == "review")
    wait_for(lambda: task not in c.app.state.tasks._runners, timeout=10)
    assert get(c, task)["needs_you_reason"] == "review"  # only the process is gone
    assert (worktree(c, task) / "notes.md").exists()

    c.post(f"/v1/tasks/{task}/messages", headers=c.hdr, json={"text": "env"})
    wait_for(lambda: len(events(c, task, "task.report")) == 2)


def test_idle_limit_never_stops_an_agent_that_waits_for_an_answer(make_client):
    c = make_client(agent_idle_min=0.2 / 60)
    task = new_task(c).json()["id"]
    card = pending(c, task)
    c.portal.call(asyncio.sleep, 1)
    assert runner_alive(c, task)
    assert decide(c, card["id"], "approve", "cid-1").status_code == 200


def test_idle_limit_zero_keeps_agents(make_client):
    c = make_client(agent_idle_min=0)
    task = new_task(c).json()["id"]
    decide(c, pending(c, task)["id"], "approve", "cid-1")
    wait_for(lambda: get(c, task)["needs_you_reason"] == "review")
    wait_for(lambda: not c.app.state.tasks._turns.get(task))
    assert c.app.state.tasks._idle == {} and runner_alive(c, task)


# ---------------------------------------------------------------- the slot itself


async def test_slot_is_never_given_back_twice():
    places = asyncio.Semaphore(1)
    slot = _TurnSlot(places)
    slot.acquire()
    assert await slot.wait() and slot.held and places._value == 0
    slot.pause()
    slot.pause()
    assert places._value == 1
    slot.resume()
    assert await slot.wait() and places._value == 1  # one request is still open
    slot.resume()
    assert await slot.wait() and slot.held and places._value == 0
    slot.close()
    slot.close()
    assert places._value == 1
    slot.pause()
    slot.resume()
    assert await slot.wait() and not slot.held and places._value == 1


@pytest.mark.parametrize("stop", ["pause", "close"])
async def test_place_handed_over_while_the_slot_stops_waiting_is_not_lost(stop: str):
    places = asyncio.Semaphore(1)
    first, second = _TurnSlot(places), _TurnSlot(places)
    first.acquire()
    await first.wait()
    second.acquire()
    assert not await second.wait(timeout=0)
    first.close()  # hands the place to `second`, whose task has not run yet
    getattr(second, stop)()
    await asyncio.sleep(0.01)
    assert not second.held and places._value == 1


async def test_a_new_request_ends_the_wait_for_a_place():
    places = asyncio.Semaphore(1)
    busy, slot = _TurnSlot(places), _TurnSlot(places)
    busy.acquire()
    await busy.wait()
    slot.pause()
    slot.resume()
    waiting = asyncio.create_task(slot.wait())
    await asyncio.sleep(0)
    slot.pause()
    assert await asyncio.wait_for(waiting, 1)
    busy.close()
    await asyncio.sleep(0.01)
    assert places._value == 1


# ---------------------------------------------------------------- many turns at once


class FakeRunner:
    """An agent without a process: works, asks (one or two requests), and sometimes dies."""

    rng: random.Random
    full: asyncio.Event  # set once every slot is in use at the same time
    limit = 0
    working = 0
    most = 0

    def __init__(self, *, task_id: str, agent, gate, **_: object) -> None:  # type: ignore[no-untyped-def]
        self.task_id, self.agent, self.gate = task_id, agent, gate
        self.alive = False
        self.mode_lost = False
        self.session_id = "s"
        self.usage = UsageMeter()
        self.asks: set[asyncio.Task[str]] = set()
        self.gone = asyncio.Event()

    async def start(self) -> None:
        await asyncio.sleep(0)
        self.alive = True

    async def _work(self) -> None:
        cls = type(self)
        cls.working += 1
        cls.most = max(cls.most, cls.working)
        if cls.working >= cls.limit:
            cls.full.set()
        try:
            # The first ones wait for each other, so that all slots are used on a slow computer too.
            await asyncio.wait_for(cls.full.wait(), 20)
            await asyncio.sleep(self.rng.random() * 0.04)
        finally:
            cls.working -= 1

    async def _turn(self) -> str:
        for _ in range(self.rng.randint(0, 3)):
            await self._work()
            asks = {
                asyncio.create_task(self.gate.request(self.task_id, ToolCallUpdate(tool_call_id="t"), []))
                for _ in range(self.rng.randint(1, 2))
            }
            self.asks |= asks
            if self.rng.random() < 0.1:
                await asyncio.sleep(0)
                next(iter(asks)).cancel()  # the agent withdraws a request and goes on
            answers = await asyncio.gather(*asks, return_exceptions=True)
            if any(isinstance(a, asyncio.CancelledError) for a in answers):
                return "end_turn"  # nothing tells an agent that withdrew a request to wait for a slot
            if self.rng.random() < 0.05:
                self.alive = False
                raise ConnectionError("died")
        return self.rng.choice(["end_turn", "end_turn", "end_turn", "refusal"])

    async def prompt(self, _text: str) -> str:
        turn = asyncio.create_task(self._turn())
        gone = asyncio.create_task(self.gone.wait())
        try:
            await asyncio.wait({turn, gone}, return_when=asyncio.FIRST_COMPLETED)
            if not turn.done():
                raise ConnectionError("stopped")
            return turn.result()
        finally:
            turn.cancel()
            gone.cancel()

    def take_summary(self) -> str:
        return "report"

    async def wait_exit(self, _timeout: float) -> int:
        return 1

    async def cancel(self) -> None:
        return None

    async def stop(self) -> None:
        self.alive = False
        self.gone.set()
        for ask in self.asks:
            ask.cancel()


class RandomGate:
    def __init__(self, rng: random.Random) -> None:
        self.rng = rng

    async def request(self, task_id, tool_call, options):  # type: ignore[no-untyped-def]
        await asyncio.sleep(self.rng.random() * 0.01)
        if self.rng.random() < 0.03:
            raise RuntimeError("the gate failed")
        return self.rng.choice(["approve", "deny"])

    async def release(self, task_id: str) -> None:
        return None


class NoWorktrees:
    def __init__(self, path: Path) -> None:
        self.path = path

    async def check_repo(self, repo: str) -> None:
        return None

    async def create(self, task_id: str, repo: str) -> SimpleNamespace:
        return SimpleNamespace(branch="b", path=self.path, base_commit="c")

    async def has_changes(self, path: Path, base: str | None) -> bool:
        return True


@pytest.mark.parametrize("seed", [1, 2, 3])
async def test_after_200_random_turns_every_slot_is_free(tmp_path: Path, monkeypatch, seed: int):
    limit = 3
    rng = random.Random(seed)
    settings = Settings(agents={"fake": fake_agent()}, repos={"test": tmp_path}, max_parallel_tasks=limit)
    await asyncio.to_thread(upgrade_head, settings.database_url)
    monkeypatch.setattr(service_module, "AcpRunner", FakeRunner)
    FakeRunner.rng, FakeRunner.working, FakeRunner.most = rng, 0, 0
    FakeRunner.full, FakeRunner.limit = asyncio.Event(), limit
    db = Database(settings.database_url)
    svc = TaskService(settings, db, EventLog(db, EventBus()), worktrees=NoWorktrees(tmp_path),
                      gate=RandomGate(rng))

    async def one_task(n: int) -> int:
        task = await svc.start(NewTaskRequest(title=f"T{n}", prompt="go", agent="fake", repo="test"))
        turns = 1
        while turns < 10:
            await asyncio.sleep(rng.random() * 0.02)
            if rng.random() < 0.1:
                await svc.mark_done(task.id)
            await svc.send(task.id, "more")
            turns += 1
        if n % 4 == 0:
            await svc.cancel(task.id)
        return turns

    with capture_logs() as logs:
        turns = sum(await asyncio.gather(*(one_task(n) for n in range(20))))
        assert turns == 200
        while running := [t for turns_ in svc._turns.values() for t in turns_]:
            await asyncio.wait(running, timeout=30)
        await asyncio.sleep(0.01)
    assert len([e for e in logs if e["event"] == "turn_ended"]) == 200
    assert not [e for e in logs if e["event"] in ("turn_crashed", "queued_label_failed")]
    assert svc._slots._value == limit
    assert FakeRunner.most == limit  # all slots were in use, and never more
    assert len([e for e in logs if e["event"] == "turn_queued"]) > 0
    assert svc._prompting == {} and not svc._asking
    async with db.session() as s:
        tasks = await TaskRepo(s).list(limit=100)
    assert len(tasks) == 20 and not [t for t in tasks if t.summary == QUEUED or t.state == TaskState.WORKING]
    await svc.shutdown()
    assert svc._slots._value == limit
    await db.dispose()
