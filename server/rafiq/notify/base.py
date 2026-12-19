"""The Notifier interface. Payloads carry ids only, never content (contracts.md section 6)."""

from __future__ import annotations

from typing import Protocol

from rafiq.contracts.models import Approval, Event


class Notifier(Protocol):
    async def approval_requested(self, approval: Approval, event: Event) -> None: ...


class NoneNotifier:
    """Push mode `none`: the app only learns about approvals from the event stream."""

    async def approval_requested(self, approval: Approval, event: Event) -> None:
        return None
