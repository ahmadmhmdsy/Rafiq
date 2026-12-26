"""Run Alembic migrations from code (used by tests, and later by `rafiqsham serve` on start)."""

from __future__ import annotations

from pathlib import Path

from alembic import command
from alembic.config import Config

SERVER_DIR = Path(__file__).resolve().parents[2]


def alembic_config(database_url: str | None = None) -> Config:
    cfg = Config(str(SERVER_DIR / "alembic.ini"))
    if database_url:
        cfg.set_main_option("sqlalchemy.url", database_url)
    return cfg


def upgrade_head(database_url: str | None = None) -> None:
    """Synchronous: call from a thread or from outside a running event loop."""
    command.upgrade(alembic_config(database_url), "head")
