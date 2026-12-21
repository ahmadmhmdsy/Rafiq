"""/v1/push/config and /v1/devices/me/push."""

from __future__ import annotations

from typing import Annotated

import structlog
from fastapi import APIRouter, Depends, Request, Response

from rafiq.auth.deps import current_device
from rafiq.contracts.models import Device, PushMode, PushRegistration
from rafiq.db import DeviceRepo
from rafiq.errors import invalid

log = structlog.get_logger("rafiq.api")

router = APIRouter(prefix="/v1")


@router.get("/push/config", dependencies=[Depends(current_device)])
async def push_config(request: Request) -> dict[str, str]:
    return {"vapid_public_key": request.app.state.vapid().public_key}


@router.put("/devices/me/push", status_code=204)
async def register_push(
    body: PushRegistration, request: Request, device: Annotated[Device, Depends(current_device)]
) -> Response:
    if body.mode == PushMode.NTFY:
        if not (body.endpoint and body.p256dh and body.auth):
            raise invalid("Mode ntfy needs endpoint, p256dh and auth.")
        if not body.endpoint.startswith("https://"):
            raise invalid("The push endpoint must be an https:// URL.")
    else:
        body = PushRegistration(mode=body.mode)  # nothing to keep for telegram / none
    async with request.app.state.db.session() as s:
        await DeviceRepo(s).set_push(device.id, body)
    log.info(
        "push_registered",
        device_id=device.id,
        provider=body.mode.value,
        request_id=request.state.request_id,
    )
    return Response(status_code=204)
