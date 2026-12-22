"""The Notifier interface and which events are worth a notification.

Push payloads carry ids only, never content (contracts.md section 6).
"""

from __future__ import annotations

from typing import Protocol

from rafiq.contracts.models import Event, PushPayload

ALERT_STATES = {"needs_you", "blocked", "failed", "done"}
NOTIFY_KINDS = {"approval.requested", "task.updated", "brief.posted"}


def wants(event: Event) -> bool:
    """approval.requested, brief.posted, and task.updated into needs_you / blocked / failed / done.

    A task that waits on an approval is covered by approval.requested, so that task.updated is
    skipped (one notification per approval, not two).
    """
    if event.kind in ("approval.requested", "brief.posted"):
        return True
    if event.kind == "task.updated":
        task = event.data.get("task") or {}
        if task.get("state") not in ALERT_STATES:
            return False
        return not (task.get("state") == "needs_you" and task.get("needs_you_reason") == "approval")
    return False


def push_payload(event: Event) -> PushPayload:
    approval = event.data.get("approval") or {}
    return PushPayload(
        seq=event.seq,
        kind=event.kind,
        task_id=event.task_id or approval.get("task_id"),
        approval_id=approval.get("id"),
    )


class Notifier(Protocol):
    name: str

    async def notify(self, event: Event) -> None: ...


class NoneNotifier:
    """Push mode `none`: the app catches up from the event stream when it is opened."""

    name = "none"

    async def notify(self, event: Event) -> None:
        return None
