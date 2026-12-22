"""B7: notifiers (ntfy Web Push, Telegram), push routes, VAPID keys and the .env loader."""

# ruff: noqa: F811 - make_client and repo are pytest fixtures imported from test_agents

from __future__ import annotations

import asyncio
import base64
import json
import os
import time
from typing import Any

import httpx
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from structlog.testing import capture_logs

from rafiq.contracts.models import Approval, DecisionRequest, Event, PushMode
from rafiq.db import DeviceRepo, EventRepo
from rafiq.errors import ApiError
from rafiq.logging_setup import _mask
from rafiq.notify import NotifyHub, wants
from rafiq.notify.telegram import TelegramNotifier, from_env
from rafiq.notify.vapid import FILE_NAME, ensure_vapid
from rafiq.notify.webpush import pywebpush_send
from rafiq.secrets import load_env_file, parse_env_file
from tests.test_agents import (  # noqa: F401 - fixtures
    _pair,
    make_client,
    new_task,
    repo,
    wait_for,
)
from tests.test_approvals import decide, pending

ALLOWED_PAYLOAD_KEYS = {"v", "seq", "kind", "task_id", "approval_id"}


def b64(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()


def client_keys() -> tuple[ec.EllipticCurvePrivateKey, str, bytes, str]:
    """A phone-side Web Push key pair: (private key, p256dh, auth bytes, auth)."""
    priv = ec.generate_private_key(ec.SECP256R1())
    pub = priv.public_key().public_bytes(
        serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint
    )
    auth = os.urandom(16)
    return priv, b64(pub), auth, b64(auth)


def ev(kind: str, data: dict[str, Any], seq: int = 7, task_id: str | None = "tsk_1") -> Event:
    return Event(seq=seq, id=f"evt_{seq}", ts="2026-12-19T10:00:00Z", kind=kind, task_id=task_id, data=data)


def approval_dict(**kw: Any) -> dict[str, Any]:
    base = {
        "id": "apr_1",
        "task_id": "tsk_1",
        "agent": "dsh",
        "title": "Edit notes.md",
        "kind": "edit",
        "raw_input": "SECRET-RAW-INPUT",
        "state": "pending",
        "decided_by": None,
    }
    return base | kw


def register(c, endpoint: str = "https://ntfy.sh/up-topic", hdr: dict | None = None) -> tuple:
    priv, p256dh, auth_raw, auth = client_keys()
    r = c.put(
        "/v1/devices/me/push",
        headers=hdr or c.hdr,
        json={"mode": "ntfy", "endpoint": endpoint, "p256dh": p256dh, "auth": auth},
    )
    assert r.status_code == 204, r.text
    return priv, auth_raw


def add_notifier(c, notifier) -> None:
    async def add() -> None:
        c.app.state.notify.add(notifier)

    c.portal.call(add)


def ntfy(c):
    return next(n for n in c.app.state.notify.notifiers if n.name == "ntfy")


def drain(c) -> None:
    c.portal.call(c.app.state.notify.drain)


class Recorder:
    name = "recorder"

    def __init__(self) -> None:
        self.events: list[Event] = []

    async def notify(self, event: Event) -> None:
        self.events.append(event)


# ---------------------------------------------------------------- filter and payload


def test_which_events_notify():
    assert wants(ev("approval.requested", {"approval": approval_dict()}))
    assert wants(ev("brief.posted", {"message": {"text": "hi"}}))
    for state in ("blocked", "failed", "done"):
        assert wants(ev("task.updated", {"task": {"state": state}}))
    assert wants(ev("task.updated", {"task": {"state": "needs_you", "needs_you_reason": "review"}}))
    # covered by approval.requested already
    assert not wants(ev("task.updated", {"task": {"state": "needs_you", "needs_you_reason": "approval"}}))
    for state in ("working", "cancelled"):
        assert not wants(ev("task.updated", {"task": {"state": state}}))
    for kind in ("task.message", "chat.delta", "approval.resolved", "server.notice"):
        assert not wants(ev(kind, {}))


def test_push_payload_has_only_ids(make_client):
    c = make_client()
    register(c)
    sent: list[tuple[dict, str]] = []
    ntfy(c).send = lambda sub, data, keys, claims: sent.append((sub, data, claims)) or 201
    task = new_task(c).json()
    card = pending(c, task["id"])

    def approval_pushes() -> list[tuple[dict, str, dict]]:
        # A scheduled brief catch-up can also post while the turn reaches its approval card.
        return [p for p in sent if json.loads(p[1])["kind"] == "approval.requested"]

    wait_for(lambda: bool(approval_pushes()))
    sub, data, claims = approval_pushes()[0]
    body = json.loads(data)
    assert set(body) <= ALLOWED_PAYLOAD_KEYS
    assert body["kind"] == "approval.requested" and body["approval_id"] == card["id"]
    assert body["task_id"] == task["id"] and body["v"] == 1
    assert "notes.md" not in data and "Edit" not in data  # no content, ids only
    assert sub["endpoint"] == "https://ntfy.sh/up-topic" and claims == {"sub": "mailto:rafiq@localhost"}
    decide(c, card["id"], "deny", "cid-p")


def test_web_push_is_encrypted_with_the_phone_keys(make_client, monkeypatch):
    """The real pywebpush path: aes128gcm body that only the phone's private key opens."""
    import http_ece
    import pywebpush

    c = make_client()
    priv, auth_raw = register(c)
    posts: list[dict] = []

    class Resp:
        status_code = 201
        text = ""
        headers: dict = {}

    def fake_post(endpoint, timeout=None, **params):
        posts.append({"endpoint": endpoint, **params})
        return Resp()

    monkeypatch.setattr(pywebpush.requests, "post", fake_post)
    keys = c.app.state.vapid()

    async def targets():
        async with c.app.state.db.session() as s:
            return await DeviceRepo(s).ntfy_targets()

    ((_id, _name, reg),) = c.portal.call(targets)
    sub = {"endpoint": reg.endpoint, "keys": {"p256dh": reg.p256dh, "auth": reg.auth}}
    assert pywebpush_send(sub, '{"v":1,"seq":3,"kind":"brief.posted"}', keys, {"sub": "mailto:a@b.c"}) == 201
    post = posts[0]
    assert post["headers"]["Content-Encoding"] == "aes128gcm"
    assert post["headers"]["Authorization"].startswith("vapid t=")
    assert keys.public_key in post["headers"]["Authorization"]
    plain = http_ece.decrypt(post["data"], private_key=priv, auth_secret=auth_raw, version="aes128gcm")
    assert json.loads(plain) == {"v": 1, "seq": 3, "kind": "brief.posted"}


def test_gone_endpoint_is_cleared_with_a_notice(make_client):
    c = make_client()
    register(c)
    calls: list[str] = []
    ntfy(c).send = lambda sub, data, keys, claims: calls.append(data) or 410
    c.portal.call(ntfy(c).notify, ev("brief.posted", {"message": {"text": "x"}}, task_id=None))
    assert len(calls) == 1  # 410 is not retried

    async def state():
        async with c.app.state.db.session() as s:
            return await DeviceRepo(s).ntfy_targets(), await EventRepo(s).since(0)

    targets, evs = c.portal.call(state)
    assert targets == []
    notice = [e for e in evs if e.kind == "server.notice"][-1]
    assert notice.data["level"] == "warn" and "test" in notice.data["text"]
    assert c.get("/v1/me", headers=c.hdr).json()["push_mode"] == "none"


def test_5xx_is_retried_twice_then_given_up(make_client):
    c = make_client()
    register(c)
    n = ntfy(c)
    n.backoff = (0.0,)
    codes = [503, 502, 500]
    n.send = lambda sub, data, keys, claims: codes.pop(0)
    c.portal.call(n.notify, ev("brief.posted", {"message": {"text": "x"}}, task_id=None))
    assert codes == []  # one try + two retries

    codes[:] = [500, 201]
    c.portal.call(n.notify, ev("brief.posted", {"message": {"text": "x"}}, task_id=None))
    assert codes == []

    async def still_registered():
        async with c.app.state.db.session() as s:
            return await DeviceRepo(s).ntfy_targets()

    assert len(c.portal.call(still_registered)) == 1


def test_network_errors_are_retried(make_client):
    c = make_client()
    register(c)
    n = ntfy(c)
    n.backoff = (0.0,)
    tries: list[int] = []

    def boom(sub, data, keys, claims):
        tries.append(1)
        raise ConnectionError("down")

    n.send = boom
    c.portal.call(n.notify, ev("brief.posted", {"message": {"text": "x"}}, task_id=None))
    assert len(tries) == 3


def test_successful_push_logs_notify_sent_without_secrets(make_client):
    c = make_client()
    endpoint = "https://ntfy.sh/SENT-SECRET-TOPIC-PATH"
    _priv, p256dh, _auth_raw, auth = client_keys()
    r = c.put(
        "/v1/devices/me/push",
        headers=c.hdr,
        json={"mode": "ntfy", "endpoint": endpoint, "p256dh": p256dh, "auth": auth},
    )
    assert r.status_code == 204, r.text
    device_id = c.get("/v1/me", headers=c.hdr).json()["id"]
    n = ntfy(c)
    n.send = lambda *args: 201
    with capture_logs() as logs:
        c.portal.call(
            n.notify,
            ev("brief.posted", {"message": {"text": "SECRET-ALERT-BODY"}}, seq=42, task_id=None),
        )
    entries = [e for e in logs if e["event"] == "notify_sent"]
    assert len(entries) == 1
    entry = entries[0]
    assert entry["device_id"] == device_id
    assert entry["kind"] == "brief.posted" and entry["seq"] == 42
    assert entry["status"] == 201 and entry["host"] == "ntfy.sh"
    assert entry["attempt"] == 1
    text = repr(logs)
    for secret in (endpoint, "/SENT-SECRET-TOPIC-PATH", p256dh, auth, "SECRET-ALERT-BODY"):
        assert secret not in text


def test_push_retry_success_logs_one_notify_sent_with_attempt_number(make_client):
    c = make_client()
    register(c)
    n = ntfy(c)
    n.backoff = (0.0,)
    codes = [500, 201]
    n.send = lambda sub, data, keys, claims: codes.pop(0)
    with capture_logs() as logs:
        c.portal.call(n.notify, ev("brief.posted", {"message": {"text": "x"}}, seq=9, task_id=None))
    assert codes == []
    sent = [e for e in logs if e["event"] == "notify_sent"]
    assert len(sent) == 1
    assert sent[0]["attempt"] == 2 and sent[0]["status"] == 201 and sent[0]["seq"] == 9
    assert not [e for e in logs if e["event"] == "notify_failed"]


def test_no_ntfy_devices_means_no_send(make_client):
    c = make_client()
    n = ntfy(c)
    n.send = lambda *a: pytest.fail("nothing to send to")
    c.portal.call(n.notify, ev("brief.posted", {"message": {"text": "x"}}, task_id=None))


# ---------------------------------------------------------------- routes and keys


def test_push_routes(make_client):
    c = make_client()
    r = c.get("/v1/push/config", headers=c.hdr)
    assert r.status_code == 200 and set(r.json()) == {"vapid_public_key"}
    pub = r.json()["vapid_public_key"]
    raw = base64.urlsafe_b64decode(pub + "=" * (-len(pub) % 4))
    assert len(raw) == 65 and raw[0] == 4  # uncompressed P-256 point
    assert "PRIVATE" not in r.text

    assert c.get("/v1/push/config").status_code == 401
    assert c.put("/v1/devices/me/push", json={"mode": "none"}).status_code == 401
    bad = c.put("/v1/devices/me/push", headers=c.hdr, json={"mode": "ntfy", "endpoint": "https://x"})
    assert bad.status_code == 400 and bad.json()["error"]["code"] == "invalid"
    plain = c.put(
        "/v1/devices/me/push",
        headers=c.hdr,
        json={"mode": "ntfy", "endpoint": "http://x", "p256dh": "a", "auth": "b"},
    )
    assert plain.status_code == 400

    register(c)
    assert c.put("/v1/devices/me/push", headers=c.hdr, json={"mode": "telegram"}).status_code == 204

    async def rows():
        async with c.app.state.db.session() as s:
            return await DeviceRepo(s).ntfy_targets()

    assert c.portal.call(rows) == []
    assert c.get("/v1/me", headers=c.hdr).json()["push_mode"] == PushMode.TELEGRAM.value


def test_vapid_key_is_made_once_and_kept(tmp_path):
    a = ensure_vapid(tmp_path / "d d")
    b = ensure_vapid(tmp_path / "d d")
    assert a.public_key == b.public_key
    assert (tmp_path / "d d" / FILE_NAME).read_bytes().startswith(b"-----BEGIN")
    assert "PRIVATE" not in repr(a) and a.public_key in repr(a)


# ---------------------------------------------------------------- hub


def test_failing_notifier_does_not_delay_decide(make_client):
    c = make_client()

    class Slow:
        name = "slow"

        async def notify(self, event: Event) -> None:
            await asyncio.sleep(5)

    class Broken:
        name = "broken"

        async def notify(self, event: Event) -> None:
            raise RuntimeError("down")

    rec = Recorder()
    for n in (Slow(), Broken(), rec):
        add_notifier(c, n)
    task = new_task(c).json()
    card = pending(c, task["id"])
    start = time.monotonic()
    r = decide(c, card["id"], "approve", "cid-fast")
    assert r.status_code == 200 and time.monotonic() - start < 2
    wait_for(lambda: any(e.kind == "approval.resolved" for e in rec.events))
    kinds = [e.kind for e in rec.events]
    assert kinds.index("approval.requested") < kinds.index("approval.resolved")


def test_hub_skips_events_nobody_needs():
    async def run() -> list[str]:
        from rafiq.events import EventBus

        bus = EventBus()
        rec = Recorder()
        hub = NotifyHub(bus, [rec])
        hub.start()
        await asyncio.sleep(0)
        for e in (
            ev("task.message", {}),
            ev("task.updated", {"task": {"state": "working"}}),
            ev("task.updated", {"task": {"state": "failed"}}),
            ev("approval.resolved", {"approval": approval_dict(state="denied")}),
        ):
            hub.dispatch(e)
        await hub.drain()
        await hub.shutdown()
        return [e.kind for e in rec.events]

    assert asyncio.run(run()) == ["task.updated", "approval.resolved"]


# ---------------------------------------------------------------- telegram


class FakeBot:
    """A Bot API stand-in for httpx.MockTransport."""

    def __init__(self) -> None:
        self.calls: list[tuple[str, dict]] = []
        self.next_id = 100
        self.fail: set[str] = set()

    def handler(self, request: httpx.Request) -> httpx.Response:
        method = request.url.path.rsplit("/", 1)[-1]
        body = json.loads(request.content or b"{}")
        self.calls.append((method, body))
        if method in self.fail:
            return httpx.Response(200, json={"ok": False, "error_code": 400,
                                              "description": "Bad Request: query is too old"})
        if method == "sendMessage":
            self.next_id += 1
            return httpx.Response(200, json={"ok": True, "result": {"message_id": self.next_id}})
        if method == "getUpdates":
            return httpx.Response(200, json={"ok": True, "result": []})
        return httpx.Response(200, json={"ok": True, "result": True})

    def made(self, method: str) -> list[dict]:
        return [b for m, b in self.calls if m == method]


class FakeApprovals:
    def __init__(self, fail: ApiError | None = None) -> None:
        self.decisions: list[tuple[str, DecisionRequest, str]] = []
        self.fail = fail

    async def decide(self, approval_id: str, req: DecisionRequest, decided_by: str):
        if self.fail:
            raise self.fail
        self.decisions.append((approval_id, req, decided_by))
        from rafiq.contracts.models import Approval

        return Approval.model_validate(
            {
                "id": approval_id,
                "task_id": "tsk_1",
                "agent": "dsh",
                "title": "Edit notes.md",
                "kind": "edit",
                "state": "approved" if req.decision == "approve" else "denied",
                "options": [],
                "locations": [],
                "created_at": "2026-12-19T10:00:00Z",
                "expires_at": "2026-12-19T10:30:00Z",
                "decided_at": "2026-12-19T10:01:00Z",
                "decided_by": decided_by,
            }
        )


TOKEN = "123456789:AAFakeFakeFakeFakeFakeFakeFakeFakeFake"
OWNER = 4242


def telegram(approvals=None) -> tuple[TelegramNotifier, FakeBot]:
    bot = FakeBot()
    n = TelegramNotifier(
        TOKEN, OWNER, approvals or FakeApprovals(), transport=httpx.MockTransport(bot.handler)
    )
    return n, bot


def press(data: str, user: int = OWNER, message_id: int = 101, callback_id: str = "cb1") -> dict:
    return {
        "update_id": 9,
        "callback_query": {
            "id": callback_id,
            "from": {"id": user},
            "data": data,
            "message": {"message_id": message_id, "text": "dsh wants to Edit notes.md (edit)"},
        },
    }


def test_telegram_approval_has_buttons_and_no_raw_input():
    async def run():
        n, bot = telegram()
        await n.notify(ev("approval.requested", {"approval": approval_dict()}))
        await n.notify(ev("task.updated", {"task": {"title": "Fix bug", "state": "failed"}}))
        await n._client.aclose()
        return bot

    bot = asyncio.run(run())
    first, second = bot.made("sendMessage")
    assert first["chat_id"] == OWNER and first["text"] == "dsh wants to Edit notes.md (edit)"
    buttons = first["reply_markup"]["inline_keyboard"][0]
    assert [b["text"] for b in buttons] == ["Approve", "Deny"]
    assert [b["callback_data"] for b in buttons] == ["a:apr_1", "d:apr_1"]
    assert "SECRET-RAW-INPUT" not in json.dumps(bot.calls)
    assert second["text"] == "Fix bug: failed" and "reply_markup" not in second  # alerts: no buttons


def test_telegram_button_decides_and_edits_the_message():
    async def run():
        approvals = FakeApprovals()
        n, bot = telegram(approvals)
        await n.handle_update(press("a:apr_1"))
        await n._client.aclose()
        return approvals, bot

    approvals, bot = asyncio.run(run())
    ((aid, req, by),) = approvals.decisions
    assert aid == "apr_1" and req.decision == "approve" and by == "telegram"
    assert req.client_decision_id == "tg-cb1"
    (edit,) = bot.made("editMessageText")
    assert edit["message_id"] == 101 and "Approved on Telegram" in edit["text"]
    assert edit["reply_markup"] == {"inline_keyboard": []}
    assert bot.made("answerCallbackQuery")


def test_telegram_decision_writes_one_audit_line_and_failures_write_none():
    async def run(approvals, data):
        n, _ = telegram(approvals)
        with capture_logs() as logs:
            await n.handle_update(press(data))
        await n._client.aclose()
        return [e for e in logs if e["event"] == "approval_decided"]

    for data, decision in (("a:apr_1", "approve"), ("d:apr_1", "deny")):
        (entry,) = asyncio.run(run(FakeApprovals(), data))
        assert entry["approval_id"] == "apr_1" and entry["decision"] == decision
        assert entry["decided_by"] == "telegram"
    late = FakeApprovals(fail=ApiError(410, "gone", "This approval expired."))
    assert asyncio.run(run(late, "a:apr_1")) == []


def test_telegram_ignores_other_users_and_text():
    async def run():
        approvals = FakeApprovals()
        n, bot = telegram(approvals)
        await n.handle_update(press("a:apr_1", user=999))
        await n.handle_update({"update_id": 2, "message": {"from": {"id": OWNER}, "text": "approve all"}})
        await n.handle_update(press("x:apr_1"))
        await n.handle_update(press("a:"))
        await n._client.aclose()
        return approvals, bot

    approvals, bot = asyncio.run(run())
    assert approvals.decisions == [] and bot.calls == []


def test_telegram_late_press_says_why():
    async def run():
        n, bot = telegram(FakeApprovals(fail=ApiError(410, "gone", "This approval expired.")))
        await n.handle_update(press("d:apr_1"))
        await n._client.aclose()
        return bot

    bot = asyncio.run(run())
    assert bot.made("answerCallbackQuery")[0]["text"] == "This approval expired."
    assert "This approval expired." in bot.made("editMessageText")[0]["text"]


def test_telegram_closes_buttons_when_decided_elsewhere():
    async def run():
        n, bot = telegram()
        await n.notify(ev("approval.requested", {"approval": approval_dict()}))
        await n.notify(
            ev("approval.resolved", {"approval": approval_dict(state="denied", decided_by="dev_1")})
        )
        await n._client.aclose()
        return bot

    bot = asyncio.run(run())
    (edit,) = bot.made("editMessageText")
    assert edit["message_id"] == 101 and edit["text"].endswith("Denied on the phone")


def test_telegram_second_callback_answers_conflict_and_edits():
    class TelegramApprovals:
        def __init__(self) -> None:
            self.calls: list[tuple[str, str, str]] = []
            self.states: dict[str, str] = {}

        async def decide(self, approval_id: str, req: DecisionRequest, decided_by: str) -> Approval:
            self.calls.append((approval_id, req.client_decision_id, decided_by))
            if approval_id in self.states:
                raise ApiError(409, "conflict", f"This approval was already {self.states[approval_id]}.")
            state = "approved" if req.decision == "approve" else "denied"
            self.states[approval_id] = state
            return Approval.model_validate({
                "id": approval_id, "task_id": "tsk_1", "agent": "dsh", "title": "Edit notes.md",
                "kind": "edit", "state": state, "options": [], "locations": [],
                "created_at": "2026-12-19T10:00:00Z", "expires_at": "2026-12-19T10:30:00Z",
                "decided_at": "2026-12-19T10:01:00Z", "decided_by": decided_by,
            })

    async def run():
        approvals = TelegramApprovals()
        bot = FakeBot()
        n = TelegramNotifier(TOKEN, OWNER, approvals, transport=httpx.MockTransport(bot.handler))
        await n.handle_update(press("a:apr_1", callback_id="cb1"))
        await n.handle_update(press("a:apr_1", callback_id="cb2"))
        await n._client.aclose()
        return approvals, bot

    approvals, bot = asyncio.run(run())
    assert [c[1] for c in approvals.calls] == ["tg-cb1", "tg-cb2"]  # one attempt per press, no retry
    answers = bot.made("answerCallbackQuery")
    assert [a["text"] for a in answers] == ["Done", "This approval was already approved."]
    edits = bot.made("editMessageText")
    assert len(edits) == 2
    assert "Approved on Telegram" in edits[0]["text"]
    assert "This approval was already approved." in edits[1]["text"]


def test_telegram_early_resolved_skips_buttons_and_logs():
    async def run():
        n, bot = telegram()
        with capture_logs() as logs:
            await n.notify(ev("approval.resolved", {
                "approval": approval_dict(state="approved", decided_by="telegram")
            }))
            await n.notify(ev("approval.requested", {"approval": approval_dict()}))
        await n._client.aclose()
        return bot, logs

    bot, logs = asyncio.run(run())
    (sent,) = bot.made("sendMessage")
    assert "reply_markup" not in sent
    assert sent["text"] == "dsh wants to Edit notes.md (edit): Approved on Telegram"
    assert bot.made("editMessageText") == []
    entry = next(e for e in logs if e["event"] == "telegram_skip_resolved")
    assert entry["approval_id"] == "apr_1"


def test_telegram_early_resolved_memory_is_bounded():
    async def run():
        n, bot = telegram()
        for i in range(501):
            await n.notify(ev("approval.resolved", {
                "approval": approval_dict(id=f"apr_{i}", state="denied", decided_by="telegram")
            }))
        size = len(n._resolved_early)
        await n.notify(ev("approval.requested", {"approval": approval_dict(id="apr_500")}))
        await n.notify(ev("approval.requested", {"approval": approval_dict(id="apr_0")}))
        await n._client.aclose()
        return size, bot

    size, bot = asyncio.run(run())
    assert size == 500
    sends = bot.made("sendMessage")
    assert len(sends) == 2
    assert "reply_markup" not in sends[0]  # still remembered: plain resolved message
    assert "reply_markup" in sends[1]  # oldest dropped: back to normal buttons


def test_telegram_answer_callback_failure_is_logged_not_raised():
    async def run():
        n, bot = telegram()
        bot.fail.add("answerCallbackQuery")
        with capture_logs() as logs:
            await n.handle_update(press("a:apr_1"))
        await n._client.aclose()
        return logs, bot

    logs, bot = asyncio.run(run())
    entry = next(e for e in logs if e["event"] == "telegram_answer_failed")
    assert entry["error"] == "TelegramError"
    dumped = json.dumps(logs, default=str)
    assert TOKEN not in dumped and "api.telegram.org" not in dumped
    assert bot.made("editMessageText")  # the card is still closed


def test_telegram_only_with_both_env_values(monkeypatch):
    for name in ("TELEGRAM_BOT_TOKEN", "TELEGRAM_ALLOWED_USER_ID"):
        monkeypatch.delenv(name, raising=False)
    assert from_env(FakeApprovals()) is None
    monkeypatch.setenv("TELEGRAM_BOT_TOKEN", TOKEN)
    assert from_env(FakeApprovals()) is None
    monkeypatch.setenv("TELEGRAM_ALLOWED_USER_ID", "not a number")
    assert from_env(FakeApprovals()) is None
    monkeypatch.setenv("TELEGRAM_ALLOWED_USER_ID", str(OWNER))
    n = from_env(FakeApprovals())
    assert n is not None and n.allowed_user_id == OWNER
    assert TOKEN not in repr(n)
    asyncio.run(n._client.aclose())


def test_bot_token_is_masked_in_logs():
    assert TOKEN not in _mask(f"POST https://api.telegram.org/bot{TOKEN}/sendMessage")


# ---------------------------------------------------------------- .env loader


def test_env_file_parsing():
    text = (
        '# c\n\nA=1\nexport B = two words \nC="quoted # not a comment"\nD=x # comment\nbad line\n1X=no\nE=\n'
    )
    assert parse_env_file(text) == {
        "A": "1",
        "B": "two words",
        "C": "quoted # not a comment",
        "D": "x",
        "E": "",
    }


def test_env_file_sets_only_missing_names(tmp_path, monkeypatch):
    monkeypatch.setenv("RAFIQ_TEST_KEEP", "from-env")
    monkeypatch.delenv("RAFIQ_TEST_NEW", raising=False)
    f = tmp_path / "with space" / ".env"
    f.parent.mkdir()
    f.write_text("RAFIQ_TEST_KEEP=from-file\nRAFIQ_TEST_NEW=fake-value\n", encoding="utf-8")
    try:
        assert load_env_file(f) == 1
        assert os.environ["RAFIQ_TEST_KEEP"] == "from-env" and os.environ["RAFIQ_TEST_NEW"] == "fake-value"
    finally:
        os.environ.pop("RAFIQ_TEST_NEW", None)
    assert load_env_file(tmp_path / "missing.env") == 0


# ---------------------------------------------------------------- push probe


def test_push_probe_script(capsys):
    import importlib.util
    from pathlib import Path

    path = Path(__file__).resolve().parents[1] / "scripts" / "push_probe.py"
    spec = importlib.util.spec_from_file_location("push_probe", path)
    probe = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(probe)

    assert probe.main(["--new-topic"]) == 0
    assert capsys.readouterr().out.startswith("https://ntfy.sh/rafiq-probe-")

    seen: list[dict] = []
    assert probe.main(["--endpoint", "https://ntfy.sh/t"], send=lambda s, d, k, c: seen.append(s) or 201) == 0
    assert "OK: HTTP 201" in capsys.readouterr().out
    assert seen[0]["endpoint"] == "https://ntfy.sh/t" and seen[0]["keys"]["p256dh"]
    assert probe.main(["--endpoint", "https://ntfy.sh/t"], send=lambda *a: 410) == 1
    out = capsys.readouterr().out
    assert "FAILED: HTTP 410" in out and "PRIVATE" not in out
