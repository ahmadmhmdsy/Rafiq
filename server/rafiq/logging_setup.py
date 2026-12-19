"""structlog setup. Secrets are never passed to the logger; as a second line of defence a processor
masks anything that looks like a device token or a Bearer header."""

from __future__ import annotations

import logging
import re
from typing import Any

import structlog

_TOKEN = re.compile(r"rfq_[A-Za-z0-9_\-]{8,}")
_BEARER = re.compile(r"(?i)bearer\s+\S+")


def _mask(value: Any) -> Any:
    if isinstance(value, str):
        return _BEARER.sub("Bearer ***", _TOKEN.sub("rfq_***", value))
    return value


def redact_secrets(_logger: Any, _name: str, event_dict: dict[str, Any]) -> dict[str, Any]:
    return {k: _mask(v) for k, v in event_dict.items()}


def configure_logging(level: int = logging.INFO) -> None:
    structlog.configure(
        processors=[
            structlog.contextvars.merge_contextvars,
            structlog.processors.add_log_level,
            structlog.processors.TimeStamper(fmt="iso", utc=True),
            redact_secrets,
            structlog.dev.ConsoleRenderer(colors=False),
        ],
        wrapper_class=structlog.make_filtering_bound_logger(level),
        cache_logger_on_first_use=True,
    )
