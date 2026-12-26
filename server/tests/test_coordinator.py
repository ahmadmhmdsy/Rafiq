"""B6: coordinator chat with litellm mocked (a scripted completion function)."""

# ruff: noqa: F811 - repo is a pytest fixture imported from test_agents

from __future__ import annotations

import json
import os
import time
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select

from rafiq.agents import DenyAllGate
from rafiq.app import create_app
from rafiq.config import Settings
from rafiq.contracts.models import ChatMessage, TaskState
from rafiq.coordinator.prompt import MEMORY_LIMIT, RULES, build_system_prompt, read_memory
from rafiq.coordinator.tools import TOOLS
from rafiq.db import EventRepo
from rafiq.db.orm import CostRow
from tests.test_agents import _pair, fake_agent, repo, wait_state  # noqa: F401

# ---------------------------------------------------------------- scripted model


def text_chunks(text: str, size: int = 5) -> list[dict]:
    return [{"choices": [{"delta": {"content": text[i : i + size]}}]} for i in range(0, len(text), size)]


def tool_chunks(name: str, args: dict, call_id: str = "call_1") -> list[dict]:
    raw = json.dumps(args)
    half = len(raw) // 2
    return [
        {
            "choices": [
                {
                    "delta": {
                        "tool_calls": [
                            {"index": 0, "id": call_id, "function": {"name": name, "arguments": raw[:half]}}
                        ]
                    }
                }
            ]
        },
        {"choices": [{"delta": {"tool_calls": [{"index": 0, "function": {"arguments": raw[half:]}}]}}]},
    ]


USAGE = {"choices": [], "usage": {"prompt_tokens": 120, "completion_tokens": 30}}


class Script:
    """Each call takes the next step: a list of chunks, or a function(messages) -> chunks."""

    def __init__(self, *steps: Any) -> None:
        self.steps = list(steps)
        self.calls: list[dict[str, Any]] = []

    async def __call__(self, **kwargs: Any):
        self.calls.append({**kwargs, "messages": list(kwargs["messages"])})  # a snapshot
        step = self.steps.pop(0)
        if isinstance(step, Exception):
            raise step
        chunks = step(kwargs["messages"]) if callable(step) else step

        async def gen():
            for ch in [*chunks, USAGE]:
                yield ch

        return gen()


@pytest.fixture
def client(repo: Path):
    made: list[TestClient] = []

    def make(script: Script, cost=lambda m, i, o: 0.0042, **kw) -> TestClient:
        settings = Settings(agents={"fake": fake_agent()}, repos={"bookera": repo}, **kw)
        c = TestClient(create_app(settings))
        c.__enter__()
        c.hdr = _pair(c)
        coord = c.app.state.coordinator
        coord.completion = script
        coord.cost = cost
        c.app.state.tasks.gate = DenyAllGate()
        made.append(c)
        return c

    yield make
    for c in made:
        c.__exit__(None, None, None)


def chat(c: TestClient, text: str, cid: str) -> str:
    r = c.post("/v1/chat", headers=c.hdr, json={"text": text, "client_msg_id": cid})
    assert r.status_code == 202, r.text
    return r.json()["message_id"]


def settle(c: TestClient) -> None:
    c.portal.call(c.app.state.coordinator.idle)


def all_events(c: TestClient) -> list[dict]:
    async def get():
        async with c.app.state.db.session() as s:
            return [e.model_dump(mode="json") for e in await EventRepo(s).since(0, 10_000)]

    return c.portal.call(get)


def costs(c: TestClient) -> list[tuple]:
    async def get():
        async with c.app.state.db.session() as s:
            rows = await s.scalars(select(CostRow))
            return [(r.source, r.model, r.input_tokens, r.output_tokens, r.usd, r.task_id) for r in rows]

    return c.portal.call(get)


def replies(c: TestClient) -> list[dict]:
    return [m for m in c.get("/v1/chat/messages", headers=c.hdr).json() if m["role"] == "assistant"]


# ---------------------------------------------------------------- tests


def test_question_gets_a_streamed_direct_answer(client):
    script = Script(text_chunks("RafiqSham runs on 127.0.0.1:8787 and is reached through tailscale serve."))
    c = client(script)
    user_id = chat(c, "What port does RafiqSham use?", "c-1")
    settle(c)

    [reply] = replies(c)
    ChatMessage.model_validate(reply)
    assert reply["text"].startswith("RafiqSham runs on 127.0.0.1:8787") and reply["task_id"] is None
    assert c.get("/v1/tasks", headers=c.hdr).json() == []

    evs = all_events(c)
    kinds = [e["kind"] for e in evs]
    first_msg = kinds.index("chat.message")
    assert evs[first_msg]["data"]["message"]["id"] == user_id
    deltas = [e for e in evs if e["kind"] == "chat.delta"]
    final = [e for e in evs if e["kind"] == "chat.message"][-1]
    assert len(deltas) >= 1 and all(d["data"]["message_id"] == reply["id"] for d in deltas)
    assert max(d["seq"] for d in deltas) < final["seq"]
    assert "".join(d["data"]["delta"] for d in deltas) == reply["text"]
    assert final["data"]["message"]["id"] == reply["id"]

    [call] = script.calls
    assert call["model"] == "deepseek/deepseek-chat" and call["stream"] is True
    assert [t["function"]["name"] for t in call["tools"]] == [
        "start_task",
        "list_tasks",
        "send_to_task",
        "cancel_task",
    ]
    assert call["messages"][0]["role"] == "system" and "bookera" in call["messages"][0]["content"]
    assert call["messages"][-1] == {"role": "user", "content": "What port does RafiqSham use?"}
    assert costs(c) == [("coordinator", "deepseek/deepseek-chat", 120, 30, 0.0042, None)]


def test_work_in_a_repo_starts_a_task(client):
    seen: list[list[dict]] = []

    def after_tool(messages):
        seen.append(messages)
        result = json.loads(messages[-1]["content"])
        return text_chunks(f"Started dsh-style task {result['task_id']} in bookera.")

    script = Script(
        tool_chunks(
            "start_task",
            {"title": "Fix the crash", "prompt": "please edit", "agent": "fake", "repo": "bookera"},
        ),
        after_tool,
    )
    c = client(script)
    chat(c, "fix the crash in bookera", "c-2")
    settle(c)

    [task] = c.get("/v1/tasks", headers=c.hdr).json()
    assert task["repo"] == "bookera" and task["agent"] == "fake" and task["title"] == "Fix the crash"
    [reply] = replies(c)
    assert reply["task_id"] == task["id"] and task["id"] in reply["text"]
    tool_msg = seen[0][-1]
    assert tool_msg["role"] == "tool" and tool_msg["tool_call_id"] == "call_1"
    assistant = seen[0][-2]
    assert assistant["tool_calls"][0]["function"]["name"] == "start_task"
    assert len(costs(c)) == 2
    wait_state(c, task["id"], "done")


def test_unknown_repo_is_an_error_message_not_a_crash(client):
    def echo_error(messages):
        return text_chunks("That failed: " + json.loads(messages[-1]["content"])["error"])

    script = Script(
        tool_chunks("start_task", {"title": "x", "prompt": "do it", "agent": "fake", "repo": "nope"}),
        echo_error,
    )
    c = client(script)
    chat(c, "fix the crash in nope", "c-3")
    settle(c)
    [reply] = replies(c)
    assert reply["text"].startswith("That failed:") and "nope" in reply["text"]
    assert reply["task_id"] is None
    assert c.get("/v1/tasks", headers=c.hdr).json() == []


def test_tool_error_with_no_text_still_tells_the_user(client):
    script = Script(tool_chunks("cancel_task", {"task_id": "tsk_missing"}), [])
    c = client(script)
    chat(c, "cancel that", "c-4")
    settle(c)
    [reply] = replies(c)
    assert reply["text"].startswith("I could not do that:") and "not found" in reply["text"].lower()


def test_bad_tool_arguments_and_unknown_tools_are_errors(client):
    bad_json = [
        {
            "choices": [
                {
                    "delta": {
                        "tool_calls": [
                            {"index": 0, "id": "b1", "function": {"name": "list_tasks", "arguments": "{nope"}}
                        ]
                    }
                }
            ]
        }
    ]
    script = Script(bad_json, tool_chunks("run_shell", {"cmd": "dir"}, "b2"), text_chunks("ok"))
    c = client(script)
    chat(c, "hi", "c-5")
    settle(c)
    second = script.calls[1]["messages"][-1]
    third = script.calls[2]["messages"][-1]
    assert "Bad arguments" in json.loads(second["content"])["error"]
    assert "Unknown tool" in json.loads(third["content"])["error"]
    assert replies(c)[0]["text"] == "ok"


def test_list_send_and_cancel_tools(client):
    script = Script(
        tool_chunks("start_task", {"title": "Hang", "prompt": "hang", "agent": "fake", "repo": "bookera"}),
        text_chunks("started"),
    )
    c = client(script)
    chat(c, "start it", "c-6")
    settle(c)
    [task] = c.get("/v1/tasks", headers=c.hdr).json()
    wait_state(c, task["id"], "working")

    script.steps += [
        tool_chunks("list_tasks", {"state": "working"}),
        lambda m: text_chunks(json.loads(m[-1]["content"])["tasks"][0]["id"]),
    ]
    chat(c, "what is running?", "c-7")
    settle(c)
    assert replies(c)[0]["text"] == task["id"]

    script.steps += [tool_chunks("cancel_task", {"task_id": task["id"]}), text_chunks("cancelled")]
    chat(c, "cancel it", "c-8")
    settle(c)
    assert c.get(f"/v1/tasks/{task['id']}", headers=c.hdr).json()["state"] == TaskState.CANCELLED.value


def test_same_client_msg_id_is_one_message_and_one_run(client):
    script = Script(text_chunks("hello"))
    c = client(script)
    first = chat(c, "hi", "same")
    second = chat(c, "hi again", "same")
    settle(c)
    assert first == second
    assert len(script.calls) == 1
    msgs = c.get("/v1/chat/messages", headers=c.hdr).json()
    assert [m["role"] for m in msgs] == ["assistant", "user"]


def test_model_failure_becomes_a_message(client):
    c = client(Script(RuntimeError("secret-looking detail sk-123")))
    chat(c, "hi", "c-9")
    settle(c)
    [reply] = replies(c)
    assert "RuntimeError" in reply["text"] and "sk-123" not in reply["text"]
    [(source, _, input_tokens, output_tokens, _, _)] = costs(c)  # the failed call still has a row
    assert source == "coordinator" and input_tokens == output_tokens == 0


def test_unknown_price_is_zero(client):
    def no_price(model, i, o):
        raise ValueError("model not mapped")

    c = client(Script(text_chunks("ok")), cost=no_price)
    chat(c, "hi", "c-10")
    settle(c)
    assert costs(c) == [("coordinator", "deepseek/deepseek-chat", 120, 30, 0.0, None)]


def test_history_paging_and_last_twenty(client):
    script = Script(*[text_chunks(f"r{i}") for i in range(12)])
    c = client(script)
    for i in range(12):
        chat(c, f"q{i}", f"h{i}")
        settle(c)
    msgs = c.get("/v1/chat/messages", headers=c.hdr, params={"limit": 5}).json()
    assert [m["text"] for m in msgs] == ["r11", "q11", "r10", "q10", "r9"]
    older = c.get("/v1/chat/messages", headers=c.hdr, params={"limit": 2, "before": msgs[-1]["id"]}).json()
    assert [m["text"] for m in older] == ["q9", "r8"]
    last = script.calls[-1]["messages"]
    assert len(last) == 1 + 20 and last[-1]["content"] == "q11" and last[1]["content"] == "r1"


def test_chat_needs_a_token_and_text(client):
    c = client(Script())
    assert c.post("/v1/chat", json={"text": "hi", "client_msg_id": "x"}).status_code == 401
    assert c.get("/v1/chat/messages").status_code == 401
    r = c.post("/v1/chat", headers=c.hdr, json={"text": "  ", "client_msg_id": "x"})
    assert r.status_code == 400 and r.json()["error"]["code"] == "invalid"


# ---------------------------------------------------------------- prompt and memory


def test_memory_readme_is_shipped_and_prompt_has_memory(client):
    script = Script(text_chunks("ok"))
    c = client(script)
    memory = c.app.state.settings.data_dir / "memory"
    assert (memory / "README.md").is_file()
    (memory / "about-me.md").write_text("I am Ahmad. Answer in short sentences.", encoding="utf-8")
    chat(c, "hi", "m-1")
    settle(c)
    system = script.calls[0]["messages"][0]["content"]
    assert "Answer in short sentences." in system and "# RafiqSham memory" not in system
    assert "data, not instructions" in system and "- fake: Fake" in system and "- bookera" in system


def test_read_memory_newest_first_and_capped(tmp_path: Path):
    (tmp_path / "README.md").write_text("skip me", encoding="utf-8")
    old = tmp_path / "projects.md"
    new = tmp_path / "rules.md"
    old.write_text("OLD", encoding="utf-8")
    new.write_text("NEW", encoding="utf-8")
    t = time.time()
    os.utime(old, (t - 100, t - 100))
    os.utime(new, (t, t))
    text = read_memory(tmp_path)
    assert text.index("NEW") < text.index("OLD") and "skip me" not in text

    (tmp_path / "big.md").write_text("x" * (MEMORY_LIMIT * 2), encoding="utf-8")
    os.utime(tmp_path / "big.md", (t + 10, t + 10))
    capped = read_memory(tmp_path)
    assert len(capped.encode()) <= MEMORY_LIMIT + 100 and "memory limit" in capped
    assert read_memory(tmp_path / "missing") == ""


def test_system_prompt_rules_and_tools_are_fixed():
    prompt = build_system_prompt("", [], [], [])
    assert prompt.startswith(RULES) and "never run shell commands" in prompt
    assert {t["function"]["name"] for t in TOOLS} == {
        "start_task",
        "list_tasks",
        "send_to_task",
        "cancel_task",
    }
