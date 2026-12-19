"""Notifiers: tell the phone (ntfy Web Push) or Telegram that something needs the owner.

NotifyHub listens on the event bus, so it only ever sees committed events, and hands each
relevant event to every notifier through that notifier's own queue: sending never blocks the
approval flow, and a slow or broken notifier never delays another.
"""

from rafiq.notify.base import NoneNotifier, Notifier, push_payload, wants
from rafiq.notify.hub import NotifyHub

__all__ = ["NoneNotifier", "Notifier", "NotifyHub", "push_payload", "wants"]
