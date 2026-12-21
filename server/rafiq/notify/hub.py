"""NotifyHub: event bus -> notifiers, fire and forget, in order per notifier."""

from __future__ import annotations

import asyncio
from typing import Any

import structlog

from rafiq.contracts.models import Event
from rafiq.events import EventBus
from rafiq.notify.base import wants

log = structlog.get_logger("rafiq.notify")

QUEUE_MAX = 500
EXTRA_KINDS = {"approval.resolved"}  # not alerts; lets Telegram close its Approve/Deny buttons


class NotifyHub:
    def __init__(self, bus: EventBus, notifiers: list[Any] | None = None) -> None:
        self.bus = bus
        self.notifiers: list[Any] = list(notifiers or [])
        self._queues: dict[int, asyncio.Queue[Event]] = {}
        self._tasks: list[asyncio.Task[None]] = []

    def add(self, notifier: Any) -> None:
        self.notifiers.append(notifier)
        if self._tasks:
            self._start_worker(notifier)

    def start(self) -> None:
        if self._tasks:
            return
        self._tasks.append(asyncio.create_task(self._listen(), name="notify-hub"))
        for n in self.notifiers:
            self._start_worker(n)
        for n in self.notifiers:
            if hasattr(n, "start"):
                n.start()

    async def shutdown(self) -> None:
        for n in self.notifiers:
            if hasattr(n, "shutdown"):
                try:
                    await n.shutdown()
                except asyncio.CancelledError:
                    raise
                except Exception:
                    log.exception(
                        "notifier_shutdown_failed", notifier=getattr(n, "name", type(n).__name__)
                    )
        for t in self._tasks:
            t.cancel()
        # Cancelled tasks are expected; unexpected failures are logged below.
        results = await asyncio.gather(*self._tasks, return_exceptions=True)
        for result in results:
            if isinstance(result, BaseException) and not isinstance(result, asyncio.CancelledError):
                try:
                    raise result
                except BaseException:  # noqa: BLE001 - log the task's failure with its traceback
                    log.exception("notify_task_failed", error=type(result).__name__)
        self._tasks.clear()
        self._queues.clear()

    async def drain(self) -> None:
        """Wait until every queued event was handed to its notifier (tests)."""
        for q in list(self._queues.values()):
            await q.join()

    def _start_worker(self, notifier: Any) -> None:
        q: asyncio.Queue[Event] = asyncio.Queue(maxsize=QUEUE_MAX)
        self._queues[id(notifier)] = q
        self._tasks.append(asyncio.create_task(self._work(notifier, q), name=f"notify-{notifier.name}"))

    def dispatch(self, event: Event) -> None:
        if not (wants(event) or event.kind in EXTRA_KINDS):
            return
        for n in self.notifiers:
            q = self._queues.get(id(n))
            if q is None:
                continue
            try:
                q.put_nowait(event)
            except asyncio.QueueFull:
                log.warning("notify_queue_full", notifier=n.name, seq=event.seq)

    async def _listen(self) -> None:
        while True:
            sub = self.bus.subscribe()
            try:
                async for event in sub:
                    self.dispatch(event)
            except asyncio.CancelledError:
                raise
            except Exception:
                log.exception("notify_listen_failed")
            finally:
                sub.close()
            log.warning("notify_subscription_dropped")  # too slow: resubscribe, newer events still go out

    @staticmethod
    async def _work(notifier: Any, q: asyncio.Queue[Event]) -> None:
        while True:
            event = await q.get()
            try:
                await notifier.notify(event)
            except asyncio.CancelledError:
                raise
            except Exception as exc:  # noqa: BLE001 - a broken notifier only logs
                log.exception(
                    "notify_failed",
                    notifier=notifier.name,
                    kind=event.kind,
                    seq=event.seq,
                    error=type(exc).__name__,
                )
            finally:
                q.task_done()
