"""The coordinator's only tools. None of them runs a shell command or touches files directly."""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import Any

import structlog

from rafiq.agents import TaskService
from rafiq.contracts.models import NewTaskRequest, TaskState
from rafiq.db import Database, TaskRepo
from rafiq.errors import ApiError

log = structlog.get_logger("rafiq.coordinator")

TOOLS: list[dict[str, Any]] = [
    {
        "type": "function",
        "function": {
            "name": "start_task",
            "description": "Start a coding agent on a task in one repo. It works in its own git worktree.",
            "parameters": {
                "type": "object",
                "properties": {
                    "title": {"type": "string", "description": "Short title, under 80 characters."},
                    "prompt": {"type": "string", "description": "Full instructions for the agent."},
                    "agent": {"type": "string", "description": "Agent id from the Agents list."},
                    "repo": {"type": "string", "description": "Repo id from the Repo ids list."},
                },
                "required": ["title", "prompt", "agent", "repo"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "list_tasks",
            "description": "List recent tasks, newest first, optionally only one state.",
            "parameters": {
                "type": "object",
                "properties": {
                    "state": {"type": "string", "enum": [s.value for s in TaskState]},
                },
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "send_to_task",
            "description": "Send a follow-up message to a task's agent.",
            "parameters": {
                "type": "object",
                "properties": {"task_id": {"type": "string"}, "text": {"type": "string"}},
                "required": ["task_id", "text"],
            },
        },
    },
    {
        "type": "function",
        "function": {
            "name": "cancel_task",
            "description": "Cancel a task and stop its agent.",
            "parameters": {
                "type": "object",
                "properties": {"task_id": {"type": "string"}},
                "required": ["task_id"],
            },
        },
    },
]

TOOL_NAMES = {t["function"]["name"] for t in TOOLS}


@dataclass
class ToolResult:
    content: dict[str, Any]
    started_task_id: str | None = None
    error: str | None = None
    extra: dict[str, Any] = field(default_factory=dict)

    def json(self) -> str:
        return json.dumps(self.content, ensure_ascii=False)


def _str(args: dict[str, Any], key: str) -> str:
    value = args.get(key)
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"'{key}' is required.")
    return value


class ToolRunner:
    def __init__(self, tasks: TaskService, db: Database) -> None:
        self.tasks = tasks
        self.db = db

    async def run(self, name: str, raw_args: str | dict[str, Any] | None) -> ToolResult:
        if name not in TOOL_NAMES:
            log.warning("coordinator_tool_failed", tool=name, error="UnknownTool")
            return self._error(f"Unknown tool '{name}'.")
        try:
            args = raw_args if isinstance(raw_args, dict) else json.loads(raw_args or "{}")
            if not isinstance(args, dict):
                raise ValueError("arguments must be a JSON object")
        except ValueError as exc:
            log.warning("coordinator_tool_failed", tool=name, error=type(exc).__name__)
            return self._error(f"Bad arguments for {name}: {exc}")
        try:
            return await getattr(self, f"_{name}")(args)
        except ApiError as exc:
            log.warning("coordinator_tool_failed", tool=name, error=type(exc).__name__)
            return self._error(exc.message)
        except ValueError as exc:
            log.warning("coordinator_tool_failed", tool=name, error=type(exc).__name__)
            return self._error(str(exc))
        except Exception as exc:  # noqa: BLE001 - the model gets an error result, unexpected ones are logged
            log.exception("coordinator_tool_failed", tool=name, error=type(exc).__name__)
            return self._error(f"Tool failed: {type(exc).__name__}.")

    @staticmethod
    def _error(message: str) -> ToolResult:
        return ToolResult({"error": message}, error=message)

    async def _start_task(self, args: dict[str, Any]) -> ToolResult:
        req = NewTaskRequest(
            title=str(args.get("title") or "")[:200],
            prompt=_str(args, "prompt"),
            agent=_str(args, "agent"),
            repo=_str(args, "repo"),
        )
        task = await self.tasks.start(req)
        return ToolResult(
            {"task_id": task.id, "state": task.state.value, "agent": task.agent, "repo": task.repo},
            started_task_id=task.id,
        )

    async def _list_tasks(self, args: dict[str, Any]) -> ToolResult:
        state = args.get("state")
        try:
            wanted = TaskState(state) if state else None
        except ValueError:
            # Translated to a clearer ValueError; run() logs coordinator_tool_failed for it.
            raise ValueError(f"Unknown state '{state}'.") from None
        async with self.db.session() as s:
            tasks = await TaskRepo(s).list(wanted, limit=20)
        return ToolResult(
            {
                "tasks": [
                    {
                        "id": t.id,
                        "title": t.title,
                        "state": t.state.value,
                        "agent": t.agent,
                        "repo": t.repo,
                        "needs_you_reason": t.needs_you_reason,
                        "summary": (t.summary or "")[:300] or None,
                    }
                    for t in tasks
                ]
            }
        )

    async def _send_to_task(self, args: dict[str, Any]) -> ToolResult:
        task_id = _str(args, "task_id")
        await self.tasks.send(task_id, _str(args, "text"))
        return ToolResult({"task_id": task_id, "sent": True})

    async def _cancel_task(self, args: dict[str, Any]) -> ToolResult:
        task = await self.tasks.cancel(_str(args, "task_id"))
        return ToolResult({"task_id": task.id, "state": task.state.value})
