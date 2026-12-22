"""Logging: one structlog/stdlib pipeline for the console and a rotating JSON file.

Secrets are never passed to the logger; as a second line of defence a processor masks anything that
looks like a device token, a Bearer header or a Telegram bot token. Request context (request_id,
method, path) is bound by ASGI middleware and cleared when the request ends.
"""

from __future__ import annotations

import logging
import logging.handlers
import re
import secrets
from collections.abc import Iterator
from contextlib import contextmanager
from pathlib import Path
from typing import Any

import structlog
from starlette.datastructures import MutableHeaders
from starlette.types import ASGIApp, Message, Receive, Scope, Send

_TOKEN = re.compile(r"rfq_[A-Za-z0-9_\-]{8,}")
_BEARER = re.compile(r"(?i)bearer\s+\S+")
_BOT_TOKEN = re.compile(r"(?<!\d)\d{6,12}:[A-Za-z0-9_\-]{30,}")  # Telegram bot token

LOG_LEVELS: dict[str, int] = {
    "DEBUG": logging.DEBUG,
    "INFO": logging.INFO,
    "WARNING": logging.WARNING,
    "ERROR": logging.ERROR,
}

# Flush only our handlers when configure_logging runs again; leave pytest/third-party handlers alone.
_HANDLERS: list[logging.Handler] = []


def _mask(value: Any) -> Any:
    if isinstance(value, str):
        return _BOT_TOKEN.sub("***:***", _BEARER.sub("Bearer ***", _TOKEN.sub("rfq_***", value)))
    if isinstance(value, dict):
        return {key: _mask(item) for key, item in value.items()}
    if isinstance(value, list):
        return [_mask(item) for item in value]
    if isinstance(value, tuple):
        return tuple(_mask(item) for item in value)
    return value


def redact_secrets(_logger: Any, _name: str, event_dict: dict[str, Any]) -> dict[str, Any]:
    return {key: _mask(value) for key, value in event_dict.items()}


def resolve_log_level(level: str | int) -> int:
    """Validate DEBUG/INFO/WARNING/ERROR and return the stdlib level number."""
    if isinstance(level, bool):
        raise ValueError("Invalid log level True; expected DEBUG, INFO, WARNING or ERROR")
    if isinstance(level, int):
        if level in LOG_LEVELS.values():
            return level
        raise ValueError(f"Invalid log level {level!r}; expected DEBUG, INFO, WARNING or ERROR")
    if isinstance(level, str):
        name = level.strip().upper()
        if name in LOG_LEVELS:
            return LOG_LEVELS[name]
        raise ValueError(f"Invalid log level {level!r}; expected DEBUG, INFO, WARNING or ERROR")
    raise ValueError(f"Invalid log level {level!r}; expected DEBUG, INFO, WARNING or ERROR")


def _shared_processors() -> list[Any]:
    return [
        structlog.contextvars.merge_contextvars,
        structlog.processors.add_log_level,
        structlog.processors.TimeStamper(fmt="iso", utc=True),
    ]


def _formatter(renderer: Any, foreign_pre_chain: list[Any]) -> structlog.stdlib.ProcessorFormatter:
    return structlog.stdlib.ProcessorFormatter(
        foreign_pre_chain=foreign_pre_chain,
        processors=[
            structlog.stdlib.ProcessorFormatter.remove_processors_meta,
            structlog.processors.format_exc_info,
            # Redact after the traceback is rendered so secrets inside exception text are masked too.
            redact_secrets,
            renderer,
        ],
    )


def _remove_handlers() -> None:
    root = logging.getLogger()
    for handler in _HANDLERS:
        root.removeHandler(handler)
        handler.close()
    _HANDLERS.clear()


def configure_logging(level: str | int = "INFO", log_dir: Path | None = None) -> None:
    """Install console (stderr) and optional rotating JSON file (<log_dir>/server.log) handlers.

    Safe to call twice: handlers installed by an earlier call are removed and closed first.
    """
    level_no = resolve_log_level(level)
    _remove_handlers()

    # httpx logs every request URL at INFO; Telegram Bot API URLs contain the bot token.
    for name in ("httpx", "httpcore"):
        logging.getLogger(name).setLevel(logging.WARNING)

    shared = _shared_processors()
    console_renderer = structlog.dev.ConsoleRenderer(colors=False)
    console_handler = logging.StreamHandler()
    console_handler.setFormatter(_formatter(console_renderer, shared))

    root = logging.getLogger()
    root.setLevel(level_no)
    root.addHandler(console_handler)
    _HANDLERS.append(console_handler)

    if log_dir is not None:
        logs_path = Path(log_dir)
        logs_path.mkdir(parents=True, exist_ok=True)
        file_handler = logging.handlers.RotatingFileHandler(
            logs_path / "server.log",
            maxBytes=5_000_000,
            backupCount=5,
            encoding="utf-8",
        )
        file_handler.setFormatter(
            _formatter(structlog.processors.JSONRenderer(ensure_ascii=False), shared)
        )
        root.addHandler(file_handler)
        _HANDLERS.append(file_handler)

    structlog.configure(
        processors=[
            *shared,
            structlog.stdlib.ProcessorFormatter.wrap_for_formatter,
        ],
        logger_factory=structlog.stdlib.LoggerFactory(),
        wrapper_class=structlog.stdlib.BoundLogger,
        cache_logger_on_first_use=False,
    )


def reset_logging() -> None:
    """Test helper: remove our handlers and restore structlog's defaults."""
    _remove_handlers()
    structlog.reset_defaults()
    logging.getLogger().setLevel(logging.WARNING)


@contextmanager
def bind_task(task_id: str) -> Iterator[None]:
    """Bind task_id to every log line emitted in this context (agent turns, task services)."""
    with structlog.contextvars.bound_contextvars(task_id=task_id):
        yield


class RequestContextMiddleware:
    """Bind request_id/method/path for HTTP requests and WebSocket connections.

    Pure ASGI middleware so SSE streams are not buffered; the context is bound once at the start
    and cleared after the response finishes. HTTP responses also return the id as X-Request-Id;
    WebSocket connections get the same state/context with method "WEBSOCKET" (no headers to add).
    """

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        kind = scope["type"]
        if kind not in ("http", "websocket"):
            await self.app(scope, receive, send)
            return

        request_id = secrets.token_hex(4)
        method = "WEBSOCKET" if kind == "websocket" else str(scope.get("method", ""))
        path = str(scope.get("path", ""))
        state = scope.setdefault("state", {})
        if state is None:
            state = {}
            scope["state"] = state
        state["request_id"] = request_id

        downstream_send = send
        if kind == "http":

            async def send_with_request_id(message: Message) -> None:
                if message["type"] == "http.response.start":
                    MutableHeaders(scope=message)["X-Request-Id"] = request_id
                await send(message)

            downstream_send = send_with_request_id

        with structlog.contextvars.bound_contextvars(
            request_id=request_id, method=method, path=path
        ):
            await self.app(scope, receive, downstream_send)
