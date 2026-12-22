import asyncio
import re
from datetime import timedelta
from urllib.parse import parse_qs, unquote, urlparse

import pytest
import structlog
from fastapi.testclient import TestClient
from structlog.contextvars import merge_contextvars
from structlog.testing import capture_logs
from typer.testing import CliRunner

from rafiq.app import create_app
from rafiq.auth.ratelimit import FailureLimiter
from rafiq.auth.secrets import new_pairing_code, sha256_hex
from rafiq.cli import app as cli_app
from rafiq.config import Settings
from rafiq.contracts.models import PairResponse
from rafiq.db import DeviceRepo
from rafiq.logging_setup import redact_secrets

AUTHED_ROUTES = [("GET", "/v1/me"), ("GET", "/v1/devices"), ("DELETE", "/v1/devices/dev_x")]


@pytest.fixture
def client():
    with TestClient(create_app(Settings())) as c:
        yield c


def issue(client, base="http://pc.test:8787"):
    app = client.app
    return client.portal.call(app.state.pairing.issue_code, base)


def pair(client, code, name="Pixel 8"):
    return client.post("/v1/pair", json={"code": code, "device_name": name, "platform": "android"})


def auth(token):
    return {"Authorization": f"Bearer {token}"}


def assert_error(resp, status, code):
    assert resp.status_code == status, resp.text
    body = resp.json()
    assert set(body) == {"error"} and body["error"]["code"] == code and body["error"]["message"]


def test_full_pair_flow(client):
    issued = issue(client)
    assert re.fullmatch(r"[A-Z2-7]{32}", issued.code)
    q = parse_qs(urlparse(issued.link).query)
    assert issued.link.startswith("rafiq://pair?")
    sid = client.app.state.server_id
    assert q == {"v": ["1"], "u": ["http://pc.test:8787"], "c": [issued.code], "s": [sid]}
    assert "%3A%2F%2F" in issued.link  # base URL is url-encoded

    resp = pair(client, issued.code)
    assert resp.status_code == 200, resp.text
    data = PairResponse.model_validate(resp.json())
    assert re.fullmatch(r"rfq_[A-Za-z0-9_\-]{43}", data.token)
    assert data.server_id == client.app.state.server_id

    me = client.get("/v1/me", headers=auth(data.token))
    assert me.status_code == 200 and me.json()["id"] == data.device_id and me.json()["name"] == "Pixel 8"
    devices = client.get("/v1/devices", headers=auth(data.token)).json()
    assert [d["id"] for d in devices] == [data.device_id]

    async def stored():
        async with client.app.state.db.session() as s:
            code = await DeviceRepo(s).get_pairing_code(sha256_hex(issued.code))
            dev = await DeviceRepo(s).auth_by_token_hash(sha256_hex(data.token))
            return code, dev
    code_row, dev = client.portal.call(stored)
    assert code_row.used_at is not None and dev.id == data.device_id  # only hashes are stored


def test_code_is_single_use(client):
    issued = issue(client)
    assert pair(client, issued.code).status_code == 200
    assert_error(pair(client, issued.code), 409, "conflict")


def test_expired_code_fails(client):
    async def add_expired():
        code = new_pairing_code()
        async with client.app.state.db.session() as s:
            await DeviceRepo(s).add_pairing_code(sha256_hex(code), timedelta(minutes=-1))
        return code
    code = client.portal.call(add_expired)
    assert_error(pair(client, code), 410, "expired")


def test_sixth_wrong_try_in_a_minute_is_rate_limited(client):
    for _ in range(5):
        assert_error(pair(client, new_pairing_code()), 400, "invalid")
    assert_error(pair(client, new_pairing_code()), 429, "rate_limited")
    # even a valid code is refused while the limit holds
    assert_error(pair(client, issue(client).code), 429, "rate_limited")


def test_limiter_window_slides():
    now = [0.0]
    lim = FailureLimiter(max_failures=5, window_s=60, clock=lambda: now[0])
    for _ in range(5):
        lim.fail("ip")
    assert lim.blocked("ip") and not lim.blocked("other")
    now[0] = 60.5
    assert not lim.blocked("ip")


def test_revoked_token_gets_401_on_every_route(client):
    token = pair(client, issue(client).code).json()
    other = pair(client, issue(client).code).json()
    assert client.delete(f"/v1/devices/{token['device_id']}", headers=auth(other["token"])).status_code == 204
    for method, path in AUTHED_ROUTES:
        assert_error(client.request(method, path, headers=auth(token["token"])), 401, "unauthorized")
    # the other device still works, and revoking twice is not_found
    assert client.get("/v1/me", headers=auth(other["token"])).status_code == 200
    assert_error(client.delete(f"/v1/devices/{token['device_id']}", headers=auth(other["token"])), 404,
                 "not_found")


def test_device_revokes_itself_with_its_own_token(client):
    """B07: Forget server reuses DELETE /v1/devices/{own id}; the deleting token dies with it."""
    own = pair(client, issue(client).code).json()
    other = pair(client, issue(client).code).json()
    with capture_logs([merge_contextvars]) as logs:
        r = client.delete(f"/v1/devices/{own['device_id']}", headers=auth(own["token"]))
        assert r.status_code == 204
        me = client.get("/v1/me", headers=auth(own["token"]))
        devices = client.get("/v1/devices", headers=auth(other["token"]))
        again = client.delete(f"/v1/devices/{own['device_id']}", headers=auth(other["token"]))

    assert_error(me, 401, "unauthorized")
    assert devices.status_code == 200
    remaining = [d["id"] for d in devices.json()]
    assert own["device_id"] not in remaining and other["device_id"] in remaining
    assert_error(again, 404, "not_found")

    revoked = [e for e in logs if e["event"] == "device_revoked"]
    assert len(revoked) == 1
    assert revoked[0]["device_id"] == own["device_id"]
    assert revoked[0]["request_id"] == r.headers["X-Request-Id"]
    failures = [e for e in logs if e["event"] == "auth_failed"]
    revoked_failure = next(e for e in failures if e["reason"] == "revoked")
    assert revoked_failure["device_id"] == own["device_id"]
    assert revoked_failure["request_id"] == me.headers["X-Request-Id"]
    text = repr(logs)
    for secret in (own["token"], other["token"]):
        assert secret not in text


@pytest.mark.parametrize("headers", [{}, {"Authorization": "Bearer rfq_nope"}, {"Authorization": "Basic abc"},
                                     {"Authorization": "rfq_x"}])
def test_missing_or_bad_token_is_401(client, headers):
    for method, path in AUTHED_ROUTES:
        resp = client.request(method, path, headers=headers)
        assert_error(resp, 401, "unauthorized")


def test_error_envelope_for_framework_errors(client):
    assert_error(client.get("/v1/nothing-here"), 404, "not_found")
    assert_error(client.post("/v1/pair", json={"device_name": "x"}), 422, "invalid")
    assert_error(client.post("/v1/pair", content=b"not json", headers={"content-type": "application/json"}),
                 422, "invalid")


def test_last_seen_updated_at_most_once_a_minute(client):
    token = pair(client, issue(client).code).json()
    first = client.get("/v1/me", headers=auth(token["token"])).json()["last_seen_at"]
    assert first is not None

    async def set_last_seen(value):
        from sqlalchemy import update

        from rafiq.db.orm import DeviceRow
        async with client.app.state.db.session() as s:
            await s.execute(update(DeviceRow).values(last_seen_at=value))
    client.portal.call(set_last_seen, "2000-01-01T00:00:00Z")
    assert client.get("/v1/me", headers=auth(token["token"])).json()["last_seen_at"] != "2000-01-01T00:00:00Z"
    recent = client.get("/v1/me", headers=auth(token["token"])).json()["last_seen_at"]
    client.portal.call(set_last_seen, recent)
    assert client.get("/v1/me", headers=auth(token["token"])).json()["last_seen_at"] == recent


def test_tokens_and_codes_never_logged(client):
    with capture_logs() as logs:
        issued = issue(client)
        token = pair(client, issued.code).json()["token"]
        pair(client, issued.code)  # reuse
        bad = new_pairing_code()
        pair(client, bad)
        client.get("/v1/me", headers=auth(token))
        client.get("/v1/me", headers=auth(token + "x"))
    assert {e["event"] for e in logs} >= {"pairing_code_issued", "device_paired", "pair_failed"}
    text = repr(logs)
    for secret in (issued.code, token, token[4:], bad, sha256_hex(token), sha256_hex(issued.code)):
        assert secret not in text


def test_redaction_processor_masks_tokens():
    event = {"event": "x", "h": "Bearer rfq_abcdefghijk", "t": "got rfq_abcdefghijk"}
    out = redact_secrets(None, "info", event)
    assert "abcdefghijk" not in repr(out)


def test_cli_pair_prints_qr_and_link(monkeypatch):
    structlog.reset_defaults()
    result = CliRunner().invoke(cli_app, ["pair", "--url", "https://pc.tail.ts.net"])
    assert result.exit_code == 0, result.output
    link = next(line for line in result.output.splitlines() if line.startswith("rafiq://pair?"))
    q = parse_qs(urlparse(link).query)
    assert unquote(q["u"][0]) == "https://pc.tail.ts.net" and re.fullmatch(r"[A-Z2-7]{32}", q["c"][0])
    assert "█" in result.output or "▀" in result.output or "▄" in result.output  # QR blocks


def test_cli_pair_without_url_warns_emulator():
    result = CliRunner().invoke(cli_app, ["pair"])
    assert result.exit_code == 0
    assert "10.0.2.2" in result.output and "emulator" in result.output


def test_cli_devices_list_and_revoke(client):
    token = pair(client, issue(client).code).json()
    runner = CliRunner()
    listed = runner.invoke(cli_app, ["devices", "list"])
    assert token["device_id"] in listed.output
    revoked = runner.invoke(cli_app, ["devices", "revoke", token["device_id"]])
    assert revoked.exit_code == 0
    assert_error(client.get("/v1/me", headers=auth(token["token"])), 401, "unauthorized")
    again = runner.invoke(cli_app, ["devices", "revoke", token["device_id"]])
    assert again.exit_code == 1


def test_serve_refuses_lan_without_flag(monkeypatch):
    monkeypatch.setenv("RAFIQ_BIND_HOST", "0.0.0.0")
    result = CliRunner().invoke(cli_app, ["serve"])
    assert result.exit_code == 2 and "--allow-lan" in result.output


def test_serve_allow_lan_warns(monkeypatch):
    monkeypatch.setenv("RAFIQ_BIND_HOST", "0.0.0.0")
    calls = {}
    import uvicorn
    monkeypatch.setattr(uvicorn, "run", lambda *a, **k: calls.update(k))
    result = CliRunner().invoke(cli_app, ["serve", "--allow-lan"])
    assert result.exit_code == 0, result.output
    assert "NOT encrypted" in result.output and calls["host"] == "0.0.0.0"
    asyncio.set_event_loop_policy(None)
