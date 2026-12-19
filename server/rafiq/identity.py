"""Server identity: an id generated once and kept in <data_dir>/server_id."""

from __future__ import annotations

from pathlib import Path

from ulid import ULID


def load_or_create_server_id(data_dir: Path) -> str:
    data_dir.mkdir(parents=True, exist_ok=True)
    path = data_dir / "server_id"
    if path.exists():
        value = path.read_text(encoding="utf-8").strip()
        if value:
            return value
    value = f"srv_{ULID()}"
    tmp = path.with_suffix(".tmp")
    tmp.write_text(value + "\n", encoding="utf-8")
    tmp.replace(path)
    return value
