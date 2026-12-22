"""L2: logging sweep across tools, coordinator turns, API changes, auth, DB, notify and secrets."""

# ruff: noqa: F811 - fixtures are imported from the feature test modules

from __future__ import annotations

import json
from pathlib import Path

from structlog.testing import capture_logs

from rafiq.db import EventRepo
from rafiq.db.engine import after_commit
from rafiq.events import EventLog
from rafiq.secrets import load_env_file
from tests.test_agents import (  # noqa: F401
    make_client,
    new_task,
    repo,
    runner_alive,
    wait_for,
    wait_state,
)
from tests.test_approvals import decide, pending
from tests.test_coordinator import (  # noqa: F401
    Script,
    chat,
    client,
    replies,
    settle,
    text_chunks,
    tool_chunks,
)
from tests.test_notify import add_notifier, client_keys, drain, ev, ntfy


def _has_traceback(entry: dict) -> bool:
    return bool(entry.get("exc_info") or "exception" in entry)


# ---------------------------------------------------------------- coordinator tools and turns


def test_unexpected_tool_failure_is_logged_and_returned_to_the_model(client, monkeypatch):
    seen: list[dict] = []

    def after_tool(messages):
        seen.append(json.loads(messages[-1]["content"]))
        return text_chunks("recovered")

    script = Script(tool_chunks("list_tasks", {"state": "working"}), after_tool)
    c = client(script)

    async def boom(args):
        raise RuntimeError("tool exploded PRIVATE_TOOL_DETAIL")

    monkeypatch.setattr(c.app.state.coordinator.tools, "_list_tasks", boom)
    with capture_logs() as logs:
        chat(c, "list them PRIVATE_PROMPT_TEXT", "c-tool-boom")
        settle(c)

    failures = [e for e in logs if e["event"] == "coordinator_tool_failed"]
    entry = next(e for e in failures if e.get("tool") == "list_tasks" and e.get("error") == "RuntimeError")
    assert _has_traceback(entry)
    assert seen and "RuntimeError" in seen[0]["error"]
    assert replies(c)[0]["text"] == "recovered"
    text = repr(logs)
    assert "PRIVATE_PROMPT_TEXT" not in text and "PRIVATE_TOOL_DETAIL" not in text


def test_expected_tool_failure_is_a_warning_without_traceback(client):
    script = Script(
        tool_chunks("cancel_task", {"task_id": "tsk_missing"}), text_chunks("that did not work")
    )
    c = client(script)
    with capture_logs() as logs:
        chat(c, "cancel it", "c-tool-expected")
        settle(c)

    entry = next(
        e for e in logs if e["event"] == "coordinator_tool_failed" and e.get("tool") == "cancel_task"
    )
    assert entry["error"] == "ApiError"
    assert entry["log_level"] == "warning"
    assert not entry.get("exc_info")


def test_coordinator_turn_info_has_stats_and_no_chat_text(client):
    script = Script(
        tool_chunks("list_tasks", {"state": "working"}),
        text_chunks("No tasks are running."),
    )
    c = client(script)
    with capture_logs() as logs:
        user_id = chat(c, "list running tasks PRIVATE_PROMPT", "c-turn-info")
        settle(c)

    turns = [e for e in logs if e["event"] == "coordinator_turn"]
    assert len(turns) == 1
    turn = turns[0]
    assert turn["message_id"] == user_id
    assert turn["model"] == "deepseek/deepseek-chat"
    assert turn["tool_calls"] == 1
    assert (turn["tokens"], turn["input_tokens"], turn["output_tokens"]) == (300, 240, 60)
    assert turn["seconds"] >= 0
    posted = next(e for e in logs if e["event"] == "chat_posted")
    assert posted["message_id"] == user_id
    text = repr(logs)
    assert "PRIVATE_PROMPT" not in text and "No tasks are running." not in text


def test_coordinator_model_failure_logs_traceback_and_safe_reply(client):
    c = client(Script(RuntimeError("provider down sk-secret-key")))
    with capture_logs() as logs:
        chat(c, "hello there", "c-model-fail")
        settle(c)

    failed = next(e for e in logs if e["event"] == "coordinator_failed")
    assert failed["error"] == "RuntimeError"
    assert _has_traceback(failed)
    [reply] = replies(c)
    assert "RuntimeError" in reply["text"] and "sk-secret-key" not in reply["text"]
    turn = next(e for e in logs if e["event"] == "coordinator_turn")
    assert turn["tokens"] == 0 and turn["tool_calls"] == 0


# ---------------------------------------------------------------- API state changes


def test_task_create_and_cancel_logs_carry_request_ids(make_client):
    c = make_client()
    with capture_logs() as logs:
        r = new_task(c, "hang")
        assert r.status_code == 200, r.text
        task_id = r.json()["id"]
        wait_for(lambda: runner_alive(c, task_id))
        cancel = c.post(f"/v1/tasks/{task_id}/cancel", headers=c.hdr)
        assert cancel.status_code == 200, cancel.text

    created = next(e for e in logs if e["event"] == "task_created" and e.get("task_id") == task_id)
    assert (created["agent"], created["repo"]) == ("fake", "test")
    assert created["request_id"] == r.headers["X-Request-Id"]
    cancelled = next(e for e in logs if e["event"] == "task_cancelled" and e.get("task_id") == task_id)
    assert cancelled["request_id"] == cancel.headers["X-Request-Id"]
    assert created["request_id"] != cancelled["request_id"]


def test_turn_log_field_contract(make_client):
    """turn_queued(task_id) -> turn_started(task_id, queued, waited_seconds) ->
    turn_ended(task_id, stop_reason, queued, seconds); seconds is a float for executed turns."""
    c = make_client()
    with capture_logs() as logs:
        task = new_task(c, "env").json()
        wait_state(c, task["id"], "done")

    started = next(
        e for e in logs if e["event"] == "turn_started" and e.get("task_id") == task["id"]
    )
    ended = next(e for e in logs if e["event"] == "turn_ended" and e.get("task_id") == task["id"])
    assert started["queued"] is False and isinstance(started["waited_seconds"], float)
    assert ended["queued"] is False and ended["stop_reason"] == "end_turn"
    assert isinstance(ended["seconds"], float) and ended["seconds"] >= 0
    assert not [e for e in logs if e["event"] == "turn_queued" and e.get("task_id") == task["id"]]


def test_secret_sweep_never_logs_tokens_codes_keys_or_endpoints(make_client, monkeypatch):
    env_secret = "sk-ENV-SWEEP-424242"
    monkeypatch.setenv("DEEPSEEK_API_KEY", env_secret)
    c = make_client()
    endpoint = "https://ntfy.sh/SWEEP-SECRET-TOPIC-PATH"

    with capture_logs() as logs:
        issued = c.portal.call(c.app.state.pairing.issue_code, "http://pc.test:8787")
        paired = c.post(
            "/v1/pair", json={"code": issued.code, "device_name": "sweep", "platform": "android"}
        ).json()
        token = paired["token"]

        task = new_task(c).json()
        card = pending(c, task["id"])
        assert decide(c, card["id"], "approve", "cid-sweep").status_code == 200

        _priv, p256dh, _auth_raw, auth = client_keys()
        push = c.put(
            "/v1/devices/me/push",
            headers=c.hdr,
            json={"mode": "ntfy", "endpoint": endpoint, "p256dh": p256dh, "auth": auth},
        )
        assert push.status_code == 204, push.text

    events = {e["event"] for e in logs}
    assert {
        "pairing_code_issued",
        "device_paired",
        "task_created",
        "approval_decided",
        "push_registered",
    } <= events
    text = repr(logs)
    own_token = c.hdr["Authorization"].split(" ", 1)[1]
    for secret in (
        issued.code,
        token,
        own_token,
        endpoint,
        "/SWEEP-SECRET-TOPIC-PATH",
        p256dh,
        auth,
        env_secret,
        "cid-sweep",
    ):
        assert secret not in text


def test_auth_failures_and_revoke_log_reasons_ids_and_no_tokens(make_client):
    c = make_client()
    own_token = c.hdr["Authorization"].split(" ", 1)[1]
    with capture_logs() as logs:
        assert c.get("/v1/me").status_code == 401
        assert c.get("/v1/me", headers={"Authorization": "Bearer rfq_wrong_token"}).status_code == 401
        issued = c.portal.call(c.app.state.pairing.issue_code, "http://pc.test:8787")
        pair = c.post(
            "/v1/pair", json={"code": issued.code, "device_name": "second", "platform": "android"}
        ).json()
        second_token = pair["token"]
        second_id = pair["device_id"]
        assert c.get("/v1/me", headers={"Authorization": f"Bearer {second_token}"}).status_code == 200
        r = c.delete(f"/v1/devices/{second_id}", headers=c.hdr)
        assert r.status_code == 204
        assert c.get("/v1/me", headers={"Authorization": f"Bearer {second_token}"}).status_code == 401

    failures = [e for e in logs if e["event"] == "auth_failed"]
    reasons = {e["reason"] for e in failures}
    assert {"missing_token", "unknown_token", "revoked"} <= reasons
    revoked = next(e for e in failures if e["reason"] == "revoked")
    assert revoked["device_id"] == second_id
    revoked_route = next(e for e in logs if e["event"] == "device_revoked")
    assert revoked_route["device_id"] == second_id
    text = repr(logs)
    for secret in (own_token, second_token, issued.code, "rfq_wrong_token"):
        assert secret not in text


# ---------------------------------------------------------------- notify


def test_webpush_500_logs_exception_but_no_endpoint_path_or_keys(make_client):
    c = make_client()
    endpoint = "https://ntfy.sh/SECRET-TOPIC-PATH"
    _priv, p256dh, _auth_raw, auth = client_keys()
    r = c.put(
        "/v1/devices/me/push",
        headers=c.hdr,
        json={"mode": "ntfy", "endpoint": endpoint, "p256dh": p256dh, "auth": auth},
    )
    assert r.status_code == 204, r.text
    device_id = c.get("/v1/me", headers=c.hdr).json()["id"]
    n = ntfy(c)
    n.backoff = (0.0,)
    n.send = lambda *args: 500

    with capture_logs() as logs:
        c.portal.call(n.notify, ev("brief.posted", {"message": {"text": "secret alert"}}, task_id=None))

    entry = next(e for e in logs if e["event"] == "notify_failed")
    assert entry["device_id"] == device_id
    assert entry["status"] == 500
    assert entry["error"] == "PushFailed"
    assert entry["host"] == "ntfy.sh"
    assert _has_traceback(entry)
    text = repr(logs)
    for secret in (endpoint, "/SECRET-TOPIC-PATH", p256dh, auth):
        assert secret not in text


def test_webpush_gone_logs_expected_warning_without_traceback(make_client):
    c = make_client()
    endpoint = "https://ntfy.sh/GONE-TOPIC-PATH"
    _priv, p256dh, _auth_raw, auth = client_keys()
    r = c.put(
        "/v1/devices/me/push",
        headers=c.hdr,
        json={"mode": "ntfy", "endpoint": endpoint, "p256dh": p256dh, "auth": auth},
    )
    assert r.status_code == 204, r.text
    n = ntfy(c)
    n.send = lambda *args: 410

    with capture_logs() as logs:
        c.portal.call(n.notify, ev("brief.posted", {"message": {"text": "x"}}, task_id=None))

    entry = next(e for e in logs if e["event"] == "notify_failed")
    assert entry["status"] == 410
    assert entry["error"] == "PushGone"
    assert entry["log_level"] == "warning"
    assert not entry.get("exc_info")
    text = repr(logs)
    for secret in (endpoint, "/GONE-TOPIC-PATH", p256dh, auth):
        assert secret not in text


def test_hub_broken_notifier_logs_traceback(make_client):
    c = make_client()

    class Broken:
        name = "broken"

        async def notify(self, event: object) -> None:
            raise RuntimeError("broken notifier")

    add_notifier(c, Broken())
    with capture_logs() as logs:
        c.portal.call(
            c.app.state.notify.dispatch,
            ev("brief.posted", {"message": {"text": "hello"}}, task_id=None),
        )
        drain(c)

    entry = next(
        e for e in logs if e["event"] == "notify_failed" and e.get("notifier") == "broken"
    )
    assert entry["error"] == "RuntimeError"
    assert entry["kind"] == "brief.posted"
    assert _has_traceback(entry)


# ---------------------------------------------------------------- DB, secrets


def test_after_commit_failure_logs_event_kind_and_seq_and_continues(make_client):
    c = make_client()
    ran: list[str] = []

    class BrokenBus:
        def publish(self, event: object) -> None:
            raise RuntimeError("bus down")

    async def append():
        async with c.app.state.db.session() as s:
            log = EventLog(c.app.state.db, BrokenBus())  # type: ignore[arg-type]
            ev_ = await log.append("test.event", {"x": 1}, session=s)
            after_commit(s, lambda: ran.append("second"))
            return ev_

    with capture_logs() as logs:
        appended = c.portal.call(append)

    assert ran == ["second"]  # a failing callback did not stop the next one
    entry = next(e for e in logs if e["event"] == "after_commit_failed")
    assert entry["kind"] == "test.event" and entry["seq"] == appended.seq
    assert entry["error"] == "RuntimeError"
    assert _has_traceback(entry)

    async def stored():
        async with c.app.state.db.session() as s:
            return [e.kind for e in await EventRepo(s).since(0)]

    assert c.portal.call(stored) == ["test.event"]  # it committed even though publish failed


def test_env_load_failure_logs_path_and_error_type_only(tmp_path, monkeypatch):
    missing = tmp_path / "not-there" / ".env"
    with capture_logs() as logs:
        assert load_env_file(missing) == 0
    assert not any(e["event"] == "env_load_failed" for e in logs)  # a missing file is normal

    def unreadable(self, *args, **kwargs):
        raise UnicodeDecodeError("utf-8", b"SECRET-ENV-BYTES", 0, 1, "bad byte")

    monkeypatch.setattr(Path, "read_text", unreadable)
    path = tmp_path / ".env"
    with capture_logs() as logs:
        assert load_env_file(path) == 0
    entry = next(e for e in logs if e["event"] == "env_load_failed")
    assert entry["path"] == str(path)
    assert entry["error"] == "UnicodeDecodeError"
    assert entry["log_level"] == "warning"
    assert "SECRET-ENV-BYTES" not in repr(logs)
