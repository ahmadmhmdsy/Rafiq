"""/v1/pair, /v1/me, /v1/devices."""

from __future__ import annotations

from typing import Annotated

import structlog
from fastapi import APIRouter, Depends, Request, Response

from rafiq.auth.deps import current_device
from rafiq.contracts.models import Device, PairRequest, PairResponse
from rafiq.db import DeviceRepo
from rafiq.errors import not_found

log = structlog.get_logger("rafiq.auth")

router = APIRouter(prefix="/v1")
CurrentDevice = Annotated[Device, Depends(current_device)]


@router.post("/pair", response_model=PairResponse)
async def pair(body: PairRequest, request: Request) -> PairResponse:
    client_ip = request.client.host if request.client else "unknown"
    return await request.app.state.pairing.pair(body, client_ip)


@router.get("/me", response_model=Device)
async def me(device: CurrentDevice) -> Device:
    return device


@router.get("/devices", response_model=list[Device])
async def devices(request: Request, _device: CurrentDevice) -> list[Device]:
    async with request.app.state.db.session() as s:
        return await DeviceRepo(s).list_active()


@router.delete("/devices/{device_id}", status_code=204)
async def revoke_device(device_id: str, request: Request, _device: CurrentDevice) -> Response:
    async with request.app.state.db.session() as s:
        if not await DeviceRepo(s).revoke(device_id):
            raise not_found(f"No active device {device_id}.")
    log.info("device_revoked", device_id=device_id, request_id=request.state.request_id)
    return Response(status_code=204)
