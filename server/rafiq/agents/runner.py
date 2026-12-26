"""AcpRunner: one agent process per task, driven over ACP (stdio).

- The SDK runs each incoming notification in its own task, so their handlers could overtake each
  other. Updates are therefore put on one queue (synchronously, in arrival order) and handled by
  a single consumer; a permission request and the end of a turn first wait for the queue to drain.
- Agent text/thought chunks are joined into task.output events, at most two per second per task;
  a tool call, a plan or the end of the turn flushes what is pending first, so order is kept.
- Permission requests go to a PermissionGate (B5: the approval engine). Its answer maps to the
  agent's allow_once option (approve) or reject_once option (deny). allow_always and
  reject_always are never chosen: see choose_outcome().
"""

from __future__ import annotations

import asyncio
import contextlib
import time
from collections.abc import Awaitable, Callable
from contextlib import AsyncExitStack
from pathlib import Path
from typing import Any, Literal, Protocol

import structlog
from acp import PROTOCOL_VERSION, RequestError, spawn_agent_process
from acp.schema import (
    AllowedOutcome,
    ClientCapabilities,
    DeniedOutcome,
    Implementation,
    PermissionOption,
    RequestPermissionResponse,
    TextContentBlock,
    ToolCallUpdate,
)

from rafiq import __version__
from rafiq.config import AgentConfig
from rafiq.contracts.models import ApprovalKind
from rafiq.ids import new_id

log = structlog.get_logger("rafiq.agents.runner")

Decision = Literal["approve", "deny"]
Emit = Callable[[str, dict[str, Any]], Awaitable[None]]

SUMMARY_MAX = 4000
FLUSH_INTERVAL_S = 0.5
STDIO_LIMIT = 16 * 1024 * 1024
START_TIMEOUT_S = 120
MODE_RESTORE_TIMEOUT_S = 10.0


class PermissionGate(Protocol):
    async def request(
        self, task_id: str, tool_call: ToolCallUpdate, options: list[PermissionOption]
    ) -> Decision: ...

    async def release(self, task_id: str) -> None:
        """The task's agent is stopping: answer its open requests (deny) and close their cards."""
        ...


class DenyAllGate:
    """Placeholder until the approval engine (B5): every permission request is denied."""

    async def request(
        self, task_id: str, tool_call: ToolCallUpdate, options: list[PermissionOption]
    ) -> Decision:
        return "deny"

    async def release(self, task_id: str) -> None:
        return None


class RunnerError(Exception):
    """The agent could not be started or set up; the task becomes blocked with this message."""


def choose_outcome(decision: Decision, options: list[PermissionOption]) -> RequestPermissionResponse:
    """approve → allow_once, deny → reject_once. The *_always kinds are never selected."""
    wanted = "allow_once" if decision == "approve" else "reject_once"
    option = next((o for o in options if o.kind == wanted), None)
    if option is None:
        # No allow_once to approve with (B5 refuses such approvals with 409), or no reject_once:
        # cancel the request, which the agent treats as not allowed.
        return RequestPermissionResponse(outcome=DeniedOutcome(outcome="cancelled"))
    assert option.kind in ("allow_once", "reject_once")
    return RequestPermissionResponse(outcome=AllowedOutcome(outcome="selected", option_id=option.option_id))


def _kind(value: str | None) -> str:
    return value if value in ApprovalKind._value2member_map_ else ApprovalKind.OTHER.value


class _Output:
    """Joins agent chunks into task.output events; remembers the turn's last full message."""

    def __init__(self, emit: Emit) -> None:
        self.emit = emit
        self.part: str | None = None
        self.part_id = ""
        self.pending: list[str] = []
        self.last_emit = 0.0
        self.timer: asyncio.TimerHandle | None = None
        self.message: list[str] = []  # current contiguous run of agent message text
        self.last_message = ""
        self.lock = asyncio.Lock()

    async def chunk(self, part: str, text: str) -> None:
        if not text:
            return
        async with self.lock:
            if part != self.part:
                await self._flush()
                self.part, self.part_id = part, new_id("prt")
                if part == "text":
                    self.message = []
            self.pending.append(text)
            if part == "text":
                self.message.append(text)
                self.last_message = "".join(self.message)
            due = self.last_emit + FLUSH_INTERVAL_S - time.monotonic()
            if due <= 0:
                await self._flush()
            elif self.timer is None:
                self.timer = asyncio.get_running_loop().call_later(due, self._timed_flush)

    def _timed_flush(self) -> None:
        self.timer = None
        asyncio.ensure_future(self.flush())

    async def flush(self) -> None:
        async with self.lock:
            await self._flush()

    async def boundary(self) -> None:
        """A non-text update (tool call, plan) or the end of a turn: flush, start a new part next."""
        async with self.lock:
            await self._flush()
            self.part = None

    async def _flush(self) -> None:
        if self.timer is not None:
            self.timer.cancel()
            self.timer = None
        if not self.pending or self.part is None:
            return
        text = "".join(self.pending)
        self.pending = []
        self.last_emit = time.monotonic()
        await self.emit("task.output", {"part_id": self.part_id, "part": self.part, "text": text})

    def take_summary(self) -> str:
        summary = self.last_message.strip()[:SUMMARY_MAX]
        self.message, self.last_message = [], ""
        return summary


class _Client:
    """The ACP client side: receives the agent's session updates and permission requests."""

    def __init__(self, runner: AcpRunner) -> None:
        self.r = runner

    async def session_update(self, session_id: str, update: Any, **kwargs: Any) -> None:
        self.r._updates.put_nowait(update)  # no await before this: keeps arrival order

    async def request_permission(
        self, session_id: str, tool_call: ToolCallUpdate, options: list[PermissionOption], **kwargs: Any
    ) -> RequestPermissionResponse:
        if self.r.mode_drift or self.r.mode_lost:
            log.warning("permission_denied_mode_drift", task_id=self.r.task_id, mode=self.r._mode,
                        wanted=self.r.agent.session_mode)
            return choose_outcome("deny", options)
        await self.r.drain()
        await self.r.output.boundary()
        tool_call = self.r.merged_tool_call(tool_call)
        decision = await self.r.gate.request(self.r.task_id, tool_call, options)
        return choose_outcome(decision, options)

    async def ext_notification(self, method: str, params: dict[str, Any]) -> None:
        return None  # unknown agent notifications are ignored (the Claude adapter sends some)


class UsageMeter:
    """Turns the agent's cumulative usage reports into per-turn amounts.

    ACP reports session totals: `usage_update.cost` (cumulative USD; the Claude adapter sends it,
    dsh does not) and `PromptResponse.usage` (cumulative tokens). take() returns what was added
    since the last take(). A total that goes down (a new session) counts from zero.
    """

    def __init__(self) -> None:
        self._usd = self._usd_taken = 0.0
        self._inp = self._out = self._inp_taken = self._out_taken = 0

    def cost(self, cost: Any) -> None:
        if cost is None or str(getattr(cost, "currency", "")).upper() != "USD":
            return
        with contextlib.suppress(TypeError, ValueError):
            usd = float(cost.amount)
            if usd < self._usd:
                self._usd_taken = 0.0
            self._usd = usd

    def tokens(self, usage: Any) -> None:
        if usage is None:
            return
        inp, out = int(getattr(usage, "input_tokens", 0) or 0), int(getattr(usage, "output_tokens", 0) or 0)
        if inp < self._inp or out < self._out:
            self._inp_taken = self._out_taken = 0
        self._inp, self._out = inp, out

    def take(self) -> tuple[float, int, int]:
        """(usd, input_tokens, output_tokens) added since the last call."""
        delta = (max(0.0, self._usd - self._usd_taken), max(0, self._inp - self._inp_taken),
                 max(0, self._out - self._out_taken))
        self._usd_taken, self._inp_taken, self._out_taken = self._usd, self._inp, self._out
        return delta


class AcpRunner:
    def __init__(
        self, *, task_id: str, agent: AgentConfig, cwd: Path, env: dict[str, str], log_path: Path,
        emit: Emit, gate: PermissionGate,
    ) -> None:
        self.task_id = task_id
        self.agent = agent
        self.cwd = cwd
        self.env = env
        self.log_path = log_path
        self.emit = emit
        self.gate = gate
        self.output = _Output(emit)
        self.session_id: str | None = None
        self.proc: asyncio.subprocess.Process | None = None
        self._conn: Any = None
        self._stack: AsyncExitStack | None = None
        self._stopping = False
        self._tool_calls: dict[str, dict[str, str]] = {}
        self._tool_fields: dict[str, dict[str, Any]] = {}  # everything the agent said per tool call
        self._mode: str | None = None
        self.mode_drift = False
        self.mode_lost = False
        self._mode_fix: asyncio.Task[None] | None = None
        self._updates: asyncio.Queue[Any] = asyncio.Queue()
        self._consumer: asyncio.Task[None] | None = None
        self.usage = UsageMeter()

    @property
    def alive(self) -> bool:
        return self.proc is not None and self.proc.returncode is None and not self._stopping

    @property
    def exit_code(self) -> int | None:
        return self.proc.returncode if self.proc else None

    async def start(self) -> None:
        """Spawn the agent, initialize, open a session in the worktree, force the session mode."""
        stack = AsyncExitStack()
        self._consumer = asyncio.create_task(self._consume(), name=f"rafiq-updates-{self.task_id}")
        try:
            self.log_path.parent.mkdir(parents=True, exist_ok=True)
            stderr = stack.enter_context(open(self.log_path, "ab"))  # noqa: SIM115
            conn, proc = await stack.enter_async_context(spawn_agent_process(
                _Client(self), self.agent.command, *self.agent.args, env=self.env, cwd=str(self.cwd),
                transport_kwargs={"stderr": stderr, "limit": STDIO_LIMIT},
            ))
            self._conn, self.proc, self._stack = conn, proc, stack
            await asyncio.wait_for(conn.initialize(
                protocol_version=PROTOCOL_VERSION,
                client_capabilities=ClientCapabilities(),
                client_info=Implementation(name="rafiqsham", version=__version__),
            ), START_TIMEOUT_S)
            session = await asyncio.wait_for(conn.new_session(cwd=str(self.cwd), mcp_servers=[]),
                                             START_TIMEOUT_S)
            self.session_id = session.session_id
            self._mode = session.modes.current_mode_id if session.modes else None
            await self._force_mode(session.modes)
        except asyncio.CancelledError:
            log.warning("agent_start_cancelled", task_id=self.task_id)
            await asyncio.shield(self._abort(stack))
            raise
        except RunnerError:
            await self._abort(stack)
            raise
        except FileNotFoundError:
            await self._abort(stack)
            raise RunnerError(f"Agent command not found: {self.agent.command}") from None
        except TimeoutError:
            await self._abort(stack)
            raise RunnerError("Agent did not answer while starting (timeout).") from None
        except Exception as exc:  # noqa: BLE001 - any start failure blocks the task
            code = self.exit_code
            log.exception("agent_start_failed", task_id=self.task_id, agent=self.agent.name)
            await self._abort(stack)
            detail = f"exit code {code}" if code is not None else type(exc).__name__
            raise RunnerError(f"Agent failed to start ({detail}); see logs/agents/{self.task_id}.log")\
                from None

    async def _force_mode(self, modes: Any) -> None:
        wanted = self.agent.session_mode
        if not wanted:
            return
        available = {m.id for m in modes.available_modes} if modes else set()
        if wanted not in available:
            raise RunnerError(f"Agent does not offer session mode '{wanted}'; refusing to run it.")
        if self._mode != wanted:
            try:
                await self._conn.set_session_mode(session_id=self.session_id, mode_id=wanted)
            except asyncio.CancelledError:
                raise
            except Exception:
                log.exception("mode_force_failed", task_id=self.task_id, mode=self._mode, wanted=wanted)
                raise RunnerError(f"Agent refused session mode '{wanted}'") from None
            self._mode = wanted

    async def prompt(self, text: str) -> str:
        """Run one prompt turn; returns the ACP stop reason. Raises if the process dies."""
        if not self.alive or self.session_id is None:
            raise ConnectionError("agent process is not running")
        try:
            resp = await self._conn.prompt(session_id=self.session_id,
                                           prompt=[TextContentBlock(type="text", text=text)])
            self.usage.tokens(getattr(resp, "usage", None))
            return str(resp.stop_reason)
        finally:
            await self.drain()
            await self.output.boundary()

    def take_summary(self) -> str:
        return self.output.take_summary()

    async def wait_exit(self, timeout: float) -> int | None:
        if self.proc is None:
            return None
        with contextlib.suppress(TimeoutError):
            await asyncio.wait_for(self.proc.wait(), timeout)
        return self.proc.returncode

    async def cancel(self) -> None:
        if self.alive and self.session_id:
            try:
                await asyncio.wait_for(self._conn.cancel(session_id=self.session_id), 5)
            except asyncio.CancelledError:
                raise
            except Exception:
                log.warning("agent_cancel_failed", task_id=self.task_id, exc_info=True)

    async def drain(self, timeout: float = 30) -> None:
        """Wait until every update received so far has been handled."""
        if self._consumer is None or self._consumer.done():
            return
        done: asyncio.Future[None] = asyncio.get_running_loop().create_future()
        self._updates.put_nowait(done)
        with contextlib.suppress(TimeoutError):
            await asyncio.wait_for(asyncio.shield(done), timeout)

    async def _consume(self) -> None:
        while True:
            item = await self._updates.get()
            if isinstance(item, asyncio.Future):
                if not item.done():
                    item.set_result(None)
                continue
            try:
                await self._on_update(item)
            except Exception:  # noqa: BLE001 - one bad update must not stop the stream
                log.exception("session_update_failed", task_id=self.task_id)

    async def stop(self) -> None:
        self._stopping = True
        if self._mode_fix:
            self._mode_fix.cancel()
        stack, self._stack = self._stack, None
        if stack:
            await self._close(stack)
        if self._consumer:
            self._consumer.cancel()

    async def _abort(self, stack: AsyncExitStack) -> None:
        await self._close(stack)
        consumer, self._consumer = self._consumer, None
        if consumer is not None and not consumer.done():
            consumer.cancel()
            await asyncio.gather(consumer, return_exceptions=True)

    @staticmethod
    async def _close(stack: AsyncExitStack) -> None:
        with contextlib.suppress(Exception):
            await stack.aclose()

    # ------------------------------------------------------------------ session updates

    async def _on_update(self, update: Any) -> None:
        kind = getattr(update, "session_update", None)
        if kind == "agent_message_chunk":
            await self.output.chunk("text", getattr(update.content, "text", "") or "")
        elif kind == "agent_thought_chunk":
            await self.output.chunk("thought", getattr(update.content, "text", "") or "")
        elif kind == "plan":
            await self.output.boundary()
            lines = [f"[{e.status}] {e.content}" for e in update.entries]
            if lines:
                await self.emit("task.output", {"part_id": new_id("prt"), "part": "plan",
                                                "text": "\n".join(lines)})
        elif kind in ("tool_call", "tool_call_update"):
            await self.output.boundary()
            await self._tool_call(update, kind == "tool_call")
        elif kind == "current_mode_update":
            await self._mode_changed(update.current_mode_id)
        elif kind == "usage_update":
            self.usage.cost(getattr(update, "cost", None))

    def merged_tool_call(self, tool_call: ToolCallUpdate) -> ToolCallUpdate:
        """The tool call as the agent described it so far, overlaid with the permission request.

        dsh sends a permission request with only the tool_call_id; its title, kind, locations and
        raw input came in earlier session updates. The gate needs all of them.
        """
        fields = dict(self._tool_fields.get(tool_call.tool_call_id, {}))
        fields.update(tool_call.model_dump(exclude_none=True))
        return ToolCallUpdate.model_validate(fields)

    async def _tool_call(self, update: Any, start: bool) -> None:
        fields = self._tool_fields.setdefault(update.tool_call_id, {})
        dumped = update.model_dump(exclude_none=True)
        dumped.pop("session_update", None)
        fields.update(dumped)
        known = self._tool_calls.get(update.tool_call_id, {})
        info = {
            "tool_call_id": update.tool_call_id,
            "title": update.title or known.get("title") or "Tool call",
            "kind": _kind(update.kind) if update.kind else known.get("kind", ApprovalKind.OTHER.value),
            "status": update.status or ("pending" if start else known.get("status", "in_progress")),
        }
        self._tool_calls[update.tool_call_id] = info
        await self.emit("task.tool_call", info)

    async def _mode_changed(self, mode_id: str) -> None:
        self._mode = mode_id
        wanted = self.agent.session_mode
        if not wanted or mode_id == wanted or self.session_id is None:
            return
        self.mode_drift = True
        log.warning("mode_drift_detected", task_id=self.task_id, mode=mode_id, wanted=wanted)

        async def fix() -> None:
            try:
                try:
                    await asyncio.wait_for(
                        self._conn.set_session_mode(session_id=self.session_id, mode_id=wanted),
                        MODE_RESTORE_TIMEOUT_S,
                    )
                except asyncio.CancelledError:
                    raise
                except Exception:  # noqa: BLE001 - any failure/timeout loses the approval mode
                    log.exception("mode_restore_failed", task_id=self.task_id, mode=mode_id, wanted=wanted)
                    self.mode_lost = True
                    try:
                        await self.emit("server.notice", {
                            "level": "error",
                            "text": f"Agent left approval mode '{wanted}' and could not be switched back; "
                                    "the task was stopped.",
                        })
                    except asyncio.CancelledError:
                        raise
                    except Exception:
                        log.exception("mode_restore_notice_failed", task_id=self.task_id)
                    await self.cancel()
                    return
                self._mode = wanted
                self.mode_drift = False
                log.info("mode_restored", task_id=self.task_id, mode=wanted)
                try:
                    await self.emit("server.notice", {
                        "level": "warn",
                        "text": f"Agent switched to mode '{mode_id}'; "
                                f"RafiqSham switched it back to '{wanted}'.",
                    })
                except asyncio.CancelledError:
                    raise
                except Exception:
                    log.exception("mode_restore_notice_failed", task_id=self.task_id)
            except asyncio.CancelledError:
                raise
            except Exception:  # noqa: BLE001 - a background fix must never die silently
                log.exception("mode_restore_background_failed", task_id=self.task_id)

        # Not awaited here: the agent may be waiting for this notification to be handled.
        self._mode_fix = asyncio.create_task(fix(), name=f"rafiq-mode-fix-{self.task_id}")


__all__ = ["AcpRunner", "DenyAllGate", "PermissionGate", "RequestError", "RunnerError", "choose_outcome"]
