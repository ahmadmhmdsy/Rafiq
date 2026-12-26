"""Load <data_dir>/.env into the server's own environment at `rafiqsham serve` start.

Values are never logged, printed or returned: only the number of names loaded. Variables already
set in the environment win over the file. Agents and litellm then get secrets from os.environ.
"""

from __future__ import annotations

import os
from pathlib import Path

import structlog

log = structlog.get_logger("rafiq.secrets")


def parse_env_file(text: str) -> dict[str, str]:
    out: dict[str, str] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("export "):
            line = line[len("export ") :].lstrip()
        name, sep, value = line.partition("=")
        name = name.strip()
        if not sep or not name.replace("_", "").isalnum() or name[0].isdigit():
            continue
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1]
        elif " #" in value:
            value = value.split(" #", 1)[0].rstrip()
        out[name] = value
    return out


def load_env_file(path: Path) -> int:
    """Set the file's variables in os.environ (existing ones win). Returns how many were set."""
    try:
        text = path.read_text(encoding="utf-8-sig")
    except FileNotFoundError:
        return 0
    except Exception as exc:  # noqa: BLE001 - optional .env: log path/type only, never the content, then skip it
        log.warning("env_load_failed", path=str(path), error=type(exc).__name__)
        return 0
    count = 0
    for name, value in parse_env_file(text).items():
        if name not in os.environ:
            os.environ[name] = value
            count += 1
    return count
