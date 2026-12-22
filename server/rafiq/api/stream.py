"""Client event API: GET /v1/events, WS /v1/stream and the debug-only POST /v1/debug/emit.

Stream ordering: subscribe to the bus first, then replay from the database, then forward live
events, skipping any with seq <= the last one sent. Events are published after commit, so two
writers can publish slightly out of seq order. When a live event jumps past last+1, the missing
events are already committed (writers are serialized by BEGIN IMMEDIATE), so they are read back
from the database and sent first. The client never sees a gap or a duplicate.
"""

from __future__ import annotations

import asyncio
import contextlib
from typing import Annotated, Literal

import structlog
from fastapi import APIRouter, Depends, Query, Request, WebSocket, WebSocketDisconnect
from pydantic import BaseModel, Field
from starlette.websockets import WebSocketState

from rafiq.auth.deps import bearer_token, current_device, device_for_token
from rafiq.contracts.models import Device, Event
from rafiq.db import Database, EventRepo

log = structlog.get_logger(__name__)

router = APIRouter(prefix="/v1")
debug_router = APIRouter(prefix="/v1/debug")
CurrentDevice = Annotated[Device, Depends(current_device)]

MAX_LIMIT = 500
PING_INTERVAL_S = 25.0
CLOSE_UNAUTHORIZED = 4401
CLOSE_TOO_SLOW = 1013  # "try again later": the client reconnects with since=<last seq>
PING_FRAME = '{"kind":"ping"}'


async def _events_since(db: Database, since: int, limit: int = MAX_LIMIT) -> list[Event]:
    async with db.session() as s:
        return await EventRepo(s).since(since, limit)


@router.get("/events")
async def list_events(
    request: Request,
    _device: CurrentDevice,
    since: Annotated[int, Query(ge=0)] = 0,
    limit: Annotated[int, Query(ge=1)] = MAX_LIMIT,
) -> list[Event]:
    return await _events_since(request.app.state.db, since, min(limit, MAX_LIMIT))


class _Sender:
    """Sends events in seq order with no duplicates, filling gaps from the database."""

    def __init__(self, ws: WebSocket, db: Database, since: int) -> None:
        self.ws, self.db, self.last = ws, db, since

    async def send(self, ev: Event) -> None:
        if ev.seq <= self.last:
            return
        await self.ws.send_text(ev.model_dump_json())
        self.last = ev.seq

    async def replay(self) -> None:
        while batch := await _events_since(self.db, self.last):
            for ev in batch:
                await self.send(ev)
            if len(batch) < MAX_LIMIT:
                return

    async def live(self, ev: Event) -> None:
        if ev.seq > self.last + 1:
            for missed in await _events_since(self.db, self.last, ev.seq - self.last):
                if missed.seq < ev.seq:
                    await self.send(missed)
        await self.send(ev)


@router.websocket("/stream")
async def stream(ws: WebSocket, since: Annotated[int, Query(ge=0)] = 0) -> None:
    app = ws.app
    db: Database = app.state.db
    request_id = getattr(ws.state, "request_id", None)
    token = bearer_token(ws)
    device = await device_for_token(db, token)
    await ws.accept()
    if device is None:
        log.warning("stream_rejected", request_id=request_id, reason="unauthorized")
        await ws.close(CLOSE_UNAUTHORIZED, "unauthorized")
        return

    log.info("stream_opened", request_id=request_id, device_id=device.id, since=since)
    interval: float = getattr(app.state, "ping_interval_s", PING_INTERVAL_S)
    sub = app.state.bus.subscribe()  # subscribe BEFORE replay: nothing published meanwhile is lost
    sender = _Sender(ws, db, since)
    reader = asyncio.create_task(_drain(ws))  # notices the client going away
    close_code: int | None = None
    reason = "normal"
    try:
        await sender.replay()
        loop = asyncio.get_running_loop()
        next_ping = loop.time() + interval
        while True:
            getter = asyncio.ensure_future(sub.get())
            done, _ = await asyncio.wait(
                {getter, reader}, timeout=max(0.0, next_ping - loop.time()),
                return_when=asyncio.FIRST_COMPLETED,
            )
            if reader in done:
                getter.cancel()
                reason = "client_gone"
                break
            if getter in done:
                ev = getter.result()
                if ev is None:  # queue filled up: the bus dropped us
                    log.info("stream_slow_client_dropped", device_id=device.id, last_seq=sender.last)
                    close_code = CLOSE_TOO_SLOW
                    reason = "slow_client"
                    break
                await sender.live(ev)
            else:
                getter.cancel()
            if loop.time() >= next_ping:
                if await device_for_token(db, token) is None:  # revoked while connected
                    close_code = CLOSE_UNAUTHORIZED
                    reason = "revoked"
                    break
                await ws.send_text(PING_FRAME)
                next_ping = loop.time() + interval
    except asyncio.CancelledError:
        reason = "server_shutdown"
        if reader.done():
            reason = "client_gone"
        else:
            # A client disconnect and the task cancellation can race (TestClient cancels right
            # after queueing the disconnect frame); give the reader one turn to see it.
            with contextlib.suppress(asyncio.CancelledError):
                await asyncio.sleep(0)
                if reader.done():
                    reason = "client_gone"
        raise
    except (WebSocketDisconnect, RuntimeError, ConnectionError):
        reason = "client_gone"
    except Exception:
        reason = "failed"
        log.exception("stream_failed", request_id=request_id, device_id=device.id)
        raise
    finally:
        try:
            sub.close()
            reader.cancel()
            try:
                await reader
            except asyncio.CancelledError:
                # Cleanup cancels the reader; only propagate if we ourselves are being cancelled.
                current = asyncio.current_task()
                if current is not None and current.cancelling():
                    raise
            except Exception:
                log.exception("stream_reader_failed", device_id=device.id)
            if close_code is not None and ws.client_state == WebSocketState.CONNECTED:
                with contextlib.suppress(Exception):
                    # Best effort: the client may vanish between the state check and close().
                    await ws.close(close_code)
        finally:
            log.info(
                "stream_closed", request_id=request_id, device_id=device.id, since=since,
                last_seq=sender.last, close_code=close_code, reason=reason,
            )


async def _drain(ws: WebSocket) -> None:
    """Read and ignore client frames until the client disconnects."""
    with contextlib.suppress(WebSocketDisconnect, RuntimeError):
        # The client leaving is the normal end of this task; the stream loop notices it and stops.
        while True:
            msg = await ws.receive()
            if msg["type"] == "websocket.disconnect":
                return


class NoticeIn(BaseModel):
    level: Literal["info", "warn", "error"] = "info"
    text: str = Field(default="debug notice", max_length=2000)


@debug_router.post("/emit", status_code=201)
async def debug_emit(request: Request, _device: CurrentDevice, body: NoticeIn | None = None) -> Event:
    body = body or NoticeIn()
    return await request.app.state.events.append("server.notice", body.model_dump())
