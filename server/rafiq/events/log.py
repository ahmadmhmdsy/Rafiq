"""EventLog: the only writer of the events table.

append() writes the event row inside the caller's transaction (same commit as the state change
that caused it). The event is published to the EventBus only after that transaction commits; on
rollback it is discarded. The session must come from Database.session().
"""

from __future__ import annotations

import json
from typing import Any

from sqlalchemy.ext.asyncio import AsyncSession

from rafiq.contracts.models import Event
from rafiq.db.engine import Database, after_commit
from rafiq.db.orm import EventRow
from rafiq.db.repos import event_from_row
from rafiq.events.bus import EventBus
from rafiq.ids import new_id, now_iso


class EventLog:
    def __init__(self, db: Database, bus: EventBus) -> None:
        self.db = db
        self.bus = bus

    async def append(
        self, kind: str, data: dict[str, Any], task_id: str | None = None, session: AsyncSession | None = None
    ) -> Event:
        if session is None:
            async with self.db.session() as s:
                return await self.append(kind, data, task_id=task_id, session=s)

        row = EventRow(id=new_id("evt"), ts=now_iso(), kind=kind, task_id=task_id,
                       data_json=json.dumps(data, ensure_ascii=False))
        session.add(row)
        await session.flush()  # assigns seq
        ev = event_from_row(row)
        after_commit(session, lambda: self.bus.publish(ev))
        return ev
