import json

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from rafiq.api import stream as stream_mod
from rafiq.app import create_app
from rafiq.config import Settings
from rafiq.contracts.models import Event


def make_client(**settings):
    return TestClient(create_app(Settings(**settings)))


@pytest.fixture
def client():
    with make_client() as c:
        c.token = _pair(c)
        yield c


def _pair(c):
    issued = c.portal.call(c.app.state.pairing.issue_code, "http://pc.test:8787")
    r = c.post("/v1/pair", json={"code": issued.code, "device_name": "test", "platform": "android"})
    return r.json()


def hdr(c):
    return {"Authorization": f"Bearer {c.token['token']}"}


def append(c, n=1, kind="server.notice"):
    async def go():
        return [await c.app.state.events.append(kind, {"level": "info", "text": f"n{i}"}) for i in range(n)]
    return c.portal.call(go)


def append_in_one_tx(c, n):
    async def go():
        async with c.app.state.db.session() as s:
            for i in range(n):
                await c.app.state.events.append("server.notice", {"level": "info", "text": str(i)}, session=s)
    c.portal.call(go)


def recv_event(ws):
    while True:
        frame = ws.receive_json()
        if frame.get("kind") != "ping":
            return Event.model_validate(frame)


def recv_close_code(ws):
    with pytest.raises(WebSocketDisconnect) as exc:
        while True:
            ws.receive_json()
    return exc.value.code


# ---------------------------------------------------------------- GET /v1/events


def test_get_events_since_and_limit(client):
    append(client, 10)
    all_ev = client.get("/v1/events", headers=hdr(client)).json()
    assert [e["seq"] for e in all_ev] == list(range(1, 11))
    page = client.get("/v1/events?since=4&limit=3", headers=hdr(client)).json()
    assert [e["seq"] for e in page] == [5, 6, 7]
    assert client.get("/v1/events?since=10", headers=hdr(client)).json() == []


def test_get_events_caps_limit_at_500(client):
    append_in_one_tx(client, 520)
    assert len(client.get("/v1/events?limit=10000", headers=hdr(client)).json()) == 500


def test_get_events_needs_token(client):
    assert client.get("/v1/events").status_code == 401
    assert client.get("/v1/events?since=-1", headers=hdr(client)).status_code == 422


# ---------------------------------------------------------------- WS /v1/stream


def test_replay_then_live_no_gap_with_50_appended_during_replay(client, monkeypatch):
    monkeypatch.setattr(stream_mod, "MAX_LIMIT", 100)  # replay in pages of 100
    append_in_one_tx(client, 250)
    real = stream_mod._events_since
    calls = {"n": 0}

    async def slow_replay(db, since, limit=100):
        calls["n"] += 1
        if calls["n"] == 2:  # between replay pages: 50 new events are committed and published
            for i in range(50):
                await client.app.state.events.append("server.notice", {"level": "info", "text": f"live{i}"})
        return await real(db, since, limit)

    monkeypatch.setattr(stream_mod, "_events_since", slow_replay)
    with client.websocket_connect("/v1/stream?since=0", headers=hdr(client)) as ws:
        seqs = [recv_event(ws).seq for _ in range(300)]
        assert seqs == list(range(1, 301))
        append(client)
        assert recv_event(ws).seq == 301  # live works, and nothing was sent twice
    assert calls["n"] >= 2


def test_resume_gets_only_missed_events(client):
    append(client, 5)
    with client.websocket_connect("/v1/stream?since=3", headers=hdr(client)) as ws:
        assert [recv_event(ws).seq for _ in range(2)] == [4, 5]
        append(client, 2)
        assert [recv_event(ws).seq for _ in range(2)] == [6, 7]


class _FakeWS:
    def __init__(self):
        self.sent = []

    async def send_text(self, text):
        self.sent.append(json.loads(text)["seq"])


def test_out_of_order_publish_is_filled_from_db(client):
    """Writer B's event (seq 3) is published before writer A's (seq 2): the sender reads 2 from the DB."""
    ev1, ev2, ev3 = append(client, 3)
    fake = _FakeWS()
    sender = stream_mod._Sender(fake, client.app.state.db, since=1)

    async def go():
        await sender.live(ev3)
        await sender.live(ev2)  # late publish of an already-sent event: dropped
        await sender.live(ev3)
    client.portal.call(go)
    assert fake.sent == [2, 3]


def test_bad_token_closes_4401(client):
    for headers in ({}, {"Authorization": "Bearer rfq_wrong"}, {"Authorization": "Basic x"}):
        with client.websocket_connect("/v1/stream", headers=headers) as ws:
            assert recv_close_code(ws) == 4401


def test_ping_arrives(client):
    client.app.state.ping_interval_s = 0.05
    with client.websocket_connect("/v1/stream", headers=hdr(client)) as ws:
        assert ws.receive_json() == {"kind": "ping"}
        assert ws.receive_json() == {"kind": "ping"}


def test_revoked_while_connected_closes_4401(client):
    client.app.state.ping_interval_s = 0.05
    other = _pair(client)
    with client.websocket_connect("/v1/stream", headers=hdr(client)) as ws:
        assert ws.receive_json() == {"kind": "ping"}
        r = client.delete(f"/v1/devices/{client.token['device_id']}",
                          headers={"Authorization": f"Bearer {other['token']}"})
        assert r.status_code == 204
        assert recv_close_code(ws) == 4401


def test_slow_client_is_disconnected(client):
    base = client.app.state.bus.subscriber_count  # the notify hub listens too
    client.app.state.bus.maxsize = 3
    with client.websocket_connect("/v1/stream", headers=hdr(client)) as ws:
        append_in_one_tx(client, 10)  # 10 events published at once into a queue of 3
        assert recv_close_code(ws) == stream_mod.CLOSE_TOO_SLOW
    assert client.app.state.bus.subscriber_count <= base
    # the client reconnects with since=<last seq> and catches up from the database
    client.app.state.bus.maxsize = 1000
    with client.websocket_connect("/v1/stream?since=0", headers=hdr(client)) as ws:
        assert [recv_event(ws).seq for _ in range(10)] == list(range(1, 11))


def test_disconnect_unsubscribes(client):
    base = client.app.state.bus.subscriber_count  # the notify hub listens too
    with client.websocket_connect("/v1/stream", headers=hdr(client)) as ws:
        append(client)
        recv_event(ws)
        assert client.app.state.bus.subscriber_count == base + 1
    for _ in range(50):
        if client.app.state.bus.subscriber_count == base:
            break
        client.portal.call(__import__("anyio").sleep, 0.01)
    assert client.app.state.bus.subscriber_count == base


# ---------------------------------------------------------------- debug emit


def test_debug_emit_is_404_without_rafiq_debug(client):
    assert client.post("/v1/debug/emit", headers=hdr(client), json={"text": "hi"}).status_code == 404


def test_debug_emit_with_rafiq_debug(monkeypatch):
    monkeypatch.setenv("RAFIQ_DEBUG", "1")
    with make_client() as c:
        c.token = _pair(c)
        assert c.post("/v1/debug/emit", json={"text": "x"}).status_code == 401
        with c.websocket_connect("/v1/stream", headers=hdr(c)) as ws:
            r = c.post("/v1/debug/emit", headers=hdr(c), json={"level": "warn", "text": "hello"})
            assert r.status_code == 201
            ev = recv_event(ws)
            assert ev.kind == "server.notice" and ev.data == {"level": "warn", "text": "hello"}
            assert ev.seq == r.json()["seq"]
            assert c.post("/v1/debug/emit", headers=hdr(c)).status_code == 201  # body optional
