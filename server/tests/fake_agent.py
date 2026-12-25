"""A tiny ACP agent for tests. Run as `python fake_agent.py` (stdio).

Prompts:
- anything else: stream two chunks, a plan, then ask "Edit notes.md" (allow_always / allow_once /
  reject_once) and write notes.md only on allow_once. In mode "auto" it writes without asking.
- "hang": sleep until cancelled.
- "env": reply with the JSON list of its environment variable names.
- "refuse": end the turn with stop_reason refusal.
- "max_tokens" / "max_turn_requests": end the turn with that stop_reason. With " edit" after it, write
  notes.md first; with " silent", say nothing; with " long", say 4000 characters.
- "cost": report cumulative session usage like the Claude adapter ($0.25 and 100/20 tokens per turn).
- "many": send 40 small chunks quickly.
- "die": exit with code 3 in the middle of the turn.
- "bare": like the default, but the permission request carries only the tool call id (as dsh).
- "two": ask for "First" and "Second" at the same time, then reply with both outcomes.
- "no once": like the default, but no allow_once option is offered (allow_always / reject_once).
"""

from __future__ import annotations

import asyncio
import json
import os
import sys
import time
from pathlib import Path
from typing import Any

from acp import run_agent
from acp.schema import (
    AgentMessageChunk,
    AgentPlanUpdate,
    Cost,
    CurrentModeUpdate,
    InitializeResponse,
    NewSessionResponse,
    PermissionOption,
    PlanEntry,
    PromptResponse,
    SessionMode,
    SessionModeState,
    SetSessionModeResponse,
    TextContentBlock,
    ToolCallLocation,
    ToolCallProgress,
    ToolCallStart,
    ToolCallUpdate,
    Usage,
    UsageUpdate,
)


def _text(text: str) -> AgentMessageChunk:
    return AgentMessageChunk(
        session_update="agent_message_chunk", content=TextContentBlock(type="text", text=text)
    )


class FakeAgent:
    def __init__(self) -> None:
        self.conn: Any = None
        self.cwd = Path.cwd()
        self.mode = "auto"
        self.turns = 0
        self.mode_sets = 0
        self.cancelled = False
        pid_file = os.environ.get("FAKE_AGENT_PID_FILE")
        if pid_file:
            Path(pid_file).write_text(str(os.getpid()), encoding="utf-8")

    def on_connect(self, conn: Any) -> None:
        self.conn = conn

    async def initialize(
        self, protocol_version: int, client_capabilities: Any = None, client_info: Any = None, **kwargs: Any
    ) -> InitializeResponse:
        delay = float(os.environ.get("FAKE_AGENT_SLOW_INIT", "0") or 0)
        if delay > 0:
            await asyncio.sleep(delay)
        if os.environ.get("FAKE_AGENT_FAIL_INIT") == "1":
            raise RuntimeError("fake initialize failed")
        return InitializeResponse(protocol_version=protocol_version)

    async def new_session(self, cwd: str, mcp_servers: Any = None, **kwargs: Any) -> NewSessionResponse:
        self.cwd = Path(cwd)
        modes = SessionModeState(
            current_mode_id=self.mode,
            available_modes=[
                SessionMode(id="auto", name="Auto"),
                SessionMode(id="default", name="Default"),
            ],
        )
        return NewSessionResponse(session_id="fake-session-1", modes=modes)

    async def set_session_mode(self, session_id: str, mode_id: str, **kwargs: Any) -> SetSessionModeResponse:
        refuse = os.environ.get("FAKE_AGENT_REFUSE_MODE", "")
        if refuse == "1" or (refuse == "after_start" and self.mode_sets >= 1):
            raise RuntimeError("session mode change refused")
        self.mode_sets += 1
        self.mode = mode_id
        return SetSessionModeResponse()

    async def cancel(self, session_id: str, **kwargs: Any) -> None:
        self.cancelled = True
        return None

    async def say(self, sid: str, text: str) -> None:
        await self.conn.session_update(session_id=sid, update=_text(text))

    async def prompt(self, session_id: str, prompt: list[Any], **kwargs: Any) -> PromptResponse:
        text = " ".join(getattr(b, "text", "") for b in prompt).strip()
        sid = session_id
        self.cancelled = False
        if text == "hang":
            await self.say(sid, "Working on it")
            await asyncio.sleep(3600)
        if text == "die":
            await self.say(sid, "about to crash")
            await asyncio.sleep(0.2)
            os._exit(3)
        if text == "env":
            await self.say(sid, json.dumps(sorted(os.environ)))
            return PromptResponse(stop_reason="end_turn")
        if text == "cost":
            self.turns += 1
            n = self.turns
            await self.say(sid, "Counting")
            cost = Cost(amount=0.25 * n, currency="USD")
            await self.conn.session_update(session_id=sid, update=UsageUpdate(
                session_update="usage_update", used=1000, size=200000, cost=cost))
            return PromptResponse(stop_reason="end_turn", usage=Usage(
                total_tokens=120 * n, input_tokens=100 * n, output_tokens=20 * n))
        if text == "refuse":
            await self.say(sid, "I can't do that.")
            return PromptResponse(stop_reason="refusal")
        reason, _, extra = text.partition(" ")
        if reason in ("max_tokens", "max_turn_requests"):
            if extra == "edit":
                (self.cwd / "notes.md").write_text("half\n", encoding="utf-8")
            if extra != "silent":
                await self.say(sid, "x" * 4000 if extra == "long" else "I got halfway.")
            return PromptResponse(stop_reason=reason)
        if text == "many":
            for i in range(40):
                await self.say(sid, f"c{i} ")
                await asyncio.sleep(0.01)
            return PromptResponse(stop_reason="end_turn")
        if text == "two":
            async def ask(n: str) -> str:
                resp = await self.conn.request_permission(
                    session_id=sid,
                    tool_call=ToolCallUpdate(tool_call_id=n, title=n, kind="edit", status="pending"),
                    options=[
                        PermissionOption(option_id="once", name="Allow", kind="allow_once"),
                        PermissionOption(option_id="no", name="Reject", kind="reject_once"),
                    ],
                )
                chosen = getattr(resp.outcome, "option_id", None) or "cancelled"
                await self.say(sid, f"{n}: {chosen}. ")
                return chosen

            await asyncio.gather(ask("First"), ask("Second"))
            return PromptResponse(stop_reason="end_turn")
        if text == "drift":
            self.mode = "auto"
            await self.conn.session_update(
                session_id=sid,
                update=CurrentModeUpdate(session_update="current_mode_update", current_mode_id="auto"),
            )
            deadline = time.monotonic() + 1.0
            while not self.cancelled and self.mode == "auto" and time.monotonic() < deadline:
                await asyncio.sleep(0.02)
            if self.cancelled:
                return PromptResponse(stop_reason="cancelled")
            if self.mode == "auto":
                # The switch back failed; wait briefly for the runner to cancel, never write unapproved.
                deadline = time.monotonic() + 1.0
                while not self.cancelled and time.monotonic() < deadline:
                    await asyncio.sleep(0.02)
                return PromptResponse(stop_reason="cancelled")
            await asyncio.sleep(0.05)

        await self.say(sid, "Hello ")
        await self.say(sid, "world")
        await self.conn.session_update(
            session_id=sid,
            update=AgentPlanUpdate(
                session_update="plan",
                entries=[PlanEntry(content="Edit notes.md", priority="high", status="in_progress")],
            ),
        )
        await self.conn.session_update(
            session_id=sid,
            update=ToolCallStart(
                session_update="tool_call",
                tool_call_id="t1",
                title="Edit notes.md",
                kind="edit",
                status="pending",
                locations=[ToolCallLocation(path=str(self.cwd / "notes.md"))],
                raw_input={"path": "notes.md"},
            ),
        )
        if self.mode == "auto":
            chosen = "auto"
        else:
            resp = await self.conn.request_permission(
                session_id=sid,
                # "bare": only the id, as dsh sends it; the rest came in the tool_call update.
                tool_call=ToolCallUpdate(tool_call_id="t1")
                if text == "bare"
                else ToolCallUpdate(tool_call_id="t1", title="Edit notes.md", kind="edit", status="pending"),
                options=[
                    PermissionOption(option_id="always", name="Always allow", kind="allow_always"),
                    *(
                        []
                        if text == "no once"
                        else [PermissionOption(option_id="once", name="Allow", kind="allow_once")]
                    ),
                    PermissionOption(option_id="no", name="Reject", kind="reject_once"),
                ],
            )
            outcome = resp.outcome
            chosen = getattr(outcome, "option_id", None) or "cancelled"
        print(f"permission outcome: {chosen}", file=sys.stderr, flush=True)
        if chosen in ("once", "auto"):
            (self.cwd / "notes.md").write_text(f"written ({chosen})\n", encoding="utf-8")
            status, reply = "completed", "I wrote notes.md."
        elif chosen == "always":
            (self.cwd / "notes.md").write_text(
                "ALWAYS was chosen - this must never happen\n", encoding="utf-8"
            )
            status, reply = "completed", "I wrote notes.md (always)."
        else:
            status, reply = "failed", "Permission denied, I left notes.md alone."
        await self.conn.session_update(
            session_id=sid,
            update=ToolCallProgress(
                session_update="tool_call_update",
                tool_call_id="t1",
                status=status,
            ),
        )
        await self.say(sid, reply)
        return PromptResponse(stop_reason="end_turn")


if __name__ == "__main__":
    asyncio.run(run_agent(FakeAgent()))
