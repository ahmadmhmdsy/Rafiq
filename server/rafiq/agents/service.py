"""TaskService: start, follow up, cancel and finish agent tasks.

Each task gets its own git worktree and agent process. Turns of one task run one after another
(a per-task lock); at most `max_parallel_tasks` turns run at once across tasks. A task waiting
for a free slot stays `working` with the summary "Queued".

After a turn the agent process stays alive for follow-up messages; it is stopped when the task
is marked done, cancelled, or fails. A follow-up to a task whose process is gone starts a new one
(in a fresh ACP session: the agent's earlier context is not restored).
"""

from __future__ import annotations

import asyncio
import contextlib
import time
from pathlib import Path
from typing import Any

import structlog
from acp.schema import PermissionOption, ToolCallUpdate

from rafiq.agents.registry import AgentRegistry, agent_env
from rafiq.agents.runner import AcpRunner, Decision, DenyAllGate, PermissionGate, RunnerError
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
TERMINAL = {TaskState.DONE, TaskState.CANCELLED}
CANCEL_WAIT_S = 10
MODE_LOST_REASON = "Agent left the approval mode and could not be switched back"


def monotonic() -> float:
    """Wall-clock for turn timing, kept behind a seam so tests can control time."""
    return time.monotonic()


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
            await self._update(task_id, state=TaskState.WORKING, needs_you_reason=None)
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
        for task_id in list(self._turns):
            await self._wait_turns(self._cancel_turns(task_id), task_id)
        for task_id in list(self._runners):
            await self._stop_runner(task_id)

    # PermissionGate for the runners: forwards to whatever gate is installed now (B5 swaps it).
    async def request(
        self, task_id: str, tool_call: ToolCallUpdate, options: list[PermissionOption]
    ) -> Decision:
        return await self.gate.request(task_id, tool_call, options)

    async def release(self, task_id: str) -> None:
        release = getattr(self.gate, "release", None)
        if release is not None:
            try:
                await release(task_id)
            except Exception:  # noqa: BLE001
                log.exception("gate_release_failed", task_id=task_id)

    # ------------------------------------------------------------------ turns

    def _schedule(self, task_id: str, text: str) -> None:
        turn = asyncio.create_task(self._turn(task_id, text), name=f"rafiq-turn-{task_id}")
        self._turns.setdefault(task_id, set()).add(turn)
        turn.add_done_callback(lambda t: self._turns.get(task_id, set()).discard(t))

    async def _turn(self, task_id: str, text: str) -> None:
        with bind_task(task_id):
            wait_started = monotonic()
            queued = False
            started: float | None = None
            stop_reason = "error"
            try:
                async with self._locks.setdefault(task_id, asyncio.Lock()):
                    queued = self._slots.locked()
                    if queued:
                        log.info("turn_queued", task_id=task_id)
                        await self._update(task_id, summary=QUEUED)
                    async with self._slots:
                        if task_id in self._ended or self._closing:
                            stop_reason = "server_restarted" if self._closing else "cancelled"
                            return
                        if queued:
                            await self._update(task_id, summary=None)
                        started = monotonic()
                        log.info(
                            "turn_started", task_id=task_id, queued=queued,
                            waited_seconds=round(started - wait_started, 3),
                        )
                        stop_reason = await self._run_turn(task_id, text)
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

    async def _run_turn(self, task_id: str, text: str) -> str:
        runner = self._runners.get(task_id)
        if runner is None or not runner.alive:
            runner = await self._start_runner(task_id)
            if runner is None:
                return "blocked"
        started = time.monotonic()
        try:
            stop_reason = await runner.prompt(text)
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
        else:  # end_turn, max_tokens, max_turn_requests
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

    async def _stop_runner(self, task_id: str) -> None:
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
