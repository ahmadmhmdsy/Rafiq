"""In-process fan-out. One bounded asyncio.Queue per subscriber.

A subscriber whose queue is full is dropped (its queue gets a final None); it reconnects with
since=<last seq> and catches up from the database. Publishing never blocks.
"""

from __future__ import annotations

import asyncio
from collections.abc import AsyncIterator

from rafiq.contracts.models import Event

QUEUE_MAX = 1000


class Subscription:
    def __init__(self, bus: EventBus, maxsize: int) -> None:
        self._bus = bus
        self.queue: asyncio.Queue[Event | None] = asyncio.Queue(maxsize=maxsize + 1)  # +1 for the drop marker
        self.maxsize = maxsize
        self.dropped = False

    def _offer(self, event: Event) -> bool:
        if self.queue.qsize() >= self.maxsize:
            self.dropped = True
            self.queue.put_nowait(None)
            return False
        self.queue.put_nowait(event)
        return True

    async def get(self) -> Event | None:
        """Next event, or None once this subscription was dropped or closed."""
        return await self.queue.get()

    async def __aiter__(self) -> AsyncIterator[Event]:
        while (ev := await self.get()) is not None:
            yield ev

    def close(self) -> None:
        self._bus.unsubscribe(self)

    def __enter__(self) -> Subscription:
        return self

    def __exit__(self, *_exc: object) -> None:
        self.close()


class EventBus:
    def __init__(self, maxsize: int = QUEUE_MAX) -> None:
        self.maxsize = maxsize
        self._subs: set[Subscription] = set()

    def subscribe(self) -> Subscription:
        sub = Subscription(self, self.maxsize)
        self._subs.add(sub)
        return sub

    def unsubscribe(self, sub: Subscription) -> None:
        self._subs.discard(sub)

    @property
    def subscriber_count(self) -> int:
        return len(self._subs)

    def publish(self, event: Event) -> None:
        for sub in list(self._subs):
            if not sub._offer(event):
                self._subs.discard(sub)
