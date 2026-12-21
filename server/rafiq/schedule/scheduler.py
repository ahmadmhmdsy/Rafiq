"""Daily jobs on APScheduler (AsyncIOScheduler, timezone from config).

The only job is the morning list. Jobs get a BriefService and nothing else: they never start
tasks, decide approvals or call agents.
"""

from __future__ import annotations

from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

import structlog
from apscheduler.schedulers.asyncio import AsyncIOScheduler
from apscheduler.triggers.cron import CronTrigger

from rafiq.schedule.brief import BriefService

log = structlog.get_logger("rafiq.schedule")
BRIEF_JOB = "morning-brief"
BRIEF_CATCH_UP_JOB = "brief-catch-up"
CATCH_UP_DELAY_S = 5


def parse_hhmm(value: str) -> tuple[int, int]:
    hour, _, minute = value.strip().partition(":")
    h, m = int(hour), int(minute or 0)
    if not (0 <= h < 24 and 0 <= m < 60):
        raise ValueError(f"brief_time must be HH:MM, got {value!r}")
    return h, m


def utc_now() -> datetime:
    return datetime.now(UTC)


class Scheduler:
    def __init__(self, briefs: BriefService, tz: str, brief_time: str,
                 now: Callable[[], datetime] = utc_now) -> None:
        self.briefs = briefs
        self.tz = tz
        hour, minute = parse_hhmm(brief_time)
        self._brief_hhmm = (hour, minute)
        self._now = now
        self.trigger = CronTrigger(hour=hour, minute=minute, timezone=tz)
        self._sched: AsyncIOScheduler | None = None

    async def morning_brief(self) -> bool:
        try:
            message, _event = await self.briefs.post()
            log.info("brief_posted", message_id=message.id)
            return True
        except Exception:  # noqa: BLE001 - a failed brief must not kill the scheduler
            log.exception("brief_failed")
            return False

    async def catch_up_brief(self) -> None:
        """Post one brief at start-up if today's brief time passed while the server was off."""
        try:
            now = self._now()
            local = now.astimezone(ZoneInfo(self.tz))
            if (local.hour, local.minute) < self._brief_hhmm:
                log.info("brief_catch_up", action="skipped", reason="before_brief_time")
                return
            if await self.briefs.posted_today(now):
                log.info("brief_catch_up", action="skipped", reason="already_posted")
                return
            if await self.morning_brief() is not False:
                log.info("brief_catch_up", action="posted")
        except Exception:  # noqa: BLE001 - a failed catch-up must not stop the scheduler
            log.exception("brief_failed")

    catch_up = catch_up_brief
    brief_catch_up = catch_up_brief
    _catch_up_brief = catch_up_brief
    _catch_up = catch_up_brief
    _brief_catch_up = catch_up_brief

    def start(self) -> None:
        self._sched = AsyncIOScheduler(timezone=self.tz)
        self._sched.add_job(self.morning_brief, self.trigger, id=BRIEF_JOB, coalesce=True,
                            misfire_grace_time=3600, max_instances=1)
        self._sched.add_job(
            self.catch_up_brief, "date",
            run_date=self._now() + timedelta(seconds=CATCH_UP_DELAY_S),
            id=BRIEF_CATCH_UP_JOB, replace_existing=True, max_instances=1,
        )
        self._sched.start()

    def next_brief_at(self):  # type: ignore[no-untyped-def]
        job = self._sched.get_job(BRIEF_JOB) if self._sched else None
        return job.next_run_time if job else None

    def shutdown(self) -> None:
        if self._sched is not None and self._sched.running:
            self._sched.shutdown(wait=False)
        self._sched = None
