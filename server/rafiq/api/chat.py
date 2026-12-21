"""/v1/chat and /v1/chat/messages."""

from __future__ import annotations

from typing import Annotated

import structlog
from fastapi import APIRouter, Depends, Query, Request
from fastapi.responses import JSONResponse

from rafiq.auth.deps import current_device
from rafiq.contracts.models import ChatMessage, ChatRequest

log = structlog.get_logger("rafiq.api")

router = APIRouter(prefix="/v1/chat", dependencies=[Depends(current_device)])


@router.post("", status_code=202)
async def post_chat(body: ChatRequest, request: Request) -> JSONResponse:
    msg = await request.app.state.coordinator.post(body.text, body.client_msg_id)
    log.info("chat_posted", message_id=msg.id, request_id=request.state.request_id)
    return JSONResponse({"message_id": msg.id}, status_code=202)


@router.get("/messages", response_model=list[ChatMessage])
async def chat_messages(
    request: Request,
    before: str | None = None,
    limit: Annotated[int, Query(ge=1, le=200)] = 50,
) -> list[ChatMessage]:
    return await request.app.state.coordinator.history(before, limit)
