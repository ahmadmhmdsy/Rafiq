"""B9 end to end: the phone's whole loop against a real app, the fake ACP agent and a scripted model.

pair -> open the stream -> chat "fix it" -> the model calls start_task -> approval.requested on the
stream -> approve over REST -> task.report and needs_you/review on the stream -> fetch the diff.
"""

# ruff: noqa: F811 - repo is a pytest fixture imported from test_agents

from __future__ import annotations

import json
import time
from pathlib import Path

from fastapi.testclient import TestClient

from rafiq.app import create_app
from rafiq.config import Settings
from rafiq.contracts.models import Event
from tests.test_agents import _pair, fake_agent, repo  # noqa: F401 - fixture
from tests.test_approvals import decide
from tests.test_coordinator import text_chunks, tool_chunks

DEADLINE_S = 60


class Model:
    """Scripted litellm: first call asks for start_task, every later call answers in text."""

    def __init__(self) -> None:
        self.calls = 0

    async def __call__(self, **kwargs):  # type: ignore[no-untyped-def]
        self.calls += 1
        if self.calls == 1:
            chunks = tool_chunks(
                "start_task", {"title": "Add notes", "prompt": "please edit", "agent": "fake", "repo": "app"}
            )
        else:
            result = kwargs["messages"][-1].get("content") or ""
            reply = f"On it: {json.loads(result).get('task_id', '')}" if self.calls == 2 else "Ok."
            chunks = text_chunks(reply)

        async def gen():  # type: ignore[no-untyped-def]
            for ch in [*chunks, {"choices": [], "usage": {"prompt_tokens": 10, "completion_tokens": 5}}]:
                yield ch

        return gen()


def next_event(ws, seen: list[Event], until, what: str) -> Event:  # type: ignore[no-untyped-def]
    end = time.monotonic() + DEADLINE_S
    while time.monotonic() < end:
        frame = ws.receive_json()
        if frame.get("kind") == "ping":
            continue
        event = Event.model_validate(frame)
        seen.append(event)
        if until(event):
            return event
    raise AssertionError(f"no {what} within {DEADLINE_S}s; saw {[e.kind for e in seen]}")


def test_phone_loop_end_to_end(repo: Path):
    settings = Settings(agents={"fake": fake_agent()}, repos={"app": repo})
    with TestClient(create_app(settings)) as c:
        model = Model()
        c.app.state.coordinator.completion = model
        c.app.state.coordinator.cost = lambda m, i, o: 0.001
        hdr = _pair(c)
        c.hdr = hdr
        assert c.get("/v1/me", headers=hdr).status_code == 200

        seen: list[Event] = []
        with c.websocket_connect("/v1/stream?since=0", headers=hdr) as ws:
            body = {"text": "add a notes file to app", "client_msg_id": "m-1"}
            r = c.post("/v1/chat", headers=hdr, json=body)
            assert r.status_code == 202, r.text

            created = next_event(ws, seen, lambda e: e.kind == "task.created", "task.created")
            task_id = created.data["task"]["id"]
            assert created.data["task"]["repo"] == "app"

            requested = next_event(ws, seen, lambda e: e.kind == "approval.requested", "approval.requested")
            approval = requested.data["approval"]
            assert approval["task_id"] == task_id and approval["title"] == "Edit notes.md"
            assert approval["kind"] == "edit"

            r = decide(c, approval["id"], "approve", "d-1")
            assert r.status_code == 200, r.text

            resolved = next_event(ws, seen, lambda e: e.kind == "approval.resolved", "approval.resolved")
            assert resolved.data["approval"]["state"] == "approved"
            report = next_event(ws, seen, lambda e: e.kind == "task.report", "task.report")
            assert report.task_id == task_id and report.data["summary"] == "I wrote notes.md."
            review = next_event(
                ws, seen,
                lambda e: e.kind == "task.updated" and e.data["task"]["state"] == "needs_you",
                "needs_you",
            )
            assert review.data["task"]["needs_you_reason"] == "review"

        # the stream is ordered and gap-free
        seqs = [e.seq for e in seen]
        assert seqs == sorted(seqs) and seqs == list(range(seqs[0], seqs[0] + len(seqs)))
        assert any(e.kind == "chat.message" for e in seen)

        diff = c.get(f"/v1/tasks/{task_id}/diff", headers=hdr).json()
        assert [(f["path"], f["status"]) for f in diff["files"]] == [("notes.md", "added")]
        task = c.get(f"/v1/tasks/{task_id}", headers=hdr).json()
        assert task["state"] == "needs_you" and task["summary"] == "I wrote notes.md."
        # the fake agent offers allow_always too and writes the file only on allow_once: the diff above
        # shows RafiqSham answered allow_once
