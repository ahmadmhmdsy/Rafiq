"""Chat: store the user's message, then stream the coordinator's reply as chat.delta events.

The coordinator is one LLM (settings.coordinator_model, called through litellm) with four tools
(rafiq.coordinator.tools). Replies run one at a time in the background; POST /v1/chat only stores
the message. Every model call writes a costs row (source "coordinator").
"""

from __future__ import annotations

import asyncio
import os
import shutil
import time
from collections.abc import AsyncIterator, Awaitable, Callable
from pathlib import Path
from typing import Any

import structlog

from rafiq.agents import AgentRegistry, TaskService
from rafiq.config import Settings
from rafiq.contracts.models import ChatMessage, TaskState
from rafiq.coordinator.prompt import build_system_prompt, read_memory
from rafiq.coordinator.tools import TOOLS, ToolResult, ToolRunner
from rafiq.db import ChatRepo, CostRepo, Database, TaskRepo
from rafiq.errors import invalid
from rafiq.events import EventLog
from rafiq.ids import new_id

log = structlog.get_logger("rafiq.coordinator")

HISTORY = 20  # messages the coordinator sees
MAX_ROUNDS = 4  # model calls per reply (tool call -> result -> next call)
MAX_TEXT = 8000  # characters of one chat message
DELTA_CHARS = 48  # coalesce streamed text into chat.delta events of about this size ...
DELTA_SECONDS = 0.15  # ... or this age
OPEN_STATES = {TaskState.WORKING, TaskState.NEEDS_YOU, TaskState.BLOCKED}
README = Path(__file__).with_name("memory_README.md")

Completion = Callable[..., Awaitable[Any]]
CostFn = Callable[[str, int, int], float]


def _get(obj: Any, key: str, default: Any = None) -> Any:
    if obj is None:
        return default
    if isinstance(obj, dict):
        return obj.get(key, default)
    return getattr(obj, key, default)


async def _litellm_completion(**kwargs: Any) -> Any:
    # Imported on first use: litellm is slow to import. Use the bundled price list, no fetch.
    os.environ.setdefault("LITELLM_LOCAL_MODEL_COST_MAP", "True")
    import litellm

    return await litellm.acompletion(**kwargs)


def _litellm_cost(model: str, input_tokens: int, output_tokens: int) -> float:
    os.environ.setdefault("LITELLM_LOCAL_MODEL_COST_MAP", "True")
    import litellm

    prompt_usd, completion_usd = litellm.cost_per_token(
        model=model, prompt_tokens=input_tokens, completion_tokens=output_tokens
    )
    return float(prompt_usd) + float(completion_usd)


def ensure_memory_dir(data_dir: Path) -> Path:
    """Create <data_dir>/memory with the README on first start. Never touches the owner's files."""
    memory = data_dir / "memory"
    memory.mkdir(parents=True, exist_ok=True)
    readme = memory / "README.md"
    if not readme.exists():
        shutil.copyfile(README, readme)
    return memory


class Coordinator:
    def __init__(
        self,
        settings: Settings,
        db: Database,
        events: EventLog,
        tasks: TaskService,
        registry: AgentRegistry,
        *,
        completion: Completion | None = None,
        cost: CostFn | None = None,
    ) -> None:
        self.settings = settings
        self.db = db
        self.events = events
        self.tasks = tasks
        self.registry = registry
        self.completion: Completion = completion or _litellm_completion
        self.cost: CostFn = cost or _litellm_cost
        self.tools = ToolRunner(tasks, db)
        self._post_lock = asyncio.Lock()
        self._reply_lock = asyncio.Lock()
        self._running: set[asyncio.Task[None]] = set()

    # ------------------------------------------------------------------ public API

    async def post(self, text: str, client_msg_id: str) -> ChatMessage:
        """Store the user's message and start the reply. Same client_msg_id -> same message."""
        if not text.strip():
            raise invalid("The message is empty.")
        if not client_msg_id.strip():
            raise invalid("client_msg_id is required.")
        async with self._post_lock:
            async with self.db.session() as s:
                existing = await ChatRepo(s).by_client_msg_id(client_msg_id)
                if existing is not None:
                    return existing
                msg = await ChatRepo(s).add("user", text[:MAX_TEXT], client_msg_id=client_msg_id)
                await self.events.append("chat.message", {"message": msg.model_dump(mode="json")}, session=s)
        task = asyncio.create_task(self._reply(msg.id), name=f"chat-{msg.id}")
        self._running.add(task)
        task.add_done_callback(self._reply_done)
        return msg

    def _reply_done(self, task: asyncio.Task[None]) -> None:
        """Forget a reply task and log anything that escaped _reply (e.g. a DB failure)."""
        self._running.discard(task)
        if task.cancelled():
            return
        exc = task.exception()
        if exc is not None:
            try:
                raise exc
            except Exception:
                log.exception("coordinator_reply_failed", error=type(exc).__name__)

    async def history(self, before: str | None, limit: int) -> list[ChatMessage]:
        async with self.db.session() as s:
            return await ChatRepo(s).list(before, limit)

    async def idle(self) -> None:
        """Wait for replies in flight (tests, shutdown)."""
        while self._running:
            # _reply handles model errors; _reply_done logs anything else that escapes.
            await asyncio.gather(*list(self._running), return_exceptions=True)

    async def shutdown(self) -> None:
        for t in list(self._running):
            t.cancel()
        # Cancellation is expected here; unexpected failures were logged by _reply_done.
        await asyncio.gather(*list(self._running), return_exceptions=True)

    # ------------------------------------------------------------------ reply

    async def _reply(self, user_msg_id: str) -> None:
        async with self._reply_lock:
            reply_id = new_id("msg")
            started_at = time.monotonic()
            tool_calls = input_tokens = output_tokens = 0
            try:
                try:
                    text, task_id, tool_calls, input_tokens, output_tokens = await self._converse(reply_id)
                except asyncio.CancelledError:
                    raise
                except Exception as exc:  # noqa: BLE001 - the user gets a message, never a crash
                    log.exception("coordinator_failed", error=type(exc).__name__, message_id=user_msg_id)
                    text, task_id = (
                        f"Sorry, I could not reach the coordinator model ({type(exc).__name__}). "
                        "Check coordinator_model and its API key in the server environment.",
                        None,
                    )
                async with self.db.session() as s:
                    msg = await ChatRepo(s).add(
                        "assistant", text[:MAX_TEXT], task_id=task_id, message_id=reply_id
                    )
                    await self.events.append(
                        "chat.message", {"message": msg.model_dump(mode="json")}, session=s
                    )
            finally:
                log.info(
                    "coordinator_turn",
                    message_id=user_msg_id,
                    reply_id=reply_id,
                    model=self.settings.coordinator_model,
                    tool_calls=tool_calls,
                    tokens=input_tokens + output_tokens,
                    input_tokens=input_tokens,
                    output_tokens=output_tokens,
                    seconds=round(time.monotonic() - started_at, 3),
                )

    async def _converse(self, reply_id: str) -> tuple[str, str | None, int, int, int]:
        messages: list[dict[str, Any]] = [{"role": "system", "content": await self._system_prompt()}]
        async with self.db.session() as s:
            for m in await ChatRepo(s).recent(HISTORY):
                messages.append({"role": m.role, "content": m.text})

        streamer = _DeltaStreamer(self.events, reply_id)
        started: str | None = None
        errors: list[str] = []
        tool_calls = input_tokens = output_tokens = 0
        for _ in range(MAX_ROUNDS):
            if streamer.text and not streamer.text.endswith("\n"):
                await streamer.add("\n\n")
            text, calls, usage = await self._call(messages, streamer)
            tool_calls += len(calls)
            in_tok, out_tok = _usage_tokens(usage)
            input_tokens += in_tok
            output_tokens += out_tok
            if not calls:
                break
            messages.append(
                {
                    "role": "assistant",
                    "content": text or None,
                    "tool_calls": [
                        {
                            "id": c["id"],
                            "type": "function",
                            "function": {"name": c["name"], "arguments": c["arguments"]},
                        }
                        for c in calls
                    ],
                }
            )
            for c in calls:
                result: ToolResult = await self.tools.run(c["name"], c["arguments"])
                log.info("coordinator_tool", tool=c["name"], ok=result.error is None)
                if result.started_task_id:
                    started = result.started_task_id
                if result.error:
                    errors.append(result.error)
                messages.append({"role": "tool", "tool_call_id": c["id"], "content": result.json()})
        await streamer.flush()

        final = streamer.text.strip()
        if not final:
            if errors:
                final = "I could not do that: " + " ".join(errors)
            elif started:
                final = f"Started task {started}."
            else:
                final = "(no reply)"
            await streamer.add(final)
            await streamer.flush()
        return final, started, tool_calls, input_tokens, output_tokens

    async def _call(
        self, messages: list[dict[str, Any]], streamer: _DeltaStreamer
    ) -> tuple[str, list[dict[str, str]], Any]:
        model = self.settings.coordinator_model
        text: list[str] = []
        calls: dict[int, dict[str, str]] = {}
        usage: Any = None
        try:
            stream = await self.completion(
                model=model,
                messages=messages,
                tools=TOOLS,
                stream=True,
                stream_options={"include_usage": True},
                drop_params=True,
                timeout=120,
            )
            async for chunk in _aiter(stream):
                usage = _get(chunk, "usage") or usage
                for choice in _get(chunk, "choices") or []:
                    delta = _get(choice, "delta")
                    piece = _get(delta, "content")
                    if piece:
                        text.append(piece)
                        await streamer.add(piece)
                    for tc in _get(delta, "tool_calls") or []:
                        slot = calls.setdefault(
                            int(_get(tc, "index", 0) or 0), {"id": "", "name": "", "arguments": ""}
                        )
                        if _get(tc, "id"):
                            slot["id"] = _get(tc, "id")
                        fn = _get(tc, "function")
                        if _get(fn, "name"):
                            slot["name"] = _get(fn, "name")
                        if _get(fn, "arguments"):
                            slot["arguments"] += _get(fn, "arguments")
        finally:
            await self._record_cost(model, usage)
        out = []
        for i, c in sorted(calls.items()):
            c["id"] = c["id"] or f"call_{i}"
            out.append(c)
        return "".join(text), out, usage

    async def _record_cost(self, model: str, usage: Any) -> None:
        input_tokens, output_tokens = _usage_tokens(usage)
        try:
            usd = float(self.cost(model, input_tokens, output_tokens))
        except Exception as exc:  # noqa: BLE001 - unknown model price
            usd = 0.0
            log.warning("coordinator_cost_unknown", model=model, error=type(exc).__name__)
        async with self.db.session() as s:
            await CostRepo(s).add(
                "coordinator", usd, model=model, input_tokens=input_tokens, output_tokens=output_tokens
            )

    async def _system_prompt(self) -> str:
        memory = await asyncio.to_thread(read_memory, self.settings.data_dir / "memory")
        async with self.db.session() as s:
            recent = await TaskRepo(s).list(limit=100)
        open_tasks = [t for t in recent if t.state in OPEN_STATES]
        return build_system_prompt(memory, open_tasks, self.registry.list(), sorted(self.settings.repos))


def _usage_tokens(usage: Any) -> tuple[int, int]:
    return (
        int(_get(usage, "prompt_tokens", 0) or 0),
        int(_get(usage, "completion_tokens", 0) or 0),
    )


async def _aiter(stream: Any) -> AsyncIterator[Any]:
    if hasattr(stream, "__aiter__"):
        async for chunk in stream:
            yield chunk
    else:  # a non-streaming response (some providers / mocks): treat it as one chunk
        for choice in _get(stream, "choices") or []:
            msg = _get(choice, "message")
            if msg is not None:
                yield {"choices": [{"delta": msg}], "usage": _get(stream, "usage")}


class _DeltaStreamer:
    """Coalesces model text into chat.delta events (about DELTA_CHARS or DELTA_SECONDS each)."""

    def __init__(self, events: EventLog, message_id: str) -> None:
        self.events = events
        self.message_id = message_id
        self.text = ""
        self._buf = ""
        self._last = time.monotonic()

    async def add(self, piece: str) -> None:
        self.text += piece
        self._buf += piece
        if len(self._buf) >= DELTA_CHARS or time.monotonic() - self._last >= DELTA_SECONDS:
            await self.flush()

    async def flush(self) -> None:
        if self._buf:
            buf, self._buf = self._buf, ""
            await self.events.append("chat.delta", {"message_id": self.message_id, "delta": buf})
        self._last = time.monotonic()
