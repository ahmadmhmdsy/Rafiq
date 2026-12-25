"""B4: agent registry, worktrees, ACP runner and the task routes, driven with tests/fake_agent.py."""

from __future__ import annotations

import asyncio
import json
import subprocess
import sys
import time
from pathlib import Path

import pytest
from acp.schema import PermissionOption, ToolCallUpdate
from fastapi.testclient import TestClient
from structlog.testing import capture_logs

from rafiq.agents import DenyAllGate, agent_env, choose_outcome
from rafiq.agents import service as service_module
from rafiq.agents.runner import AcpRunner, _Client
from rafiq.agents.service import QUEUED, RESTARTED, STOPPED_EARLY
from rafiq.agents.worktrees import cap_diff, parse_diff
from rafiq.app import create_app
from rafiq.config import AgentConfig, Settings
from rafiq.contracts.models import DiffFile, TaskState
from rafiq.db import Database, TaskRepo
from rafiq.db.migrate import upgrade_head

FAKE_AGENT = Path(__file__).with_name("fake_agent.py")
GIT_ID = ["-c", "user.name=Test", "-c", "user.email=test@example.invalid"]


def git(repo: Path, *args: str) -> str:
    return subprocess.run(
        ["git", *GIT_ID, *args], cwd=repo, check=True, capture_output=True, text=True, encoding="utf-8"
    ).stdout


@pytest.fixture
def repo(tmp_path: Path) -> Path:
    path = tmp_path / "test repo"
    path.mkdir()
    git(path, "init", "-q", "-b", "main")
    (path / "README.md").write_text("hello\n", encoding="utf-8")
    git(path, "add", "README.md")
    git(path, "commit", "-q", "-m", "init")
    return path


def fake_agent(**kw) -> AgentConfig:
    return AgentConfig(
        name="Fake", command=sys.executable, args=[str(FAKE_AGENT)], session_mode="default", **kw
    )


def settings_for(repo: Path, **kw) -> Settings:
    agents = kw.pop("agents", None) or {"fake": fake_agent()}
    return Settings(agents=agents, repos={"test": repo}, **kw)


class ApproveGate:
    def __init__(self) -> None:
        self.calls: list[tuple[str, list[str]]] = []
        self.tool_calls: list = []

    async def request(self, task_id, tool_call, options):  # type: ignore[no-untyped-def]
        self.calls.append((tool_call.title, [o.kind for o in options]))
        self.tool_calls.append(tool_call)
        return "approve"


def _pair(c: TestClient) -> dict[str, str]:
    issued = c.portal.call(c.app.state.pairing.issue_code, "http://pc.test:8787")
    r = c.post("/v1/pair", json={"code": issued.code, "device_name": "test", "platform": "android"})
    return {"Authorization": f"Bearer {r.json()['token']}"}


@pytest.fixture
def make_client(repo: Path):
    clients = []

    def make(**kw):
        c = TestClient(create_app(settings_for(repo, **kw)))
        c.__enter__()
        c.hdr = _pair(c)
        clients.append(c)
        return c

    yield make
    for c in clients:
        c.__exit__(None, None, None)


def new_task(c: TestClient, prompt: str = "please edit", repo: str = "test", agent: str = "fake"):
    return c.post(
        "/v1/tasks", headers=c.hdr, json={"title": "T", "prompt": prompt, "agent": agent, "repo": repo}
    )


def wait_state(c: TestClient, task_id: str, *states: str, timeout: float = 30) -> dict:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        task = c.get(f"/v1/tasks/{task_id}", headers=c.hdr).json()
        if task["state"] in states:
            return task
        time.sleep(0.05)
    raise AssertionError(f"task stayed {task['state']} (wanted {states}): {task}")


def wait_for(cond, timeout: float = 30) -> None:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if cond():
            return
        time.sleep(0.05)
    raise AssertionError("condition not met in time")


def events(c: TestClient, task_id: str, kind: str | None = None) -> list[dict]:
    evs = c.get(f"/v1/tasks/{task_id}/events", headers=c.hdr).json()
    return [e for e in evs if kind is None or e["kind"] == kind]


def runner_alive(c: TestClient, task_id: str) -> bool:
    r = c.app.state.tasks._runners.get(task_id)
    return r is not None and r.alive


# ---------------------------------------------------------------- end to end


def test_approved_edit_goes_to_review_with_diff(make_client, repo: Path):
    c = make_client()
    gate = ApproveGate()
    c.app.state.tasks.gate = gate
    r = new_task(c)
    assert r.status_code == 200, r.text
    task = r.json()
    assert task["state"] == "working" and task["branch"] == f"rafiq/{task['id']}"

    task = wait_state(c, task["id"], "needs_you")
    assert task["needs_you_reason"] == "review"
    assert task["summary"] == "I wrote notes.md."
    # The gate saw the always options, the runner picked allow_once.
    assert gate.calls == [("Edit notes.md", ["allow_always", "allow_once", "reject_once"])]

    out = events(c, task["id"], "task.output")
    text = "".join(e["data"]["text"] for e in out if e["data"]["part"] == "text")
    assert text.startswith("Hello world")
    assert any(e["data"]["part"] == "plan" and "Edit notes.md" in e["data"]["text"] for e in out)
    tools = events(c, task["id"], "task.tool_call")
    assert tools[0]["data"] == {
        "tool_call_id": "t1",
        "title": "Edit notes.md",
        "kind": "edit",
        "status": "pending",
    }
    assert tools[-1]["data"]["status"] == "completed"
    reports = events(c, task["id"], "task.report")
    assert [e["data"]["summary"] for e in reports] == ["I wrote notes.md."]

    diff = c.get(f"/v1/tasks/{task['id']}/diff", headers=c.hdr).json()
    assert diff["truncated"] is False
    assert [(f["path"], f["status"], f["additions"]) for f in diff["files"]] == [("notes.md", "added", 1)]
    assert "+written (once)" in diff["files"][0]["patch"]

    # The work happened in the worktree only: the main checkout is untouched.
    assert not (repo / "notes.md").exists()
    assert git(repo, "status", "--porcelain") == ""
    wt = Path(c.app.state.settings.data_dir) / "worktrees" / task["id"]
    assert (wt / "notes.md").read_text(encoding="utf-8") == "written (once)\n"


def test_bare_permission_request_reaches_gate_with_tool_details(make_client):
    c = make_client()
    gate = ApproveGate()
    c.app.state.tasks.gate = gate
    task = wait_state(c, new_task(c, "bare").json()["id"], "needs_you")
    [tc] = gate.tool_calls
    assert (tc.tool_call_id, tc.title, tc.kind) == ("t1", "Edit notes.md", "edit")
    wt = Path(c.app.state.settings.data_dir) / "worktrees" / task["id"]
    assert [Path(loc.path) for loc in tc.locations] == [wt / "notes.md"]
    assert tc.raw_input == {"path": "notes.md"}


def test_denied_edit_is_done_with_empty_diff(make_client, repo: Path):
    c = make_client()  # session mode "default" makes the agent ask; this gate denies
    c.app.state.tasks.gate = DenyAllGate()
    task = new_task(c).json()
    task = wait_state(c, task["id"], "done")
    assert task["summary"] == "Permission denied, I left notes.md alone."
    diff = c.get(f"/v1/tasks/{task['id']}/diff", headers=c.hdr).json()
    assert diff == {"task_id": task["id"], "files": [], "truncated": False}
    assert events(c, task["id"], "task.tool_call")[-1]["data"]["status"] == "failed"
    wait_for(lambda: not runner_alive(c, task["id"]))  # done: process stopped


def test_follow_up_message_and_mark_done(make_client):
    c = make_client()
    c.app.state.tasks.gate = ApproveGate()
    task = new_task(c).json()
    wait_state(c, task["id"], "needs_you")
    r = c.post(f"/v1/tasks/{task['id']}/messages", headers=c.hdr, json={"text": "env"})
    assert r.status_code == 202
    wait_for(lambda: len(events(c, task["id"], "task.report")) == 2)
    task = wait_state(c, task["id"], "needs_you")  # notes.md still uncommitted → review
    r = c.post(f"/v1/tasks/{task['id']}/done", headers=c.hdr)
    assert r.status_code == 200 and r.json()["state"] == "done"
    assert not runner_alive(c, task["id"])


def test_killed_agent_blocks_task_with_notice(make_client):
    c = make_client()
    task = new_task(c, "hang").json()
    wait_for(lambda: runner_alive(c, task["id"]))
    wait_for(lambda: events(c, task["id"], "task.output"))
    c.app.state.tasks._runners[task["id"]].proc.kill()
    task = wait_state(c, task["id"], "blocked")
    assert "stopped unexpectedly" in task["needs_you_reason"]
    notices = events(c, task["id"], "server.notice")
    assert notices and notices[-1]["data"]["level"] == "error"


def test_agent_crash_mid_turn_blocks(make_client):
    c = make_client()
    task = wait_state(c, new_task(c, "die").json()["id"], "blocked")
    assert "exit code 3" in task["needs_you_reason"]


def test_stopped_task_continues_with_a_message(make_client):
    """The app's Continue button on a blocked task: a message starts a new agent process."""
    c = make_client()
    c.app.state.tasks.gate = ApproveGate()
    task = wait_state(c, new_task(c, "die").json()["id"], "blocked")
    assert task["branch"]  # the app offers Continue only when the task has a branch
    r = c.post(f"/v1/tasks/{task['id']}/messages", headers=c.hdr, json={"text": "go on"})
    assert r.status_code == 202
    task = wait_state(c, task["id"], "needs_you")
    assert task["needs_you_reason"] == "review"
    states = [e["data"]["task"]["state"] for e in events(c, task["id"], "task.updated")]
    assert states[states.index("blocked") + 1] == "working"


def test_stopped_task_can_be_cancelled(make_client):
    c = make_client()
    task = wait_state(c, new_task(c, "die").json()["id"], "blocked")
    r = c.post(f"/v1/tasks/{task['id']}/cancel", headers=c.hdr)
    assert r.status_code == 200 and r.json()["state"] == "cancelled"


def test_reasons_the_app_translates_keep_their_wording(make_client):
    """android/.../domain/TaskStopReason.kt knows these sentences. Change both together."""
    c = make_client()
    crashed = wait_state(c, new_task(c, "die").json()["id"], "blocked")
    assert crashed["needs_you_reason"] == "The agent stopped unexpectedly (exit code 3)."
    assert RESTARTED == "Server restarted while the agent was working."
    c = make_client(agents={"fake": AgentConfig(name="Nope", command="rafiq-no-such-agent-xyz")})
    missing = wait_state(c, new_task(c).json()["id"], "blocked")
    assert missing["needs_you_reason"] == "Agent command not found: rafiq-no-such-agent-xyz"


def test_missing_command_blocks(make_client):
    c = make_client(agents={"fake": AgentConfig(name="Nope", command="rafiq-no-such-agent-xyz")})
    agents = c.get("/v1/agents", headers=c.hdr).json()
    assert agents == [{"id": "fake", "name": "Nope", "available": False}]
    task = wait_state(c, new_task(c).json()["id"], "blocked")
    assert "not found" in task["needs_you_reason"]
    assert events(c, task["id"], "server.notice")


def test_session_mode_not_offered_blocks(make_client):
    c = make_client(agents={"fake": fake_agent().model_copy(update={"session_mode": "plan"})})
    task = wait_state(c, new_task(c).json()["id"], "blocked")
    assert "session mode 'plan'" in task["needs_you_reason"]


def test_cancel_during_start_kills_agent(make_client, tmp_path: Path):
    pid_file = tmp_path / "agent.pid"
    c = make_client(agents={"fake": fake_agent(env={
        "FAKE_AGENT_SLOW_INIT": "30",
        "FAKE_AGENT_PID_FILE": str(pid_file),
    })})
    task = new_task(c).json()
    wait_for(lambda: pid_file.exists() and pid_file.read_text(encoding="utf-8").strip())
    wait_for(lambda: c.app.state.tasks.starting.get(task["id"]) is not None)
    runner = c.app.state.tasks.starting[task["id"]]
    wait_for(lambda: runner.proc is not None)
    proc = runner.proc

    with capture_logs() as logs:
        r = c.post(f"/v1/tasks/{task['id']}/cancel", headers=c.hdr)
    assert r.status_code == 200 and r.json()["state"] == "cancelled"
    wait_for(lambda: proc.returncode is not None, timeout=5)
    assert task["id"] not in c.app.state.tasks._runners
    assert task["id"] not in c.app.state.tasks.starting
    running = c.portal.call(asyncio.all_tasks)
    assert not [t for t in running if t.get_name().startswith("rafiq-updates-")]
    entry = next(e for e in logs if e["event"] == "agent_start_cancelled")
    assert entry["task_id"] == task["id"]


def test_mode_refused_at_start_blocks(make_client):
    c = make_client(agents={"fake": fake_agent(env={"FAKE_AGENT_REFUSE_MODE": "1"})})
    with capture_logs() as logs:
        task = wait_state(c, new_task(c).json()["id"], "blocked")
    assert task["needs_you_reason"] == "Agent refused session mode 'default'"
    wt = Path(c.app.state.settings.data_dir) / "worktrees" / task["id"]
    assert not (wt / "notes.md").exists()
    entry = next(e for e in logs if e["event"] == "mode_force_failed")
    assert entry["task_id"] == task["id"] and entry.get("exc_info")


def test_agent_start_failure_is_logged(make_client):
    c = make_client(agents={"fake": fake_agent(env={"FAKE_AGENT_FAIL_INIT": "1"})})
    with capture_logs() as logs:
        task = wait_state(c, new_task(c).json()["id"], "blocked")
    assert task["needs_you_reason"] == (
        f"Agent failed to start (RequestError); see logs/agents/{task['id']}.log"
    )
    entry = next(e for e in logs if e["event"] == "agent_start_failed")
    assert entry["task_id"] == task["id"] and entry["agent"] == "Fake"
    assert entry.get("exc_info") or "exception" in entry


def test_mode_drift_is_restored_and_permission_still_asks(make_client):
    c = make_client()
    gate = ApproveGate()
    c.app.state.tasks.gate = gate
    with capture_logs() as logs:
        task = wait_state(c, new_task(c, "drift").json()["id"], "needs_you")
    assert gate.calls == [("Edit notes.md", ["allow_always", "allow_once", "reject_once"])]
    wt = Path(c.app.state.settings.data_dir) / "worktrees" / task["id"]
    assert (wt / "notes.md").read_text(encoding="utf-8") == "written (once)\n"
    names = [e["event"] for e in logs]
    assert names.count("mode_drift_detected") + names.count("mode_restored") >= 2
    assert names.index("mode_drift_detected") < names.index("mode_restored")
    notices = events(c, task["id"], "server.notice")
    assert any("switched it back to 'default'" in n["data"]["text"] and n["data"]["level"] == "warn"
               for n in notices)


def test_mode_drift_that_cannot_be_restored_blocks(make_client):
    c = make_client(agents={"fake": fake_agent(env={"FAKE_AGENT_REFUSE_MODE": "after_start"})})
    gate = ApproveGate()
    c.app.state.tasks.gate = gate
    with capture_logs() as logs:
        task = wait_state(c, new_task(c, "drift").json()["id"], "blocked")
    assert task["needs_you_reason"] == "Agent left the approval mode and could not be switched back"
    assert gate.calls == []
    wt = Path(c.app.state.settings.data_dir) / "worktrees" / task["id"]
    assert not (wt / "notes.md").exists()
    notices = events(c, task["id"], "server.notice")
    assert any(n["data"]["level"] == "error" and "could not be switched back" in n["data"]["text"]
               for n in notices)
    assert not any("switched it back to" in n["data"]["text"] for n in notices)
    entry = next(e for e in logs if e["event"] == "mode_restore_failed")
    assert entry["task_id"] == task["id"] and entry.get("exc_info")


async def test_permission_denied_while_mode_drift_logs(tmp_path: Path):
    gate = ApproveGate()

    async def emit(kind: str, data: dict) -> None:
        return None

    runner = AcpRunner(task_id="t-drift", agent=fake_agent(), cwd=tmp_path, env={},
                       log_path=tmp_path / "agent.log", emit=emit, gate=gate)
    runner.mode_drift = True
    with capture_logs() as logs:
        resp = await _Client(runner).request_permission(
            session_id="s1",
            tool_call=ToolCallUpdate(tool_call_id="t1", title="Edit notes.md", kind="edit"),
            options=[
                PermissionOption(option_id="always", name="Always", kind="allow_always"),
                PermissionOption(option_id="no", name="Reject", kind="reject_once"),
            ],
        )
    assert gate.calls == []
    assert resp.outcome.option_id == "no"
    entry = next(e for e in logs if e["event"] == "permission_denied_mode_drift")
    assert entry["task_id"] == "t-drift" and entry["wanted"] == "default"


async def test_wait_turns_logs_cancel_timeout(monkeypatch):
    async def stubborn() -> None:
        try:
            await asyncio.sleep(60)
        except asyncio.CancelledError:
            await asyncio.sleep(60)

    task = asyncio.create_task(stubborn())
    await asyncio.sleep(0)  # let it enter the try block
    task.cancel()
    await asyncio.sleep(0)  # deliver the cancellation: it swallows it and sleeps again
    monkeypatch.setattr(service_module, "CANCEL_WAIT_S", 0.05)
    svc = object.__new__(service_module.TaskService)
    try:
        with capture_logs() as logs:
            await svc._wait_turns([task], "task_stubborn")
    finally:
        task.cancel()
        await asyncio.gather(task, return_exceptions=True)
    entry = next(e for e in logs if e["event"] == "turn_cancel_timeout")
    assert entry["task_id"] == "task_stubborn" and entry["pending"] == 1


def test_turn_started_and_ended_are_logged(make_client):
    c = make_client()
    with capture_logs() as logs:
        task = new_task(c, "env").json()
        wait_state(c, task["id"], "done")
    started = [e for e in logs if e["event"] == "turn_started" and e.get("task_id") == task["id"]]
    ended = [e for e in logs if e["event"] == "turn_ended" and e.get("task_id") == task["id"]]
    assert started and ended
    assert started[0]["queued"] is False
    assert isinstance(started[0]["waited_seconds"], float) and started[0]["waited_seconds"] >= 0
    assert ended[-1]["stop_reason"] == "end_turn"
    assert ended[-1]["queued"] is False
    assert isinstance(ended[-1]["seconds"], float) and ended[-1]["seconds"] >= 0
    assert not [e for e in logs if e["event"] == "turn_queued" and e.get("task_id") == task["id"]]


class FakeClock:
    """A controllable monotonic clock: tests advance it instead of sleeping."""

    def __init__(self, start: float = 1000.0) -> None:
        self.now = start

    def __call__(self) -> float:
        return self.now


def _task_logs(logs: list[dict], event: str, task_id: str) -> list[dict]:
    return [e for e in logs if e["event"] == event and e.get("task_id") == task_id]


def test_queued_turn_logs_queue_wait_separately_from_execution_seconds(make_client, monkeypatch):
    clock = FakeClock()
    monkeypatch.setattr(service_module, "monotonic", clock, raising=False)
    c = make_client(max_parallel_tasks=1)
    with capture_logs() as logs:
        first = new_task(c, "hang").json()
        wait_for(lambda: runner_alive(c, first["id"]))
        second = new_task(c, "hang").json()
        wait_for(lambda: c.get(f"/v1/tasks/{second['id']}", headers=c.hdr).json()["summary"] == QUEUED)

        # Queued and waiting: the turn has not started yet.
        assert len(_task_logs(logs, "turn_queued", second["id"])) == 1
        assert _task_logs(logs, "turn_started", second["id"]) == []
        clock.now += 5.0  # simulated time spent waiting for the slot
        assert c.post(f"/v1/tasks/{first['id']}/cancel", headers=c.hdr).status_code == 200
        wait_for(lambda: runner_alive(c, second["id"]))
        clock.now += 2.0  # simulated execution time
        assert c.post(f"/v1/tasks/{second['id']}/cancel", headers=c.hdr).status_code == 200
        wait_for(lambda: _task_logs(logs, "turn_ended", second["id"]))

    queued = _task_logs(logs, "turn_queued", second["id"])
    started = _task_logs(logs, "turn_started", second["id"])
    ended = _task_logs(logs, "turn_ended", second["id"])
    assert len(queued) == 1 and len(started) == 1 and len(ended) == 1
    assert started[0]["queued"] is True
    assert started[0]["waited_seconds"] == 5.0
    assert ended[0]["queued"] is True
    assert ended[0]["stop_reason"] == "cancelled"
    assert ended[0]["seconds"] == 2.0  # execution only, not the 7 s wall time
    # The turn that held the slot was never queued.
    first_started = _task_logs(logs, "turn_started", first["id"])
    assert first_started and first_started[0]["queued"] is False
    assert _task_logs(logs, "turn_queued", first["id"]) == []
    # queued -> started -> ended, in that order
    positions = {id(entry): index for index, entry in enumerate(logs)}
    assert positions[id(queued[0])] < positions[id(started[0])] < positions[id(ended[0])]


def test_queued_turn_cancelled_before_execution_logs_closure(make_client, monkeypatch):
    clock = FakeClock()
    monkeypatch.setattr(service_module, "monotonic", clock, raising=False)
    c = make_client(max_parallel_tasks=1)
    with capture_logs() as logs:
        first = new_task(c, "hang").json()
        wait_for(lambda: runner_alive(c, first["id"]))
        second = new_task(c, "hang").json()
        wait_for(lambda: c.get(f"/v1/tasks/{second['id']}", headers=c.hdr).json()["summary"] == QUEUED)
        clock.now += 3.0
        r = c.post(f"/v1/tasks/{second['id']}/cancel", headers=c.hdr)
        assert r.status_code == 200 and r.json()["state"] == "cancelled"
        wait_for(lambda: _task_logs(logs, "turn_ended", second["id"]))
        c.post(f"/v1/tasks/{first['id']}/cancel", headers=c.hdr)

    queued = _task_logs(logs, "turn_queued", second["id"])
    started = _task_logs(logs, "turn_started", second["id"])
    ended = _task_logs(logs, "turn_ended", second["id"])
    assert len(queued) == 1 and started == []
    assert len(ended) == 1
    assert ended[0]["stop_reason"] == "cancelled"
    assert ended[0]["queued"] is True
    assert ended[0]["seconds"] is None
    assert not runner_alive(c, second["id"])


def test_queued_turn_closed_by_shutdown_logs_server_restarted(make_client, monkeypatch):
    clock = FakeClock()
    monkeypatch.setattr(service_module, "monotonic", clock, raising=False)
    c = make_client(max_parallel_tasks=1)
    with capture_logs() as logs:
        first = new_task(c, "hang").json()
        wait_for(lambda: runner_alive(c, first["id"]))
        second = new_task(c, "hang").json()
        wait_for(lambda: c.get(f"/v1/tasks/{second['id']}", headers=c.hdr).json()["summary"] == QUEUED)
        c.portal.call(c.app.state.tasks.shutdown)
        wait_for(lambda: _task_logs(logs, "turn_ended", second["id"]))

    started = _task_logs(logs, "turn_started", second["id"])
    ended = _task_logs(logs, "turn_ended", second["id"])
    assert started == []
    assert len(ended) == 1
    assert ended[0]["stop_reason"] == "server_restarted"
    assert ended[0]["queued"] is True
    assert ended[0]["seconds"] is None


def test_refusal_fails(make_client):
    c = make_client()
    task = wait_state(c, new_task(c, "refuse").json()["id"], "failed")
    assert task["summary"] == "I can't do that."


@pytest.mark.parametrize("extra", ["", " edit"])
@pytest.mark.parametrize("reason", ["max_tokens", "max_turn_requests"])
def test_limit_shows_that_the_agent_stopped_early(make_client, reason, extra):
    c = make_client()
    task_id = new_task(c, reason + extra).json()["id"]
    task = wait_state(c, task_id, "needs_you", "done")
    assert (task["state"], task["needs_you_reason"]) == ("needs_you", "review")
    assert STOPPED_EARLY == "The agent stopped early: it reached its limit."
    assert task["summary"] == f"{STOPPED_EARLY}\n\nI got halfway."
    # The report stays the agent's own words; the notice is what the app shows on the task's page.
    assert [e["data"]["summary"] for e in events(c, task_id, "task.report")] == ["I got halfway."]
    notices = [e["data"] for e in events(c, task_id, "server.notice")]
    assert notices == [{"level": "warn", "text": f"T: {STOPPED_EARLY}"}]
    diff = c.get(f"/v1/tasks/{task_id}/diff", headers=c.hdr).json()
    assert [f["path"] for f in diff["files"]] == (["notes.md"] if extra else [])
    assert runner_alive(c, task_id)


@pytest.mark.parametrize("reason", ["max_tokens", "max_turn_requests"])
def test_a_message_continues_the_session_that_stopped_early(make_client, reason):
    c = make_client()
    c.app.state.tasks.gate = ApproveGate()
    task_id = new_task(c, reason).json()["id"]
    wait_state(c, task_id, "needs_you", "done")
    runner = c.app.state.tasks._runners[task_id]
    session = runner.session_id
    r = c.post(f"/v1/tasks/{task_id}/messages", headers=c.hdr, json={"text": "go on"})
    assert r.status_code == 202
    wait_for(lambda: c.get(f"/v1/tasks/{task_id}", headers=c.hdr).json()["summary"] == "I wrote notes.md.")
    assert c.app.state.tasks._runners[task_id] is runner and runner.alive and runner.session_id == session
    # While the agent works again, the task no longer says that it stopped.
    updates = [e["data"]["task"] for e in events(c, task_id, "task.updated")]
    after = updates[[u["state"] for u in updates].index("needs_you") + 1:]
    assert [(u["state"], u["summary"]) for u in after] == [
        ("working", "I got halfway."), ("needs_you", "I wrote notes.md."),
    ]


def test_stopped_early_without_or_with_a_very_long_answer(make_client):
    c = make_client()
    silent = wait_state(c, new_task(c, "max_tokens silent").json()["id"], "needs_you", "done")
    assert silent["summary"] == STOPPED_EARLY
    long = wait_state(c, new_task(c, "max_tokens long").json()["id"], "needs_you", "done")
    assert long["summary"].startswith(f"{STOPPED_EARLY}\n\nxxx") and len(long["summary"]) == 4000


def test_cancel_running_task(make_client):
    c = make_client()
    task = new_task(c, "hang").json()
    wait_for(lambda: runner_alive(c, task["id"]))
    r = c.post(f"/v1/tasks/{task['id']}/cancel", headers=c.hdr)
    assert r.status_code == 200 and r.json()["state"] == "cancelled"
    assert not runner_alive(c, task["id"])
    again = c.post(f"/v1/tasks/{task['id']}/cancel", headers=c.hdr)
    assert again.status_code == 409 and again.json()["error"]["code"] == "conflict"
    msg = c.post(f"/v1/tasks/{task['id']}/messages", headers=c.hdr, json={"text": "more"})
    assert msg.status_code == 409


def test_extra_tasks_wait_queued(make_client):
    c = make_client(max_parallel_tasks=1)
    with capture_logs() as logs:
        first = new_task(c, "hang").json()
        wait_for(lambda: runner_alive(c, first["id"]))
        second = new_task(c, "hang").json()
        wait_for(lambda: c.get(f"/v1/tasks/{second['id']}", headers=c.hdr).json()["summary"] == QUEUED)
        assert c.get(f"/v1/tasks/{second['id']}", headers=c.hdr).json()["state"] == "working"
        assert not runner_alive(c, second["id"])
        # Waiting on the slot is logged before the turn starts.
        assert len(_task_logs(logs, "turn_queued", second["id"])) == 1
        assert _task_logs(logs, "turn_started", second["id"]) == []
        c.post(f"/v1/tasks/{first['id']}/cancel", headers=c.hdr)
        wait_for(lambda: runner_alive(c, second["id"]))  # the slot freed up
        wait_for(lambda: _task_logs(logs, "turn_started", second["id"]))
        assert c.get(f"/v1/tasks/{second['id']}", headers=c.hdr).json()["summary"] is None
        c.post(f"/v1/tasks/{second['id']}/cancel", headers=c.hdr)
        wait_for(lambda: _task_logs(logs, "turn_ended", second["id"]))
    queued = _task_logs(logs, "turn_queued", second["id"])
    started = _task_logs(logs, "turn_started", second["id"])
    ended = _task_logs(logs, "turn_ended", second["id"])
    assert len(queued) == len(started) == len(ended) == 1
    assert started[0]["queued"] is True
    assert _task_logs(logs, "turn_queued", first["id"]) == []
    positions = {id(entry): index for index, entry in enumerate(logs)}
    assert positions[id(queued[0])] < positions[id(started[0])] < positions[id(ended[0])]


def test_output_is_throttled(make_client):
    c = make_client()
    task = wait_state(c, new_task(c, "many").json()["id"], "done")
    out = [e["data"] for e in events(c, task["id"], "task.output")]
    assert "".join(d["text"] for d in out) == "".join(f"c{i} " for i in range(40))
    assert len({d["part_id"] for d in out}) == 1  # one contiguous run of text
    assert len(out) <= 4  # 40 chunks in ~0.5 s, flushed at most twice a second


# ---------------------------------------------------------------- validation and routes


def test_repo_not_in_config_is_invalid(make_client, tmp_path: Path):
    c = make_client()
    r = new_task(c, repo="elsewhere")
    assert r.status_code == 400 and r.json()["error"]["code"] == "invalid"
    assert c.get("/v1/tasks", headers=c.hdr).json() == []


def test_repo_that_is_not_git_is_invalid(tmp_path: Path, repo: Path):
    plain = tmp_path / "plain dir"
    plain.mkdir()
    with TestClient(create_app(Settings(agents={"fake": fake_agent()}, repos={"plain": plain}))) as c:
        hdr = _pair(c)
        r = c.post(
            "/v1/tasks", headers=hdr, json={"title": "T", "prompt": "x", "agent": "fake", "repo": "plain"}
        )
        assert r.status_code == 400 and r.json()["error"]["code"] == "invalid"


def test_unknown_agent_is_invalid(make_client):
    c = make_client()
    r = new_task(c, agent="ghost")
    assert r.status_code == 400 and r.json()["error"]["code"] == "invalid"


def test_routes_need_a_token(make_client):
    c = make_client()
    for method, path in [
        ("get", "/v1/tasks"),
        ("get", "/v1/agents"),
        ("get", "/v1/repos"),
        ("post", "/v1/tasks"),
        ("get", "/v1/tasks/x/diff"),
    ]:
        assert getattr(c, method)(path).status_code == 401, path


def test_agents_repos_and_task_list(make_client, repo: Path):
    c = make_client()
    c.app.state.tasks.gate = DenyAllGate()
    assert c.get("/v1/agents", headers=c.hdr).json() == [{"id": "fake", "name": "Fake", "available": True}]
    assert c.get("/v1/repos", headers=c.hdr).json() == [{"id": "test", "path": str(repo)}]
    task = wait_state(c, new_task(c).json()["id"], "done")
    assert [t["id"] for t in c.get("/v1/tasks", headers=c.hdr).json()] == [task["id"]]
    assert c.get("/v1/tasks?state=working", headers=c.hdr).json() == []
    assert c.get("/v1/tasks/nope", headers=c.hdr).status_code == 404
    assert c.get("/v1/tasks/nope/diff", headers=c.hdr).status_code == 404
    created = events(c, task["id"], "task.created")
    assert len(created) == 1 and created[0]["data"]["task"]["id"] == task["id"]


def test_working_tasks_are_blocked_after_restart(repo: Path):
    settings = settings_for(repo)
    upgrade_head(settings.database_url)

    async def seed() -> str:
        db = Database(settings.database_url)
        async with db.session() as s:
            t = await TaskRepo(s).create(title="left over", agent="fake", repo="test")
        await db.dispose()
        return t.id

    task_id = asyncio.run(seed())
    with capture_logs() as logs:
        with TestClient(create_app(settings)) as c:
            hdr = _pair(c)
            task = c.get(f"/v1/tasks/{task_id}", headers=hdr).json()
            assert task["state"] == TaskState.BLOCKED.value and task["needs_you_reason"] == RESTARTED

    blocked = _task_logs(logs, "task_blocked", task_id)
    ended = _task_logs(logs, "turn_ended", task_id)
    assert len(blocked) == 1 and blocked[0]["reason"] == RESTARTED
    assert len(ended) == 1
    assert ended[0]["stop_reason"] == "server_restarted"
    assert ended[0]["seconds"] is None


# ---------------------------------------------------------------- env allowlist


def test_agent_env_is_an_allowlist():
    environ = {
        "PATH": "p",
        "SystemRoot": "C:\\Windows",
        "USERPROFILE": "u",
        "HOME": "h",
        "DEEPSEEK_API_KEY": "secret-1",
        "GITHUB_TOKEN": "secret-2",
        "OPENAI_API_KEY": "secret-3",
    }
    agent = AgentConfig(name="A", command="a", env_keys=["DEEPSEEK_API_KEY"], env={"FIXED": "1"})
    assert agent_env(agent, environ) == {
        "PATH": "p",
        "SystemRoot": "C:\\Windows",
        "USERPROFILE": "u",
        "HOME": "h",
        "DEEPSEEK_API_KEY": "secret-1",
        "FIXED": "1",
    }


def test_agent_process_gets_only_allowed_env(make_client, monkeypatch):
    monkeypatch.setenv("RAFIQ_TEST_SECRET", "do-not-pass")
    monkeypatch.setenv("RAFIQ_TEST_ALLOWED", "ok")
    c = make_client(agents={"fake": fake_agent(env_keys=["RAFIQ_TEST_ALLOWED"], env={"RAFIQ_FIXED": "1"})})
    task = wait_state(c, new_task(c, "env").json()["id"], "done")
    names = {n.upper() for n in json.loads(task["summary"])}
    assert {"RAFIQ_TEST_ALLOWED", "RAFIQ_FIXED", "PATH"} <= names
    assert "RAFIQ_TEST_SECRET" not in names
    assert not any(n.startswith("RAFIQ_DATA") for n in names)


# ---------------------------------------------------------------- units


def _opts(*kinds: str) -> list[PermissionOption]:
    return [PermissionOption(option_id=f"id-{k}", name=k, kind=k) for k in kinds]


def test_choose_outcome_never_picks_always():
    every = _opts("allow_always", "allow_once", "reject_always", "reject_once")
    assert choose_outcome("approve", every).outcome.option_id == "id-allow_once"
    assert choose_outcome("deny", every).outcome.option_id == "id-reject_once"
    only_always = _opts("allow_always", "reject_always")
    assert choose_outcome("approve", only_always).outcome.outcome == "cancelled"
    assert choose_outcome("deny", only_always).outcome.outcome == "cancelled"


SAMPLE_DIFF = """\
diff --git a/a.txt b/a.txt
index 1..2 100644
--- a/a.txt
+++ b/a.txt
@@ -1,2 +1,2 @@
-old
+new
 same
diff --git a/gone.txt b/gone.txt
deleted file mode 100644
index 3..0
--- a/gone.txt
+++ /dev/null
@@ -1 +0,0 @@
-bye
diff --git a/old name.txt b/new name.txt
similarity index 90%
rename from old name.txt
rename to new name.txt
index 4..5 100644
--- a/old name.txt
+++ b/new name.txt
@@ -1 +1,2 @@
 x
+y
"""


def test_parse_diff():
    files = parse_diff(SAMPLE_DIFF)
    assert [(f.path, f.status, f.additions, f.deletions) for f in files] == [
        ("a.txt", "modified", 1, 1),
        ("gone.txt", "deleted", 0, 1),
        ("new name.txt", "renamed", 1, 0),
    ]
    assert files[0].patch == "@@ -1,2 +1,2 @@\n-old\n+new\n same\n"


def test_diff_cap_truncates():
    big = DiffFile(path="big", status="added", additions=1, deletions=0, patch="@@\n" + "+x\n" * 100)
    small = DiffFile(path="s", status="added", additions=1, deletions=0, patch="@@\n+y\n")
    d = cap_diff("t", [small, big, small], cap=50)
    assert d.truncated is True
    assert [f.path for f in d.files] == ["s", "big"]
    assert len(d.files[1].patch.encode()) <= 50 and d.files[1].patch.endswith("\n")
    assert cap_diff("t", [small], cap=50).truncated is False
