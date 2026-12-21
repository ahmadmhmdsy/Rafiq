"""/v1/approvals: list cards and decide them."""

from __future__ import annotations

from typing import Annotated

import structlog
from fastapi import APIRouter, Depends, Query, Request

from rafiq.approvals import ApprovalService
from rafiq.auth.deps import current_device
from rafiq.contracts.models import Approval, ApprovalState, DecisionRequest, Device
from rafiq.db import ApprovalRepo

log = structlog.get_logger("rafiq.api")

router = APIRouter(prefix="/v1/approvals")


def _approvals(request: Request) -> ApprovalService:
    return request.app.state.approvals


@router.get("", response_model=list[Approval], dependencies=[Depends(current_device)])
async def list_approvals(
    request: Request,
    state: Annotated[ApprovalState | None, Query()] = None,
) -> list[Approval]:
    async with request.app.state.db.session() as s:
        return await ApprovalRepo(s).list(state)


@router.post("/{approval_id}/decision", response_model=Approval)
async def decide(
    approval_id: str,
    body: DecisionRequest,
    request: Request,
    device: Annotated[Device, Depends(current_device)],
    service: Annotated[ApprovalService, Depends(_approvals)],
) -> Approval:
    approval = await service.decide(approval_id, body, decided_by=device.id)
    log.info(
        "approval_decided",
        approval_id=approval.id,
        decision=body.decision,
        decided_by=device.id,
        request_id=request.state.request_id,
    )
    return approval
