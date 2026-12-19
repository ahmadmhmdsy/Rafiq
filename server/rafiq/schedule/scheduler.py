"""Daily jobs on APScheduler (AsyncIOScheduler, timezone from config).

The only job is the morning list. Jobs get a BriefService and nothing else: they never start
tasks, decide approvals or call agents.
"""

from __future__ import annotations

import structlog
from apscheduler.schedulers.asyncio import AsyncIOScheduler
from apscheduler.triggers.cron import CronTrigger

from rafiq.schedule.brief import BriefService

log = structlog.get_logger("rafiq.schedule")
BRIEF_JOB = "morning-brief"


def parse_hhmm(value: str) -> tuple[int, int]:
    hour, _, minute = value.strip().partition(":")
    h, m = int(hour), int(minute or 0)
    if not (0 <= h < 24 and 0 <= m < 60):
        raise ValueError(f"brief_time must be HH:MM, got {value!r}")
    return h, m


class Scheduler:
    def __init__(self, briefs: BriefService, tz: str, brief_time: str) -> None:
        self.briefs = briefs
        self.tz = tz
        hour, minute = parse_hhmm(brief_time)
        self.trigger = CronTrigger(hour=hour, minute=minute, timezone=tz)
        self._sched: AsyncIOScheduler | None = None

    async def morning_brief(self) -> None:
        try:
            message, _event = await self.briefs.post()
            log.info("brief_posted", message_id=message.id)
        except Exception as exc:  # noqa: BLE001 - a failed brief must not kill the scheduler
            log.warning("brief_failed", error=type(exc).__name__)

    def start(self) -> None:
        self._sched = AsyncIOScheduler(timezone=self.tz)
        self._sched.add_job(self.morning_brief, self.trigger, id=BRIEF_JOB, coalesce=True,
                            misfire_grace_time=3600, max_instances=1)
        self._sched.start()

    def next_brief_at(self):  # type: ignore[no-untyped-def]
        job = self._sched.get_job(BRIEF_JOB) if self._sched else None
        return job.next_run_time if job else None

    def shutdown(self) -> None:
        if self._sched is not None and self._sched.running:
            self._sched.shutdown(wait=False)
        self._sched = None
