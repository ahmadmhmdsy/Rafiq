"""FastAPI application factory."""

from __future__ import annotations

import asyncio
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from fastapi import FastAPI

from rafiq import __version__
from rafiq.agents import AgentRegistry, TaskService, WorktreeManager
from rafiq.api.approvals import router as approvals_router
from rafiq.api.chat import router as chat_router
from rafiq.api.costs import router as costs_router
from rafiq.api.push import router as push_router
from rafiq.api.stream import debug_router
from rafiq.api.stream import router as stream_router
from rafiq.api.tasks import router as tasks_router
from rafiq.approvals import ApprovalService
from rafiq.auth.pairing import PairingService
from rafiq.auth.routes import router as auth_router
from rafiq.config import Settings, get_settings
from rafiq.coordinator import Coordinator
from rafiq.coordinator.service import ensure_memory_dir
from rafiq.db import Database
from rafiq.db.migrate import upgrade_head
from rafiq.errors import install_error_handlers
from rafiq.events import EventBus, EventLog
from rafiq.identity import load_or_create_server_id
from rafiq.logging_setup import RequestContextMiddleware
from rafiq.notify import NotifyHub
from rafiq.notify import telegram as telegram_notify
from rafiq.notify.vapid import VapidKeys, ensure_vapid
from rafiq.notify.webpush import NtfyNotifier
from rafiq.schedule import BriefService, Scheduler


def create_app(settings: Settings | None = None, *, migrate: bool = True, schedule: bool = True) -> FastAPI:
    settings = settings or get_settings()
    server_id = load_or_create_server_id(settings.data_dir)
    db = Database(settings.database_url)
    bus = EventBus()
    events = EventLog(db, bus)
    agents = AgentRegistry(settings)
    approvals = ApprovalService(settings, db, events)
    tasks = TaskService(settings, db, events, registry=agents, worktrees=WorktreeManager(settings),
                        gate=approvals)
    coordinator = Coordinator(settings, db, events, tasks, agents)
    vapid_holder: list[VapidKeys] = []

    def vapid() -> VapidKeys:
        if not vapid_holder:
            vapid_holder.append(ensure_vapid(settings.data_dir))
        return vapid_holder[0]

    notify = NotifyHub(bus, [NtfyNotifier(db, events, vapid, settings.push_contact)])
    briefs = BriefService(db, events, settings.timezone)
    scheduler = Scheduler(briefs, settings.timezone, settings.brief_time)
    tg = telegram_notify.from_env(approvals)
    if tg is not None:
        notify.add(tg)

    @asynccontextmanager
    async def lifespan(_app: FastAPI) -> AsyncIterator[None]:
        if migrate:
            await asyncio.to_thread(upgrade_head, settings.database_url)
        await asyncio.to_thread(ensure_memory_dir, settings.data_dir)
        await asyncio.to_thread(vapid)
        notify.start()
        await approvals.recover()
        await tasks.recover()
        approvals.start()
        if schedule:
            scheduler.start()
        try:
            yield
        finally:
            scheduler.shutdown()
            await coordinator.shutdown()
            await tasks.shutdown()
            await approvals.shutdown()
            await notify.shutdown()
            await db.dispose()

    # The API description pages are public by nature, so they exist only with RAFIQ_DEBUG=1.
    docs = {} if settings.debug else {"docs_url": None, "redoc_url": None, "openapi_url": None}
    app = FastAPI(title="RafiqSham", version=__version__, lifespan=lifespan, **docs)
    app.add_middleware(RequestContextMiddleware)
    app.state.settings = settings
    app.state.server_id = server_id
    app.state.db = db
    app.state.bus = bus
    app.state.events = events
    app.state.agents = agents
    app.state.tasks = tasks
    app.state.approvals = approvals
    app.state.coordinator = coordinator
    app.state.notify = notify
    app.state.vapid = vapid
    app.state.briefs = briefs
    app.state.scheduler = scheduler
    app.state.pairing = PairingService(db, server_id, settings.server_name)
    install_error_handlers(app)

    @app.get("/v1/health")
    async def health() -> dict[str, str]:
        return {
            "status": "ok",
            "version": __version__,
            "server_id": server_id,
            "server_name": settings.server_name,
        }

    app.include_router(auth_router)
    app.include_router(stream_router)
    app.include_router(tasks_router)
    app.include_router(approvals_router)
    app.include_router(chat_router)
    app.include_router(push_router)
    app.include_router(costs_router)
    if settings.debug:
        app.include_router(debug_router)
    return app
