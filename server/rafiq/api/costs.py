"""GET /v1/costs?days=7: spend per local day (config timezone), oldest first."""

from __future__ import annotations

from fastapi import APIRouter, Depends, Query, Request

from rafiq.auth.deps import current_device
from rafiq.contracts.models import CostDay
from rafiq.db import CostRepo

router = APIRouter(prefix="/v1")


@router.get("/costs", dependencies=[Depends(current_device)])
async def costs(request: Request, days: int = Query(7, ge=1, le=366)) -> list[CostDay]:
    app = request.app
    async with app.state.db.session() as s:
        return await CostRepo(s).days(days, tz=app.state.settings.timezone)
