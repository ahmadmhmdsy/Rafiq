"""B5: approval engine with the fake ACP agent."""

# ruff: noqa: F811 - make_client and repo are pytest fixtures imported from test_agents

from __future__ import annotations

import asyncio
import json
import re
import time
from datetime import timedelta
from pathlib import Path

import pytest
from acp.schema import PermissionOption, ToolCallLocation, ToolCallUpdate
from fastapi.testclient import TestClient
from structlog.testing import capture_logs

from rafiq.agents.service import RESTARTED as AGENTS_RESTARTED
from rafiq.app import create_app
from rafiq.approvals import approval_fields
from rafiq.approvals.service import RESTARTED
from rafiq.contracts.models import Approval, TaskState
from rafiq.db import ApprovalRepo, Database, TaskRepo
from rafiq.db.migrate import upgrade_head
from rafiq.db.records import ApprovalOption
from rafiq.db.repos import cut_raw_input
from tests.test_agents import (  # noqa: F401 - make_client and repo are fixtures
    _pair,
    events,
    make_client,
    new_task,
    repo,
    settings_for,
    wait_for,
    wait_state,
)


def pending(c: TestClient, task_id: str) -> dict:
    found: list[dict] = []

    def ready() -> bool:
        r = c.get("/v1/approvals", params={"state": "pending"}, headers=c.hdr)
        found[:] = [a for a in r.json() if a["task_id"] == task_id]
        return bool(found)

    wait_for(ready)
    return found[0]


def decide(c: TestClient, approval_id: str, decision: str, cid: str):
    return c.post(
        f"/v1/approvals/{approval_id}/decision",
        headers=c.hdr,
        json={"decision": decision, "client_decision_id": cid},
    )


def worktree(c: TestClient, task_id: str) -> Path:
    async def get() -> str:
        async with c.app.state.db.session() as s:
            return (await TaskRepo(s).runtime(task_id)).worktree_path

    return Path(c.portal.call(get))


# ---------------------------------------------------------------- end to end


def test_approve_lets_the_edit_through(make_client):
    c = make_client()
    task = new_task(c).json()
    card = pending(c, task["id"])
    Approval.model_validate(card)
    assert card["title"] == "Edit notes.md" and card["kind"] == "edit" and card["agent"] == "fake"
    assert card["locations"][0]["path"].endswith("notes.md")
    assert json.loads(card["raw_input"]) == {"path": "notes.md"}
    t = c.get(f"/v1/tasks/{task['id']}", headers=c.hdr).json()
    assert t["state"] == "needs_you" and t["needs_you_reason"] == "approval"

    r = decide(c, card["id"], "approve", "cid-1")
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["state"] == "approved" and body["decided_by"] and body["decided_by"] != "timeout"

    t = wait_state(c, task["id"], "needs_you")
    wait_for(lambda: c.get(f"/v1/tasks/{task['id']}", headers=c.hdr).json()["needs_you_reason"] == "review")
    assert (worktree(c, task["id"]) / "notes.md").read_text(encoding="utf-8") == "written (once)\n"
    kinds = [e["kind"] for e in events(c, task["id"])]
    assert "approval.requested" in kinds and "approval.resolved" in kinds
    assert kinds.index("approval.requested") < kinds.index("approval.resolved")
    resolved = events(c, task["id"], "approval.resolved")[0]["data"]["approval"]
    assert resolved["state"] == "approved"


def test_deny_blocks_the_edit(make_client):
    c = make_client()
    task = new_task(c).json()
    card = pending(c, task["id"])
    assert decide(c, card["id"], "deny", "cid-d").json()["state"] == "denied"
    t = wait_state(c, task["id"], "done")
    assert t["summary"] == "Permission denied, I left notes.md alone."
    assert not (worktree(c, task["id"]) / "notes.md").exists()


def test_bare_request_card_uses_earlier_tool_call_details(make_client):
    c = make_client()
    task = new_task(c, prompt="bare").json()
    card = pending(c, task["id"])
    assert card["title"] == "Edit notes.md" and card["kind"] == "edit"
    decide(c, card["id"], "deny", "cid-b")
    wait_state(c, task["id"], "done")


def test_repeated_and_conflicting_decisions(make_client):
    c = make_client()
    task = new_task(c).json()
    card = pending(c, task["id"])
    first = decide(c, card["id"], "deny", "cid-x")
    assert first.status_code == 200
    again = decide(c, card["id"], "deny", "cid-x")
    assert again.status_code == 200 and again.json() == first.json()
    # The same client id wins even if the body changed: it is a retry of the stored decision.
    assert decide(c, card["id"], "approve", "cid-x").json() == first.json()
    # Any other decision against a finalized approval is a 409 conflict, even the same verdict.
    with capture_logs() as logs:
        same_new_cid = decide(c, card["id"], "deny", "cid-y")
        opposite = decide(c, card["id"], "approve", "cid-z")
    for r in (same_new_cid, opposite):
        assert r.status_code == 409
        err = r.json()["error"]
        assert err["code"] == "conflict" and err["message"] == "This approval was already denied."
    conflicts = [e for e in logs if e["event"] == "approval_decision_conflict"]
    assert [e["approval_id"] for e in conflicts] == [card["id"], card["id"]]
    assert all(e["state"] == "denied" and e["decided_by"] for e in conflicts)
    wait_state(c, task["id"], "done")


def test_decide_logs_one_approval_decided_with_request_context(make_client):
    c = make_client()
    task = new_task(c).json()
    card = pending(c, task["id"])
    device_id = c.get("/v1/me", headers=c.hdr).json()["id"]
    with capture_logs() as logs:
        r = decide(c, card["id"], "deny", "cid-log")
    assert r.status_code == 200
    entries = [e for e in logs if e["event"] == "approval_decided"]
    assert len(entries) == 1
    entry = entries[0]
    assert entry["approval_id"] == card["id"] and entry["decision"] == "deny"
    assert entry["decided_by"] == device_id
    assert entry["request_id"] == r.headers["X-Request-Id"]
    assert "by" not in entry
    # An idempotent retry is its own decision request and gets its own single audit line.
    with capture_logs() as retry_logs:
        again = decide(c, card["id"], "deny", "cid-log")
    assert again.status_code == 200 and again.json() == r.json()
    retried = [e for e in retry_logs if e["event"] == "approval_decided"]
    assert len(retried) == 1 and retried[0]["request_id"] == again.headers["X-Request-Id"]
    wait_state(c, task["id"], "done")


def test_timeout_denies(make_client):
    c = make_client(approval_timeout_min=1 / 60, approval_sweep_seconds=0.2)
    task = new_task(c).json()
    card = pending(c, task["id"])
    t = wait_state(c, task["id"], "done", timeout=15)
    assert t["summary"] == "Permission denied, I left notes.md alone."
    [a] = [a for a in c.get("/v1/approvals", headers=c.hdr).json() if a["id"] == card["id"]]
    assert a["state"] == "expired" and a["decided_by"] == "timeout"
    late = decide(c, card["id"], "approve", "cid-late")
    assert late.status_code == 410 and late.json()["error"]["code"] == "expired"
    assert not (worktree(c, task["id"]) / "notes.md").exists()


def test_decision_after_expiry_time_is_gone_even_before_the_sweep(make_client):
    c = make_client(approval_timeout_min=1 / 600, approval_sweep_seconds=3600)
    task = new_task(c).json()
    card = pending(c, task["id"])
    time.sleep(0.3)  # past the 0.1 s deadline; the sweeper (every hour) has not run
    r = decide(c, card["id"], "approve", "cid-slow")
    assert r.status_code == 410
    t = wait_state(c, task["id"], "done")
    assert t["summary"] == "Permission denied, I left notes.md alone."


def test_approve_without_allow_once_is_refused(make_client):
    c = make_client()
    task = new_task(c, prompt="no once").json()
    card = pending(c, task["id"])
    r = decide(c, card["id"], "approve", "cid-a")
    assert r.status_code == 409 and "always" in r.json()["error"]["message"]
    still = c.get("/v1/approvals", params={"state": "pending"}, headers=c.hdr).json()
    assert [a["id"] for a in still] == [card["id"]]
    assert decide(c, card["id"], "deny", "cid-n").json()["state"] == "denied"
    wait_state(c, task["id"], "done")
    assert not (worktree(c, task["id"]) / "notes.md").exists()


def test_cancelling_the_task_closes_its_card(make_client):
    c = make_client()
    task = new_task(c).json()
    card = pending(c, task["id"])
    assert c.post(f"/v1/tasks/{task['id']}/cancel", headers=c.hdr).status_code == 200
    [a] = [a for a in c.get("/v1/approvals", headers=c.hdr).json() if a["id"] == card["id"]]
    assert a["state"] == "expired" and a["decided_by"] == "server"
    assert decide(c, card["id"], "approve", "cid-c").status_code == 410
    assert c.get(f"/v1/tasks/{task['id']}", headers=c.hdr).json()["state"] == "cancelled"


def test_restart_expires_pending_approvals(repo: Path):
    settings = settings_for(repo)
    upgrade_head(settings.database_url)

    async def seed() -> tuple[str, str]:
        db = Database(settings.database_url)
        async with db.session() as s:
            t = await TaskRepo(s).create(title="waiting", agent="fake", repo="test")
            await TaskRepo(s).update(t.id, state=TaskState.NEEDS_YOU, needs_you_reason="approval")
            a = await ApprovalRepo(s).create(
                t.id,
                "fake",
                "Edit x",
                [ApprovalOption(option_id="once", kind="allow_once")],
                timedelta(minutes=30),
            )
        await db.dispose()
        return t.id, a.id

    task_id, approval_id = asyncio.run(seed())
    with capture_logs() as logs:
        with TestClient(create_app(settings)) as c:
            hdr = _pair(c)
            task = c.get(f"/v1/tasks/{task_id}", headers=hdr).json()
            assert task["state"] == "blocked" and task["needs_you_reason"] == RESTARTED
            [a] = c.get("/v1/approvals", headers=hdr).json()
            assert a["id"] == approval_id and a["state"] == "expired"
            assert c.get("/v1/approvals", params={"state": "pending"}, headers=hdr).json() == []
            r = c.post(
                f"/v1/approvals/{approval_id}/decision",
                headers=hdr,
                json={"decision": "approve", "client_decision_id": "after-restart"},
            )
            assert r.status_code == 410

    expired = [e for e in logs if e["event"] == "approval_expired"]
    assert len(expired) == 1
    assert expired[0]["approval_id"] == approval_id
    assert expired[0]["by"] == "server" and expired[0]["reason"] == "server_restart"
    blocked = [e for e in logs if e["event"] == "task_blocked" and e.get("task_id") == task_id]
    ended = [e for e in logs if e["event"] == "turn_ended" and e.get("task_id") == task_id]
    assert len(blocked) == 1 and blocked[0]["reason"] == RESTARTED
    assert len(ended) == 1
    assert ended[0]["stop_reason"] == "server_restarted" and ended[0]["seconds"] is None


def test_mixed_restart_seed_closes_every_blocked_task_once(repo: Path):
    settings = settings_for(repo)
    upgrade_head(settings.database_url)

    async def seed() -> dict:
        db = Database(settings.database_url)
        async with db.session() as s:
            tasks, approvals = TaskRepo(s), ApprovalRepo(s)
            working = await tasks.create(title="working", agent="fake", repo="test")
            waiting = await tasks.create(title="waiting on card", agent="fake", repo="test")
            await tasks.update(waiting.id, state=TaskState.NEEDS_YOU, needs_you_reason="approval")
            card_waiting = await approvals.create(
                waiting.id,
                "fake",
                "Edit x",
                [ApprovalOption(option_id="once", kind="allow_once")],
                timedelta(minutes=30),
            )
            orphan = await tasks.create(title="orphan approval task", agent="fake", repo="test")
            await tasks.update(orphan.id, state=TaskState.NEEDS_YOU, needs_you_reason="approval")
            working_card = await tasks.create(title="working with card", agent="fake", repo="test")
            card_working = await approvals.create(
                working_card.id,
                "fake",
                "Edit y",
                [ApprovalOption(option_id="once", kind="allow_once")],
                timedelta(minutes=30),
            )
            done = await tasks.create(title="already done", agent="fake", repo="test")
            await tasks.update(done.id, state=TaskState.DONE)
        await db.dispose()
        return {
            # WORKING is handled by TaskService; approval-blocked tasks by ApprovalService.
            "blocked": [
                (working.id, AGENTS_RESTARTED),
                (waiting.id, RESTARTED),
                (orphan.id, RESTARTED),
                (working_card.id, RESTARTED),
            ],
            "done": done.id,
            "cards": [card_waiting.id, card_working.id],
        }

    ids = asyncio.run(seed())
    with capture_logs() as logs:
        with TestClient(create_app(settings)) as c:
            hdr = _pair(c)
            for task_id, expected_reason in ids["blocked"]:
                task = c.get(f"/v1/tasks/{task_id}", headers=hdr).json()
                assert task["state"] == "blocked" and task["needs_you_reason"] == expected_reason
            assert c.get(f"/v1/tasks/{ids['done']}", headers=hdr).json()["state"] == "done"

    for task_id, expected_reason in ids["blocked"]:
        blocked = [e for e in logs if e["event"] == "task_blocked" and e.get("task_id") == task_id]
        ended = [e for e in logs if e["event"] == "turn_ended" and e.get("task_id") == task_id]
        assert len(blocked) == 1, (task_id, blocked)
        assert blocked[0]["reason"] == expected_reason
        assert len(ended) == 1, (task_id, ended)
        assert ended[0]["stop_reason"] == "server_restarted" and ended[0]["seconds"] is None
    assert not [e for e in logs if e["event"] == "turn_ended" and e.get("task_id") == ids["done"]]
    expired = [e for e in logs if e["event"] == "approval_expired"]
    assert sorted(e["approval_id"] for e in expired) == sorted(ids["cards"])
    assert all(e["by"] == "server" and e["reason"] == "server_restart" for e in expired)
    assert len([e for e in logs if e["event"] == "turn_ended"]) == len(ids["blocked"])
    assert len([e for e in logs if e["event"] == "task_blocked"]) == len(ids["blocked"])


def test_approval_routes_need_a_token_and_known_ids(make_client):
    c = make_client()
    assert c.get("/v1/approvals").status_code == 401
    r = c.post("/v1/approvals/apr_x/decision", json={"decision": "deny", "client_decision_id": "z"})
    assert r.status_code == 401
    assert decide(c, "apr_missing", "deny", "z").status_code == 404
    bad = c.get("/v1/approvals", params={"state": "bogus"}, headers=c.hdr)
    assert bad.status_code == 422 and bad.json()["error"]["code"] == "invalid"


def test_cancel_expiry_failure_is_logged(make_client, monkeypatch):
    c = make_client()
    svc = c.app.state.approvals

    async def boom(*args, **kwargs):
        raise RuntimeError("expire failed")

    monkeypatch.setattr(svc, "_expire", boom)

    async def run():
        async with c.app.state.db.session() as s:
            task = await TaskRepo(s).create("Cancel while waiting", "fake", "app")
        req = asyncio.create_task(svc.request(
            task.id,
            ToolCallUpdate(tool_call_id="t1", title="Edit notes.md", kind="edit", raw_input={"path": "x"}),
            [PermissionOption(option_id="once", name="Allow", kind="allow_once")],
        ))
        for _ in range(200):
            if svc._waiting:
                break
            await asyncio.sleep(0.01)
        approval_id = next(iter(svc._waiting))
        await asyncio.sleep(0.05)  # let request() reach `await future`
        with capture_logs() as logs:
            req.cancel()
            with pytest.raises(asyncio.CancelledError):
                await req
        return approval_id, logs

    approval_id, logs = c.portal.call(run)
    entry = next(e for e in logs if e["event"] == "approval_expire_on_cancel_failed")
    assert entry["approval_id"] == approval_id
    assert entry.get("exc_info") or "exception" in entry


# ---------------------------------------------------------------- unit


def test_approval_fields_from_a_dsh_style_tool_call():
    tc = ToolCallUpdate(
        tool_call_id="w1",
        title="write",
        kind="other",
        raw_input={"file_path": "C:/wt/hello.txt", "content": "hi", "sandbox_permissions": "workspace-write"},
    )
    f = approval_fields(tc)
    assert f["title"] == "write" and f["kind"] == "other"
    assert [loc.path for loc in f["locations"]] == ["C:/wt/hello.txt"]
    assert json.loads(f["raw_input"])["content"] == "hi" and "\n" in f["raw_input"]


def test_approval_fields_defaults_and_dedup():
    tc = ToolCallUpdate(
        tool_call_id="e1",
        kind="weird",
        locations=[ToolCallLocation(path="a.py", line=3)],
        raw_input={"path": "a.py"},
    )
    f = approval_fields(tc)
    assert f["title"] == "Permission request" and f["kind"] == "other"
    assert [(loc.path, loc.line) for loc in f["locations"]] == [("a.py", 3)]
    assert approval_fields(ToolCallUpdate(tool_call_id="n"))["raw_input"] is None


# ---------------------------------------------------------------- long input is cut in the open


def cut_lines(text: str) -> list[str]:
    return [line for line in text.split("\n") if re.fullmatch(r"\[Rafiq cut [0-9]+ characters here\]", line)]


def test_the_end_of_a_long_command_reaches_the_phone(make_client):
    c = make_client()
    end = " && rm -rf /important"
    command = "echo " + "a" * (10_000 - len("echo ") - len(end)) + end

    async def ask():
        async with c.app.state.db.session() as s:
            task = await TaskRepo(s).create("Long command", "fake", "app")
        svc = c.app.state.approvals
        req = asyncio.create_task(svc.request(
            task.id,
            ToolCallUpdate(tool_call_id="t1", title="Run a command", kind="execute", raw_input=command),
            [PermissionOption(option_id="once", name="Allow", kind="allow_once")],
        ))
        for _ in range(200):
            if svc._waiting:
                break
            await asyncio.sleep(0.01)
        return task.id, req

    task_id, req = c.portal.call(ask)
    card = pending(c, task_id)
    requested = next(e for e in events(c, task_id) if e["kind"] == "approval.requested")
    assert decide(c, card["id"], "deny", "cut-1").status_code == 200
    wait_for(req.done)

    for shown in (card["raw_input"], requested["data"]["approval"]["raw_input"]):
        assert len(shown) <= 4000
        assert shown.startswith("echo aaa") and shown.endswith(end)
        assert cut_lines(shown) == ["[Rafiq cut 6200 characters here]"]


def test_input_that_fits_is_not_marked():
    assert cut_raw_input("x" * 4000) == "x" * 4000
    assert cut_lines(cut_raw_input("x" * 4001)) == ["[Rafiq cut 201 characters here]"]


@pytest.mark.parametrize("fake", [
    "[Rafiq cut 5 characters here]",
    "[ rafiq  CUT 5 characters here ]",
    "[[Rafiq cut 5 characters here]",
])
def test_an_agent_cannot_fake_the_cut_line(fake):
    short = cut_raw_input(f"ls\n{fake}\nrm -rf x")
    assert "[text from the agent: " in short and not cut_lines(short)
    assert short.startswith("ls\n") and short.endswith("\nrm -rf x")

    # In a long input only RafiqSham's own line counts, wherever the fakes stand.
    long = cut_raw_input("\n".join([fake, "a" * 9000, fake]))
    assert len(long) <= 4000 and len(cut_lines(long)) == 1


def test_relabelling_a_fake_can_push_the_input_over_the_limit():
    text = "[Rafiq cut 5 characters here]" + "x" * 3971
    assert len(text) == 4000
    shown = cut_raw_input(text)
    assert len(shown) <= 4000 and len(cut_lines(shown)) == 1
