"""TaskService: start, follow up, cancel and finish agent tasks.

Each task gets its own git worktree and agent process. Turns of one task run one after another
(a per-task lock); at most `max_parallel_tasks` turns run at once across tasks. A task waiting
for a free slot stays `working` with the summary "Queued"; its earlier summary comes back after.

A turn gives its slot back while the agent waits for the owner's decision, and takes one again
before the agent gets the answer (see _TurnSlot).

After a turn the agent process stays alive for follow-up messages; it is stopped when the task
is marked done, cancelled, or fails, or after `agent_idle_min` minutes without a turn. A follow-up
to a task whose process is gone starts a new one (in a fresh ACP session: the agent's earlier
context is not restored).
"""

from __future__ import annotations

import asyncio
import contextlib
import time
from collections import Counter
from pathlib import Path
from typing import Any

import structlog
from acp.schema import PermissionOption, ToolCallUpdate

from rafiq.agents.registry import AgentRegistry, agent_env
from rafiq.agents.runner import SUMMARY_MAX, AcpRunner, Decision, DenyAllGate, PermissionGate, RunnerError
from rafiq.agents.worktrees import GitError, WorktreeManager
from rafiq.config import Settings
from rafiq.contracts.models import NewTaskRequest, Task, TaskDiff, TaskState
from rafiq.db import CostRepo, Database, TaskRepo
from rafiq.errors import conflict, invalid, not_found
from rafiq.events import EventLog
from rafiq.logging_setup import bind_task

log = structlog.get_logger("rafiq.agents.service")

QUEUED = "Queued"
RESTARTED = "Server restarted while the agent was working."
REVIEW = "review"
LIMIT_STOPS = {"max_tokens", "max_turn_requests"}
STOPPED_EARLY = "The agent stopped early: it reached its limit."
TERMINAL = {TaskState.DONE, TaskState.CANCELLED}
CANCEL_WAIT_S = 10
MODE_LOST_REASON = "Agent left the approval mode and could not be switched back"


def monotonic() -> float:
    """Wall-clock for turn timing, kept behind a seam so tests can control time."""
    return time.monotonic()


def _stopped_early(summary: str) -> str:
    """The summary of a turn that a limit ended: that fact first, then what the agent said."""
    return f"{STOPPED_EARLY}\n\n{summary}".strip()[:SUMMARY_MAX]


def _without_stopped_early(summary: str | None) -> str | None:
    """The agent goes on: it no longer counts as stopped early."""
    if summary is None or not summary.startswith(STOPPED_EARLY):
        return summary
    return summary.removeprefix(STOPPED_EARLY).strip() or None


class _TurnSlot:
    """One turn's place among the `max_parallel_tasks` running turns.

    It knows whether it holds the place, so it can never give it back twice. Nothing here awaits
    between taking the place and noting it. The wait for a free place belongs to the slot, not to
    whoever asked for it: a permission request can be cancelled while its turn goes on.
    """

    def __init__(self, places: asyncio.Semaphore) -> None:
        self._places = places
        self._waiter: asyncio.Task[None] | None = None
        self.held = False
        self.over = False  # the agent's prompt has ended: never take a place again
        self.open_requests = 0
        self.shows_queued = False
        self.earlier_summary: str | None = None

    def acquire(self) -> None:
        """Start taking a place; wait() tells when it is taken."""
        if not (self.held or self.over or self._waiter):
            self._waiter = asyncio.create_task(self._take(), name="rafiq-turn-slot")

    async def _take(self) -> None:
        await self._places.acquire()
        self.held = True
        self._waiter = None

    async def wait(self, timeout: float | None = None) -> bool:
        """Wait until there is nothing left to wait for (place taken, or no longer wanted)."""
        while self._waiter is not None and not self._waiter.done():
            await asyncio.wait({self._waiter}, timeout=timeout)
            if timeout is not None:
                break
        return self._waiter is None

    def pause(self) -> None:
        """A permission request opened. The first one gives the place back."""
        self.open_requests += 1
        self._stop_waiting()
        self._give_back()

    def resume(self) -> None:
        """A permission request was answered. The last one takes a place again."""
        self.open_requests -= 1
        if self.open_requests == 0:
            self.acquire()

    def end(self) -> None:
        """The agent's prompt ended or is being stopped: stop waiting, keep the place until close()."""
        self.over = True
        self._stop_waiting()

    def close(self) -> None:
        """The turn is over. Safe to call twice."""
        self.end()
        self._give_back()

    def _stop_waiting(self) -> None:
        if self._waiter is not None:
            self._waiter.cancel()  # a place handed over at this very moment goes back by itself
            self._waiter = None

    def _give_back(self) -> None:
        if self.held:
            self.held = False
            self._places.release()


class TaskService:
    def __init__(
        self, settings: Settings, db: Database, events: EventLog, *,
        registry: AgentRegistry | None = None, worktrees: WorktreeManager | None = None,
        gate: PermissionGate | None = None,
    ) -> None:
        self.settings = settings
        self.db = db
        self.events = events
        self.registry = registry or AgentRegistry(settings)
        self.worktrees = worktrees or WorktreeManager(settings)
        self.gate: PermissionGate = gate or DenyAllGate()
        self._slots = asyncio.Semaphore(settings.max_parallel_tasks)
        self._runners: dict[str, AcpRunner] = {}
        self.starting: dict[str, AcpRunner] = {}  # runners whose start() is still in progress
        self._locks: dict[str, asyncio.Lock] = {}
        self._turns: dict[str, set[asyncio.Task[None]]] = {}
        self._prompting: dict[str, _TurnSlot] = {}  # tasks whose agent is running a prompt now
        self._asking: Counter[str] = Counter()  # open permission requests per task
        self._idle: dict[str, asyncio.TimerHandle] = {}  # agents kept alive between turns
        self._background: set[asyncio.Task[None]] = set()  # short jobs that shutdown() waits for
        self._ended: set[str] = set()  # cancelled / marked done: running turns end quietly
        self._closing = False

    # ------------------------------------------------------------------ public API

    async def recover(self) -> int:
        """At startup: no agent survives a restart, so tasks left `working` become blocked."""
        async with self.db.session() as s:
            repo = TaskRepo(s)
            stuck = await repo.list(TaskState.WORKING, limit=10_000)
            for t in stuck:
                log.warning("task_blocked", task_id=t.id, reason=RESTARTED)
                task = await repo.update(t.id, state=TaskState.BLOCKED, needs_you_reason=RESTARTED)
                await self._emit_task("task.updated", task, s)
                log.info("turn_ended", task_id=t.id, stop_reason="server_restarted", seconds=None)
        return len(stuck)

    async def start(self, req: NewTaskRequest) -> Task:
        agent = self.registry.get(req.agent)
        if agent is None:
            raise invalid(f"Unknown agent '{req.agent}'.")
        if not req.prompt.strip():
            raise invalid("The prompt is empty.")
        await self.worktrees.check_repo(req.repo)

        async with self.db.session() as s:
            task = await TaskRepo(s).create(title=req.title.strip() or req.prompt.strip()[:80],
                                            agent=req.agent, repo=req.repo)
            await self._emit_task("task.created", task, s)
        try:
            wt = await self.worktrees.create(task.id, req.repo)
        except GitError as exc:
            await self._block(task.id, f"Could not create the git worktree: {exc}")
            return await self.get(task.id)
        task = await self._update(task.id, branch=wt.branch, worktree_path=str(wt.path),
                                  base_commit=wt.base_commit)
        self._schedule(task.id, req.prompt)
        return task

    async def send(self, task_id: str, text: str) -> None:
        task = await self.get(task_id)
        if task.state == TaskState.CANCELLED:
            raise conflict("This task was cancelled.")
        if not text.strip():
            raise invalid("The message is empty.")
        rt = await self._runtime(task_id)
        if rt.worktree_path is None:
            raise conflict("This task has no worktree.")
        self._ended.discard(task_id)
        if task.state != TaskState.WORKING:
            await self._update(task_id, state=TaskState.WORKING, needs_you_reason=None,
                               summary=_without_stopped_early(task.summary))
        self._schedule(task_id, text)

    async def cancel(self, task_id: str) -> Task:
        task = await self.get(task_id)
        if task.state in TERMINAL:
            raise conflict(f"Task is already {task.state.value}.")
        self._ended.add(task_id)
        runner = self._runners.get(task_id)
        if runner is not None:
            await runner.cancel()
        await self._stop_runner(task_id)
        await self._wait_turns(self._cancel_turns(task_id), task_id)
        return await self._update(task_id, state=TaskState.CANCELLED, needs_you_reason=None)

    async def mark_done(self, task_id: str) -> Task:
        task = await self.get(task_id)
        if task.state == TaskState.CANCELLED:
            raise conflict("This task was cancelled.")
        if task.state == TaskState.DONE:
            return task
        self._ended.add(task_id)
        await self._stop_runner(task_id)
        self._cancel_turns(task_id)
        return await self._update(task_id, state=TaskState.DONE, needs_you_reason=None)

    async def get(self, task_id: str) -> Task:
        async with self.db.session() as s:
            task = await TaskRepo(s).get(task_id)
        if task is None:
            raise not_found("Task not found.")
        return task

    async def diff(self, task_id: str) -> TaskDiff:
        rt = await self._runtime(task_id)
        path = Path(rt.worktree_path) if rt.worktree_path else None
        return await self.worktrees.diff(task_id, path, rt.base_commit)

    async def shutdown(self) -> None:
        self._closing = True
        for task_id in list(self._idle):
            self._disarm_idle(task_id)
        for task_id in list(self._turns):
            await self._wait_turns(self._cancel_turns(task_id), task_id)
        for task_id in list(self._runners):
            await self._stop_runner(task_id)
        if self._background:
            await asyncio.wait(self._background, timeout=CANCEL_WAIT_S)

    # PermissionGate for the runners: forwards to whatever gate is installed now (B5 swaps it).
    async def request(
        self, task_id: str, tool_call: ToolCallUpdate, options: list[PermissionOption]
    ) -> Decision:
        """Ask the gate. The turn's slot is free for other tasks until the answer is there."""
        slot = self._prompting.get(task_id)  # None: the agent asks outside a turn
        self._asking[task_id] += 1
        if slot is not None:
            slot.pause()
        failure: Exception | None = None
        decision: Decision = "deny"
        try:
            decision = await self.gate.request(task_id, tool_call, options)
        except Exception as exc:  # noqa: BLE001 - raised below, once the turn may go on
            failure = exc
        finally:
            # Also when the agent withdraws this request (cancelled) and goes on with its turn.
            self._asking[task_id] -= 1
            if not self._asking[task_id]:
                del self._asking[task_id]
            if slot is not None:
                slot.resume()
        if slot is not None:
            await self._wait_for_slot(task_id, slot)
        if failure is not None:
            raise failure
        if slot is None:
            return decision
        if decision == "approve" and (slot.over or self._quiet(task_id)):
            # Cancelled, marked done or shut down after the approval, while waiting for a slot.
            log.info("approved_action_dropped", task_id=task_id)
            return "deny"
        return decision

    async def release(self, task_id: str) -> None:
        release = getattr(self.gate, "release", None)
        if release is not None:
            try:
                await release(task_id)
            except Exception:  # noqa: BLE001
                log.exception("gate_release_failed", task_id=task_id)

    # ------------------------------------------------------------------ turns

    def _schedule(self, task_id: str, text: str) -> None:
        self._disarm_idle(task_id)
        turn = asyncio.create_task(self._turn(task_id, text), name=f"rafiq-turn-{task_id}")
        self._turns.setdefault(task_id, set()).add(turn)

        def ended(t: asyncio.Task[None]) -> None:
            self._turns.get(task_id, set()).discard(t)
            self._arm_idle(task_id)

        turn.add_done_callback(ended)

    async def _turn(self, task_id: str, text: str) -> None:
        with bind_task(task_id):
            wait_started = monotonic()
            queued = False
            started: float | None = None
            stop_reason = "error"
            try:
                async with self._locks.setdefault(task_id, asyncio.Lock()):
                    slot = _TurnSlot(self._slots)
                    try:
                        queued = self._slots.locked()
                        slot.acquire()
                        if queued:
                            log.info("turn_queued", task_id=task_id)
                        await self._wait_for_slot(task_id, slot)
                        if task_id in self._ended or self._closing:
                            stop_reason = "server_restarted" if self._closing else "cancelled"
                            return
                        started = monotonic()
                        log.info(
                            "turn_started", task_id=task_id, queued=queued,
                            waited_seconds=round(started - wait_started, 3),
                        )
                        stop_reason = await self._run_turn(task_id, text, slot)
                    finally:
                        slot.close()
                        await self._hide_queued(task_id, slot)
            except asyncio.CancelledError:
                stop_reason = "server_restarted" if self._closing and started is None else "cancelled"
                raise
            except Exception:  # noqa: BLE001 - never let a turn crash silently
                log.exception("turn_crashed", task_id=task_id)
                stop_reason = "crashed"
                if not self._quiet(task_id):
                    await self._fail(task_id, "Internal error while running the agent; see the server log.")
            finally:
                log.info(
                    "turn_ended", task_id=task_id, stop_reason=stop_reason, queued=queued,
                    seconds=round(monotonic() - started, 3) if started is not None else None,
                )

    async def _wait_for_slot(self, task_id: str, slot: _TurnSlot) -> None:
        """Wait until the turn may run. If that takes longer than a moment, the task shows "Queued"."""
        if await slot.wait(timeout=0):
            return
        try:
            await self._show_queued(task_id, slot)
            await slot.wait()
        finally:
            await self._hide_queued(task_id, slot)

    async def _show_queued(self, task_id: str, slot: _TurnSlot) -> None:
        try:
            async with self.db.session() as s:
                task = await TaskRepo(s).get(task_id)
                if task is None or task.state != TaskState.WORKING or slot.over or slot.held:
                    return
                if not slot.shows_queued:
                    slot.earlier_summary = task.summary if task.summary != QUEUED else None
                    slot.shows_queued = True
                task = await TaskRepo(s).update(task_id, summary=QUEUED)
                await self._emit_task("task.updated", task, s)
        except Exception:  # noqa: BLE001 - a label never fails the turn
            log.exception("queued_label_failed", task_id=task_id)

    async def _hide_queued(self, task_id: str, slot: _TurnSlot) -> None:
        """Put the earlier summary back, unless the turn has written a newer one."""
        if not slot.shows_queued:
            return
        # In a task of its own: done and then cancel can interrupt this turn a second time, right here.
        write = asyncio.create_task(self._restore_summary(task_id, slot), name=f"rafiq-label-{task_id}")
        self._background.add(write)
        write.add_done_callback(self._background.discard)
        await asyncio.shield(write)

    async def _restore_summary(self, task_id: str, slot: _TurnSlot) -> None:
        try:
            async with self.db.session() as s:
                task = await TaskRepo(s).get(task_id)
                if task is not None and task.summary == QUEUED:
                    task = await TaskRepo(s).update(task_id, summary=slot.earlier_summary)
                    await self._emit_task("task.updated", task, s)
            slot.shows_queued = False
        except Exception:  # noqa: BLE001
            log.exception("queued_label_failed", task_id=task_id)

    def _arm_idle(self, task_id: str) -> None:
        """After the last turn: stop an agent that stays alive for a follow-up nobody sends."""
        self._disarm_idle(task_id)
        minutes = self.settings.agent_idle_min
        if self._closing or not minutes or self._turns.get(task_id) or task_id not in self._runners:
            return

        def due() -> None:
            self._idle.pop(task_id, None)
            stop = asyncio.create_task(self._stop_idle(task_id), name=f"rafiq-idle-{task_id}")
            self._background.add(stop)
            stop.add_done_callback(self._background.discard)

        self._idle[task_id] = asyncio.get_running_loop().call_later(minutes * 60, due)

    def _disarm_idle(self, task_id: str) -> None:
        timer = self._idle.pop(task_id, None)
        if timer is not None:
            timer.cancel()

    async def _stop_idle(self, task_id: str) -> None:
        # Under the task's lock: a message that arrives now waits, then starts a new agent.
        async with self._locks.setdefault(task_id, asyncio.Lock()):
            if self._closing or self._turns.get(task_id) or task_id not in self._runners:
                return  # a new turn sets the timer again when it ends
            if self._asking[task_id]:
                self._arm_idle(task_id)
                return
            log.info("idle_agent_stopped", task_id=task_id, minutes=self.settings.agent_idle_min)
            await self._stop_runner(task_id)

    async def _run_turn(self, task_id: str, text: str, slot: _TurnSlot) -> str:
        runner = self._runners.get(task_id)
        if runner is None or not runner.alive:
            runner = await self._start_runner(task_id)
            if runner is None:
                return "blocked"
        started = time.monotonic()
        try:
            self._prompting[task_id] = slot
            try:
                stop_reason = await runner.prompt(text)
            finally:
                self._end_prompt(task_id)
        except asyncio.CancelledError:
            raise
        except Exception as exc:  # noqa: BLE001
            await self._record_cost(task_id, runner, time.monotonic() - started)
            if self._quiet(task_id):
                return "cancelled"
            if runner.mode_lost:
                await self._stop_runner(task_id)
                await self._block(task_id, MODE_LOST_REASON)
                return "blocked"
            if not runner.alive or isinstance(exc, ConnectionError):
                code = await runner.wait_exit(2)
                await self._stop_runner(task_id)
                await self._block(task_id, f"The agent stopped unexpectedly (exit code {code}).")
                return "blocked"
            log.warning("prompt_failed", task_id=task_id, error=type(exc).__name__)
            await self._stop_runner(task_id)
            await self._fail(task_id, f"The agent reported an error: {exc}"[:500])
            return "failed"
        await self._record_cost(task_id, runner, time.monotonic() - started)
        if self._quiet(task_id):
            return "cancelled"
        await self._finish_turn(task_id, runner, stop_reason)
        return stop_reason

    async def _record_cost(self, task_id: str, runner: AcpRunner, seconds: float) -> None:
        """One costs row per agent turn: run time always, USD and tokens when the agent reports them."""
        usd, input_tokens, output_tokens = runner.usage.take()
        try:
            async with self.db.session() as s:
                await CostRepo(s).add(
                    f"agent:{runner.agent.name}", usd, input_tokens=input_tokens, output_tokens=output_tokens,
                    task_id=task_id, seconds=round(seconds, 3),
                )
        except Exception:  # noqa: BLE001 - a cost row never fails the turn
            log.warning("cost_record_failed", task_id=task_id)

    async def _finish_turn(self, task_id: str, runner: AcpRunner, stop_reason: str) -> None:
        if runner.mode_lost:
            await self._stop_runner(task_id)
            await self._block(task_id, MODE_LOST_REASON)
            return
        summary = runner.take_summary()
        if summary:
            await self.events.append("task.report", {"summary": summary}, task_id=task_id)
        fields: dict[str, Any] = {"summary": summary or None}
        if stop_reason == "cancelled":
            fields.update(state=TaskState.CANCELLED, needs_you_reason=None)
            self._ended.add(task_id)
            await self._stop_runner(task_id)
        elif stop_reason == "refusal":
            fields.update(state=TaskState.FAILED, needs_you_reason=None)
            await self._stop_runner(task_id)
        elif stop_reason in LIMIT_STOPS:
            # Not finished, with or without changes. The agent stays, so a message continues its session.
            fields.update(state=TaskState.NEEDS_YOU, needs_you_reason=REVIEW, summary=_stopped_early(summary))
            async with self.db.session() as s:
                task = await TaskRepo(s).update(task_id, **fields)
                await self._emit_task("task.updated", task, s)
                # The app shows a notice on the task's page, but not the summary of a task in review.
                notice = {"level": "warn", "text": f"{task.title}: {STOPPED_EARLY}"}
                await self.events.append("server.notice", notice, task_id=task_id, session=s)
            return
        else:  # end_turn
            rt = await self._runtime(task_id)
            changed = await self._has_changes(rt.worktree_path, rt.base_commit)
            if changed:
                fields.update(state=TaskState.NEEDS_YOU, needs_you_reason=REVIEW)
            else:
                fields.update(state=TaskState.DONE, needs_you_reason=None)
                await self._stop_runner(task_id)
        await self._update(task_id, **fields)

    async def _has_changes(self, worktree: str | None, base: str | None) -> bool:
        if worktree is None:
            return False
        try:
            return await self.worktrees.has_changes(Path(worktree), base)
        except GitError:
            log.warning("git_status_failed", worktree=worktree)
            return True  # can't tell: let the human look

    async def _start_runner(self, task_id: str) -> AcpRunner | None:
        rt = await self._runtime(task_id)
        agent = self.registry.get(rt.agent)
        if agent is None:
            await self._block(task_id, f"Agent '{rt.agent}' is no longer in config.yaml.")
            return None
        if rt.worktree_path is None or not Path(rt.worktree_path).is_dir():
            await self._block(task_id, "The task's worktree is missing.")
            return None

        async def emit(kind: str, data: dict[str, Any]) -> None:
            await self.events.append(kind, data, task_id=task_id)

        runner = AcpRunner(
            task_id=task_id, agent=agent, cwd=Path(rt.worktree_path), env=agent_env(agent),
            log_path=self.settings.data_dir / "logs" / "agents" / f"{task_id}.log", emit=emit, gate=self,
        )
        self.starting[task_id] = runner
        try:
            await runner.start()
        except RunnerError as exc:
            await self._block(task_id, str(exc))
            return None
        finally:
            self.starting.pop(task_id, None)
        self._runners[task_id] = runner
        await self._update(task_id, acp_session_id=runner.session_id)
        return runner

    def _end_prompt(self, task_id: str) -> None:
        slot = self._prompting.pop(task_id, None)
        if slot is not None:
            slot.end()

    async def _stop_runner(self, task_id: str) -> None:
        self._disarm_idle(task_id)
        self._end_prompt(task_id)  # open requests answered from here on don't take a slot again
        await self.release(task_id)
        runner = self._runners.pop(task_id, None)
        if runner is not None:
            await runner.stop()

    def _cancel_turns(self, task_id: str) -> list[asyncio.Task[None]]:
        current = asyncio.current_task()
        tasks: list[asyncio.Task[None]] = []
        for turn in list(self._turns.get(task_id, ())):
            if turn is not current:
                turn.cancel()
                tasks.append(turn)
        return tasks

    async def _wait_turns(self, tasks: list[asyncio.Task[None]], task_id: str) -> None:
        if not tasks:
            return
        _done, pending = await asyncio.wait(tasks, timeout=CANCEL_WAIT_S)
        if pending:
            log.warning("turn_cancel_timeout", task_id=task_id, pending=len(pending))

    def _quiet(self, task_id: str) -> bool:
        return self._closing or task_id in self._ended

    # ------------------------------------------------------------------ state helpers

    async def _runtime(self, task_id: str):  # type: ignore[no-untyped-def]
        async with self.db.session() as s:
            rt = await TaskRepo(s).runtime(task_id)
        if rt is None:
            raise not_found("Task not found.")
        return rt

    async def _emit_task(self, kind: str, task: Task, session: Any) -> None:
        data = {"task": task.model_dump(mode="json")}
        await self.events.append(kind, data, task_id=task.id, session=session)

    async def _update(self, task_id: str, **fields: Any) -> Task:
        async with self.db.session() as s:
            task = await TaskRepo(s).update(task_id, **fields)
            await self._emit_task("task.updated", task, s)
        return task

    async def _block(self, task_id: str, reason: str) -> None:
        log.warning("task_blocked", task_id=task_id, reason=reason)
        async with self.db.session() as s:
            task = await TaskRepo(s).update(task_id, state=TaskState.BLOCKED, needs_you_reason=reason)
            await self._emit_task("task.updated", task, s)
            await self.events.append("server.notice", {"level": "error", "text": f"{task.title}: {reason}"},
                                     task_id=task_id, session=s)

    async def _fail(self, task_id: str, reason: str) -> None:
        with contextlib.suppress(KeyError):
            await self._update(task_id, state=TaskState.FAILED, needs_you_reason=None, summary=reason)
