"""Tests for the logging foundation: file output, redaction, levels, request ids, unhandled errors."""

from __future__ import annotations

import json
import logging
import re
from pathlib import Path

import pytest
import structlog
from fastapi.testclient import TestClient
from pydantic import ValidationError
from structlog.testing import capture_logs

from rafiq.app import create_app
from rafiq.config import Settings, get_settings
from rafiq.logging_setup import bind_task, configure_logging, reset_logging

TOKEN = "rfq_abcdefgh12345678"
BEARER = "Bearer xyz-secret"
BOT_TOKEN = "123456789:ABCDEFGHIJKLMNOPQRSTUVWXYZabcdef"


@pytest.fixture(autouse=True)
def _clean_logging():
    yield
    reset_logging()


def _entries(log_file: Path) -> list[dict]:
    lines = [line for line in log_file.read_text(encoding="utf-8").splitlines() if line.strip()]
    return [json.loads(line) for line in lines]


def test_console_and_stdlib_logs_go_to_json_file(tmp_path):
    log_dir = tmp_path / "logs"
    configure_logging("INFO", log_dir)
    log = structlog.get_logger("test.logging")
    log.info("hello_structlog", count=2)
    logging.getLogger("stdlib.test").warning("hello_stdlib %s", "world")

    entries = _entries(log_dir / "server.log")
    by_event = {entry["event"]: entry for entry in entries}
    assert {"hello_structlog", "hello_stdlib world"} <= set(by_event)
    for entry in entries:
        assert {"event", "level", "timestamp"} <= set(entry)
    assert by_event["hello_structlog"]["level"] == "info"
    assert by_event["hello_structlog"]["count"] == 2
    assert by_event["hello_stdlib world"]["level"] == "warning"


def test_file_redacts_tokens_and_exception_text(tmp_path):
    log_dir = tmp_path / "logs"
    configure_logging("INFO", log_dir)
    log = structlog.get_logger("test.redact")
    log.info("secret_line", token=TOKEN, auth=BEARER, bot=BOT_TOKEN)
    logging.getLogger("stdlib.redact").error("stdlib token=%s auth=%s bot=%s", TOKEN, BEARER, BOT_TOKEN)
    try:
        raise RuntimeError(f"failure token={TOKEN} auth={BEARER} bot={BOT_TOKEN}")
    except RuntimeError:
        log.exception("secret_exception")

    text = (log_dir / "server.log").read_text(encoding="utf-8")
    for secret in (TOKEN, "xyz-secret", BOT_TOKEN):
        assert secret not in text
    assert "rfq_***" in text
    assert "Bearer ***" in text
    assert "***:***" in text

    entries = _entries(log_dir / "server.log")
    exception_entry = next(entry for entry in entries if entry["event"] == "secret_exception")
    assert "RuntimeError" in exception_entry["exception"]
    assert "failure token=" in exception_entry["exception"]
    assert "xyz-secret" not in exception_entry["exception"]
    assert BOT_TOKEN not in exception_entry["exception"]


def test_log_level_filters_and_is_validated(tmp_path, monkeypatch):
    log_dir = tmp_path / "logs"
    configure_logging("INFO", log_dir)
    log = structlog.get_logger("test.levels")
    log.debug("hidden_debug")
    log.info("visible_info")
    assert {entry["event"] for entry in _entries(log_dir / "server.log")} == {"visible_info"}

    configure_logging("DEBUG", log_dir)
    structlog.get_logger("test.levels").debug("shown_debug")
    assert {entry["event"] for entry in _entries(log_dir / "server.log")} == {
        "visible_info",
        "shown_debug",
    }

    assert Settings(log_level="warning").log_level == "WARNING"
    monkeypatch.setenv("RAFIQ_LOG_LEVEL", "DEBUG")
    get_settings.cache_clear()
    assert Settings().log_level == "DEBUG"
    get_settings.cache_clear()

    monkeypatch.setenv("RAFIQ_LOG_LEVEL", "verbose")
    get_settings.cache_clear()
    with pytest.raises(ValidationError, match="log_level must be one of"):
        Settings()
    get_settings.cache_clear()
    with pytest.raises(ValueError, match="Invalid log level"):
        configure_logging("NOPE")


def test_configure_logging_twice_does_not_duplicate_lines(tmp_path):
    log_dir = tmp_path / "logs"
    configure_logging("INFO", log_dir)
    structlog.get_logger("test.dup").info("first")
    configure_logging("INFO", log_dir)
    structlog.get_logger("test.dup").info("second")

    assert [entry["event"] for entry in _entries(log_dir / "server.log")] == ["first", "second"]


def test_bind_task_and_request_context_reach_the_file(tmp_path):
    log_dir = tmp_path / "logs"
    configure_logging("INFO", log_dir)
    app = create_app(Settings())

    @app.get("/v1/test-log")
    async def route_log() -> dict[str, bool]:
        structlog.get_logger("test.route").info("route_handled")
        return {"ok": True}

    with bind_task("tsk_ctx"):
        structlog.get_logger("test.task").info("task_handled")

    response = TestClient(app).get("/v1/test-log?secret=query-not-logged")
    assert response.status_code == 200
    request_id = response.headers["X-Request-Id"]
    assert re.fullmatch(r"[0-9a-f]{8}", request_id)

    entries = _entries(log_dir / "server.log")
    route_entry = next(entry for entry in entries if entry["event"] == "route_handled")
    assert route_entry["request_id"] == request_id
    assert route_entry["method"] == "GET"
    assert route_entry["path"] == "/v1/test-log"
    assert "query-not-logged" not in json.dumps(route_entry)
    task_entry = next(entry for entry in entries if entry["event"] == "task_handled")
    assert task_entry["task_id"] == "tsk_ctx"


def test_request_ids_are_returned_and_distinct(tmp_path):
    configure_logging("INFO", tmp_path / "logs")
    client = TestClient(create_app(Settings()))
    first = client.get("/v1/health")
    second = client.get("/v1/health")
    assert first.status_code == 200 and second.status_code == 200
    first_id = first.headers["X-Request-Id"]
    second_id = second.headers["X-Request-Id"]
    assert re.fullmatch(r"[0-9a-f]{8}", first_id)
    assert re.fullmatch(r"[0-9a-f]{8}", second_id)
    assert first_id != second_id


def test_unhandled_error_returns_request_id_and_logs_traceback(tmp_path):
    configure_logging("INFO", tmp_path / "logs")
    app = create_app(Settings())

    @app.get("/v1/test-boom")
    async def boom() -> dict[str, bool]:
        raise RuntimeError("boom-for-log")

    with capture_logs() as logs:
        response = TestClient(app, raise_server_exceptions=False).get("/v1/test-boom")

    assert response.status_code == 500
    assert response.json() == {"error": {"code": "invalid", "message": "Internal server error."}}
    request_id = response.headers["X-Request-Id"]
    assert re.fullmatch(r"[0-9a-f]{8}", request_id)
    entry = next(item for item in logs if item["event"] == "unhandled_error")
    assert entry["request_id"] == request_id
    assert entry["method"] == "GET"
    assert entry["path"] == "/v1/test-boom"
    assert entry.get("exc_info") or "exception" in entry

    # The same unhandled error written to the file carries the traceback, not just the type.
    again = TestClient(app, raise_server_exceptions=False).get("/v1/test-boom")
    assert again.status_code == 500
    file_entry = next(
        item for item in _entries(tmp_path / "logs" / "server.log") if item["event"] == "unhandled_error"
    )
    assert file_entry["request_id"] == again.headers["X-Request-Id"]
    assert "Traceback (most recent call last)" in file_entry["exception"]
    assert "RuntimeError: boom-for-log" in file_entry["exception"]


def test_expected_api_errors_log_their_reason(tmp_path):
    configure_logging("INFO", tmp_path / "logs")
    app = create_app(Settings())

    @app.get("/v1/test-invalid")
    async def bad() -> dict[str, bool]:
        from rafiq.errors import invalid

        raise invalid("Unknown repo 'E:/x'. Only repos listed in config.yaml can be used.")

    with capture_logs() as logs:
        response = TestClient(app).get("/v1/test-invalid")
        unauth = TestClient(app).get("/v1/tasks")

    assert response.status_code == 400 and unauth.status_code == 401
    entries = [item for item in logs if item["event"] == "api_error"]
    assert len(entries) == 1  # the 401 is logged as auth_failed, not twice
    assert entries[0]["status"] == 400
    assert entries[0]["code"] == "invalid"
    assert "Unknown repo" in entries[0]["reason"]
