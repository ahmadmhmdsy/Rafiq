"""TelegramNotifier: optional alerts to one Telegram account, with Approve / Deny buttons.

Enabled only when TELEGRAM_BOT_TOKEN and TELEGRAM_ALLOWED_USER_ID are in the server environment.
It talks to the Bot API with httpx (long polling, callback queries only). Every update from
another user and every text message is ignored: there is no chat over Telegram in v1. raw_input
is never sent. The token is part of the API URL, so errors are logged by type only.
"""

from __future__ import annotations

import asyncio
import contextlib
import os
from collections import OrderedDict
from typing import Any

import httpx
import structlog

from rafiq.contracts.models import DecisionRequest, Event
from rafiq.errors import ApiError

log = structlog.get_logger("rafiq.notify.telegram")

API = "https://api.telegram.org"
POLL_SECONDS = 30
MAX_TEXT = 3500
EARLY_RESOLVED_MAX = 500
ENV_TOKEN = "TELEGRAM_BOT_TOKEN"
ENV_USER = "TELEGRAM_ALLOWED_USER_ID"


def from_env(approvals: Any) -> TelegramNotifier | None:
    token = os.environ.get(ENV_TOKEN, "").strip()
    user = os.environ.get(ENV_USER, "").strip()
    if not token or not user:
        return None
    try:
        user_id = int(user)
    except ValueError:
        log.warning("telegram_bad_user_id")
        return None
    return TelegramNotifier(token, user_id, approvals)


def _cut(text: str, limit: int = MAX_TEXT) -> str:
    return text if len(text) <= limit else text[: limit - 1] + "…"


class TelegramNotifier:
    name = "telegram"

    def __init__(
        self,
        token: str,
        allowed_user_id: int,
        approvals: Any,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
        poll_seconds: int = POLL_SECONDS,
    ) -> None:
        self._base = f"{API}/bot{token}/"
        self.allowed_user_id = allowed_user_id
        self.approvals = approvals
        self.poll_seconds = poll_seconds
        self._client = httpx.AsyncClient(timeout=poll_seconds + 15, transport=transport)
        self._messages: dict[str, tuple[int, str]] = {}  # approval id -> (message id, text)
        # Resolved events seen before a requested event with no stored message (arrival-order gap).
        self._resolved_early: OrderedDict[str, dict[str, Any]] = OrderedDict()
        self._offset = 0
        self._poller: asyncio.Task[None] | None = None

    def __repr__(self) -> str:  # never show the token
        return f"TelegramNotifier(user={self.allowed_user_id})"

    # ------------------------------------------------------------ lifecycle

    def start(self) -> None:
        if self._poller is None:
            self._poller = asyncio.create_task(self._poll(), name="telegram-poll")

    async def shutdown(self) -> None:
        if self._poller is not None:
            self._poller.cancel()
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await self._poller
            self._poller = None
        await self._client.aclose()

    # ------------------------------------------------------------ Bot API

    async def _call(self, method: str, **params: Any) -> Any:
        try:
            r = await self._client.post(self._base + method, json=params)
            body = r.json()
        except (httpx.HTTPError, ValueError) as exc:
            raise TelegramError(f"{method}: {type(exc).__name__}") from None
        if not body.get("ok"):
            raise TelegramError(f"{method}: {body.get('error_code')} {body.get('description', '')[:200]}")
        return body.get("result")

    # ------------------------------------------------------------ outgoing

    async def notify(self, event: Event) -> None:
        chat = self.allowed_user_id  # a private chat with the bot has the user's id
        if event.kind == "approval.requested":
            a = event.data["approval"]
            text = _cut(f"{a['agent']} wants to {a['title']} ({a.get('kind', 'other')})")
            resolved = self._resolved_early.pop(a["id"], None)
            if resolved is not None:
                log.info("telegram_skip_resolved", approval_id=a["id"])
                await self._call(
                    "sendMessage", chat_id=chat, text=_cut(f"{text}: {_result_line(resolved)}")
                )
                return
            buttons = {
                "inline_keyboard": [
                    [
                        {"text": "Approve", "callback_data": f"a:{a['id']}"},
                        {"text": "Deny", "callback_data": f"d:{a['id']}"},
                    ]
                ]
            }
            msg = await self._call("sendMessage", chat_id=chat, text=text, reply_markup=buttons)
            self._messages[a["id"]] = (int(msg["message_id"]), text)
        elif event.kind == "approval.resolved":
            a = event.data["approval"]
            sent = self._messages.pop(a["id"], None)
            if sent is not None:
                await self._close(sent[0], sent[1], _result_line(a))
            else:
                self._resolved_early[a["id"]] = a
                self._resolved_early.move_to_end(a["id"])
                while len(self._resolved_early) > EARLY_RESOLVED_MAX:
                    self._resolved_early.popitem(last=False)
        elif event.kind == "task.updated":
            t = event.data["task"]
            reason = f" ({t['needs_you_reason']})" if t.get("needs_you_reason") else ""
            await self._call("sendMessage", chat_id=chat, text=_cut(f"{t['title']}: {t['state']}{reason}"))
        elif event.kind == "brief.posted":
            await self._call("sendMessage", chat_id=chat, text=_cut(event.data["message"]["text"]))

    async def _close(self, message_id: int, text: str, line: str) -> None:
        with contextlib.suppress(TelegramError):  # too old to edit, or already edited
            await self._call(
                "editMessageText",
                chat_id=self.allowed_user_id,
                message_id=message_id,
                text=_cut(f"{text}\n\n{line}"),
                reply_markup={"inline_keyboard": []},
            )

    # ------------------------------------------------------------ incoming

    async def _poll(self) -> None:
        delay = 1.0
        while True:
            try:
                updates = await self._call(
                    "getUpdates",
                    offset=self._offset,
                    timeout=self.poll_seconds,
                    allowed_updates=["callback_query"],
                )
                delay = 1.0
            except asyncio.CancelledError:
                raise
            except Exception as exc:  # noqa: BLE001 - network trouble: back off and retry
                log.warning(
                    "telegram_poll_failed",
                    error=str(exc) if isinstance(exc, TelegramError) else type(exc).__name__,
                )
                await asyncio.sleep(delay)
                delay = min(delay * 2, 60)
                continue
            for update in updates or []:
                self._offset = max(self._offset, int(update.get("update_id", 0)) + 1)
                try:
                    await self.handle_update(update)
                except asyncio.CancelledError:
                    raise
                except Exception as exc:  # noqa: BLE001
                    log.warning("telegram_update_failed", error=type(exc).__name__)

    async def handle_update(self, update: dict[str, Any]) -> None:
        cq = update.get("callback_query")
        if not cq:
            return  # text messages, commands, anything else: ignored (no chat in v1)
        if int((cq.get("from") or {}).get("id", 0)) != self.allowed_user_id:
            log.warning("telegram_ignored_user")
            return
        data = str(cq.get("data") or "")
        verb, _, approval_id = data.partition(":")
        if verb not in ("a", "d") or not approval_id:
            return
        decision = "approve" if verb == "a" else "deny"
        try:
            approval = await self.approvals.decide(
                approval_id,
                DecisionRequest(decision=decision, client_decision_id=f"tg-{cq['id']}"),
                decided_by="telegram",
            )
            log.info(
                "approval_decided", approval_id=approval_id, decision=decision, decided_by="telegram"
            )
            line, answer = _result_line(approval.model_dump(mode="json")), "Done"
        except ApiError as exc:
            line, answer = exc.message, exc.message
        try:
            await self._call("answerCallbackQuery", callback_query_id=cq["id"], text=_cut(answer, 190))
        except TelegramError as exc:
            log.warning("telegram_answer_failed", approval_id=approval_id, error=type(exc).__name__)
        msg = cq.get("message") or {}
        if msg.get("message_id"):
            self._messages.pop(approval_id, None)
            await self._close(int(msg["message_id"]), str(msg.get("text") or ""), line)


def _result_line(a: dict[str, Any]) -> str:
    who = {"telegram": "on Telegram", "timeout": "(timed out)", "server": "by the server"}.get(
        a.get("decided_by") or "", "on the phone"
    )
    state = {"approved": "Approved", "denied": "Denied", "expired": "Expired"}.get(
        a.get("state"), a.get("state")
    )
    return f"{state} {who}"


class TelegramError(Exception):
    pass
