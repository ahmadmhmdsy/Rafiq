"""Async engine for SQLite: WAL, busy_timeout 5000 ms, every transaction BEGIN IMMEDIATE.

BEGIN IMMEDIATE takes the write lock at the start, so concurrent writers queue on busy_timeout
instead of failing with SQLITE_BUSY when a read transaction tries to upgrade to a write.
"""

from __future__ import annotations

from collections.abc import AsyncIterator, Callable
from contextlib import asynccontextmanager
from pathlib import Path

import structlog
from sqlalchemy import event
from sqlalchemy.engine.url import make_url
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession, async_sessionmaker, create_async_engine

log = structlog.get_logger("rafiq.db")


def _ensure_parent_dir(url: str) -> None:
    db = make_url(url).database
    if db and db != ":memory:":
        Path(db).parent.mkdir(parents=True, exist_ok=True)


def make_engine(url: str) -> AsyncEngine:
    _ensure_parent_dir(url)
    engine = create_async_engine(url, connect_args={"timeout": 5})

    @event.listens_for(engine.sync_engine, "connect")
    def _on_connect(dbapi_conn, _record) -> None:  # type: ignore[no-untyped-def]
        dbapi_conn.isolation_level = None  # let SQLAlchemy's "begin" hook emit BEGIN itself
        cur = dbapi_conn.cursor()
        cur.execute("PRAGMA journal_mode=WAL")
        cur.execute("PRAGMA busy_timeout=5000")
        cur.execute("PRAGMA foreign_keys=ON")
        cur.close()

    @event.listens_for(engine.sync_engine, "begin")
    def _on_begin(conn) -> None:  # type: ignore[no-untyped-def]
        conn.exec_driver_sql("BEGIN IMMEDIATE")

    return engine


AFTER_COMMIT = "rafiq_after_commit"


def after_commit(session: AsyncSession, callback: Callable[[], None]) -> None:
    """Run callback after this session's transaction commits (dropped on rollback)."""
    session.info.setdefault(AFTER_COMMIT, []).append(callback)


def _event_meta(session: AsyncSession, callback: Callable[[], None]) -> tuple[str | None, int | None]:
    """Best-effort (kind, seq) of the event an after-commit callback publishes.

    EventLog queues a closure holding the Event (with .kind/.seq). Other callbacks fall back
    to the committed EventRow in the session's identity map; unknown callbacks log None.
    """
    for cell in getattr(callback, "__closure__", None) or ():
        try:
            value = cell.cell_contents
        except ValueError:  # empty cell
            continue
        kind, seq = getattr(value, "kind", None), getattr(value, "seq", None)
        if isinstance(kind, str) and isinstance(seq, int) and not isinstance(seq, bool):
            return kind, seq
    rows = [
        row
        for row in getattr(session, "sync_session", session).identity_map.values()
        if getattr(type(row), "__tablename__", None) == "events"
    ]
    if rows:
        row = max(rows, key=lambda item: getattr(item, "seq", -1))
        kind, seq = getattr(row, "kind", None), getattr(row, "seq", None)
        return (
            kind if isinstance(kind, str) else None,
            seq if isinstance(seq, int) and not isinstance(seq, bool) else None,
        )
    return None, None


class Database:
    def __init__(self, url: str) -> None:
        self.url = url
        self.engine = make_engine(url)
        self.sessionmaker = async_sessionmaker(self.engine, expire_on_commit=False)

    @asynccontextmanager
    async def session(self) -> AsyncIterator[AsyncSession]:
        """One unit of work: commits on success, rolls back on error.

        Callbacks queued with after_commit() run only once the commit has succeeded.
        """
        async with self.sessionmaker() as s:
            try:
                async with s.begin():
                    yield s
            except BaseException:
                # Commit (or the body) failed or was cancelled: drop queued callbacks, then re-raise.
                s.info.pop(AFTER_COMMIT, None)
                raise
            for callback in s.info.pop(AFTER_COMMIT, []):
                try:
                    callback()
                except Exception as exc:  # noqa: BLE001 - the transaction already committed; log and keep going
                    kind, seq = _event_meta(s, callback)
                    log.exception("after_commit_failed", kind=kind, seq=seq, error=type(exc).__name__)

    async def create_all(self) -> None:
        """Tests only. Production schema comes from Alembic."""
        from rafiq.db.orm import Base

        async with self.engine.begin() as conn:
            await conn.run_sync(Base.metadata.create_all)

    async def dispose(self) -> None:
        await self.engine.dispose()
