"""B9 security pass: every route but health and pair needs a token; no API description pages
outside debug; no shell and no secret printing in the code (token-in-logs is tested in test_auth)."""

from __future__ import annotations

import re

import pytest
from fastapi.testclient import TestClient
from starlette.routing import WebSocketRoute

from rafiq.app import create_app
from rafiq.config import Settings

PUBLIC = {("GET", "/v1/health"), ("POST", "/v1/pair")}


def walk(routes, prefix: str = ""):  # type: ignore[no-untyped-def]
    """All routes, following included routers (FastAPI 0.168 keeps them nested)."""
    for r in routes:
        if hasattr(r, "original_router"):
            sub = getattr(r.include_context, "prefix", "") or ""
            yield from walk(r.original_router.routes, prefix + sub)
        else:
            yield r, prefix + r.path


def http_routes(app) -> list[tuple[str, str]]:  # type: ignore[no-untyped-def]
    out = []
    for r, path in walk(app.routes):
        if isinstance(r, WebSocketRoute) or not getattr(r, "methods", None):
            continue
        out += [(m, path) for m in sorted(r.methods - {"HEAD"})]
    return out


@pytest.fixture
def client():
    with TestClient(create_app(Settings())) as c:
        yield c


def test_every_route_but_health_and_pair_needs_a_token(client):
    routes = http_routes(client.app)
    assert len(routes) >= 23 and PUBLIC <= set(routes)
    checked = 0
    for method, path in routes:
        if (method, path) in PUBLIC:
            continue
        url = re.sub(r"\{[^}]+\}", "x", path)
        for headers in ({}, {"Authorization": "Bearer rfq_wrong"}):
            resp = client.request(method, url, headers=headers, json={})
            assert resp.status_code == 401, (method, path, resp.status_code)
            assert resp.json()["error"]["code"] == "unauthorized"
        checked += 1
    assert checked == len(routes) - len(PUBLIC)


def test_websocket_routes_are_only_the_authed_stream(client):
    ws = [path for r, path in walk(client.app.routes) if isinstance(r, WebSocketRoute)]
    assert ws == ["/v1/stream"]  # its 4401 close without a token is tested in test_stream


def test_no_api_description_pages_unless_debug(client, monkeypatch):
    for url in ("/docs", "/redoc", "/openapi.json"):
        assert client.get(url).status_code in (401, 404)
    monkeypatch.setenv("RAFIQ_DEBUG", "1")
    with TestClient(create_app(Settings())) as dbg:
        assert dbg.get("/openapi.json").status_code == 200


def test_no_shell_true_and_no_secret_printing_in_the_code():
    from pathlib import Path

    src = Path(__file__).resolve().parents[1] / "rafiq"
    offenders = []
    for f in src.rglob("*.py"):
        text = f.read_text(encoding="utf-8")
        if re.search(r"shell\s*=\s*True|os\.system\(|create_subprocess_shell", text):
            offenders.append(f"{f.name}: shell")
        for line in text.splitlines():
            # printing or logging an env value / token by itself
            if re.search(r"(print|echo|log\.\w+)\(.*(os\.environ\[|getenv\(|\.token\b|api_key)", line):
                offenders.append(f"{f.name}: {line.strip()}")
    assert offenders == []
