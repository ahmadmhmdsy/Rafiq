"""Step Zero S1: drive coding agents over ACP from Python and answer their permission requests.

Throwaway spike. Usage:
    uv run python acp_spike.py --agent dsh|claude --cwd "<repo path>" "<prompt>"

--auto approve|deny answers every permission request without asking (for scripted checks).
Approve always maps to the agent's allow_once option and deny to reject_once.
allow_always / reject_always are never chosen.
"""

from __future__ import annotations

import argparse
import asyncio
import collections
import json
import os
import shutil
import sys
import time
from pathlib import Path
from typing import Any

import acp
from acp.schema import (
    AllowedOutcome,
    ClientCapabilities,
    DeniedOutcome,
    Implementation,
    RequestPermissionResponse,
    TextContentBlock,
)
from rich.console import Console

HERE = Path(__file__).resolve().parent
LOG_DIR = HERE / "logs"
console = Console(highlight=False)

ANSWER_TIMEOUT_S = 120
RAW_INPUT_MAX = 2000


# ---------------------------------------------------------------- config / launch


def load_dotenv(path: Path) -> dict[str, str]:
    """Parse KEY=VALUE lines. Values are never printed or logged."""
    out: dict[str, str] = {}
    if not path.is_file():
        return out
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        out[k.strip()] = v.strip().strip('"').strip("'")
    return out


# Env keys each agent may receive, on top of acp.default_environment() (PATH, SYSTEMROOT, APPDATA, ...).
AGENT_ENV_KEYS = {
    "dsh": ["DEEPSEEK_API_KEY", "DSH_HOME"],
    "claude": ["ANTHROPIC_API_KEY", "CLAUDE_CODE_EXECUTABLE"],
}


def dsh_home() -> Path:
    return Path(os.environ.get("RAFIQ_DSH_DIR", r"D:\deepseek-harness_2"))


def dsh_command() -> list[str]:
    """dsh is a pnpm source checkout here, not on PATH. Prefer PATH if it ever is."""
    exe = shutil.which("dsh")
    if exe:
        return [exe, "--profile", "acp"]
    home = dsh_home()
    tsx = home / "node_modules" / "tsx" / "dist" / "esm" / "index.mjs"
    bin_ts = home / "apps" / "cli" / "src" / "bin.ts"
    node = shutil.which("node")
    if not (node and tsx.is_file() and bin_ts.is_file()):
        sys.exit(f"dsh not found on PATH and not at {home} (set RAFIQ_DSH_DIR)")
    # --import needs a file URL so it resolves no matter what the process cwd is.
    return [node, "--import", tsx.as_uri(), str(bin_ts), "--profile", "acp"]


def claude_command() -> list[str]:
    """@agentclientprotocol/claude-agent-acp: its package bin is `claude-agent-acp` (dist/index.js)."""
    local = HERE / "node_modules" / "@agentclientprotocol" / "claude-agent-acp" / "dist" / "index.js"
    node = shutil.which("node")
    if local.is_file() and node:
        return [node, str(local)]
    exe = shutil.which("claude-agent-acp")
    if exe:
        return [exe]
    sys.exit(
        "claude-agent-acp not found. Install it into rafiq-step0 with "
        "`npm install @agentclientprotocol/claude-agent-acp` (see NOTES.md)."
    )


def agent_launch(agent: str) -> tuple[list[str], dict[str, str]]:
    cmd = dsh_command() if agent == "dsh" else claude_command()
    dotenv = load_dotenv(HERE / ".env")
    env: dict[str, str] = {}
    if agent == "dsh" and not shutil.which("dsh"):
        # tsx reads tsconfig.json from the process cwd (the target repo); without dsh's own
        # tsconfig the workspace packages resolve to stale dist builds and boot fails.
        env["TSX_TSCONFIG_PATH"] = str(dsh_home() / "tsconfig.json")
    for key in AGENT_ENV_KEYS[agent]:
        val = dotenv.get(key) or os.environ.get(key)
        if val:
            env[key] = val
    return cmd, env


# ---------------------------------------------------------------- terminal answer


async def ask_terminal(question: str, timeout: float) -> str | None:
    """Read one line from the terminal with a timeout, without leaving a thread stuck in input()."""
    console.print(question, end="")
    loop = asyncio.get_running_loop()
    deadline = loop.time() + timeout
    if os.name == "nt":
        import msvcrt

        buf = ""
        while loop.time() < deadline:
            while msvcrt.kbhit():
                ch = msvcrt.getwche()
                if ch in "\r\n":
                    print()
                    return buf.strip()
                if ch == "\b":
                    buf = buf[:-1]
                else:
                    buf += ch
            await asyncio.sleep(0.05)
        print()
        return None
    try:
        line = await asyncio.wait_for(loop.run_in_executor(None, sys.stdin.readline), timeout)
        return line.strip()
    except TimeoutError:
        return None


# ---------------------------------------------------------------- client


def _text_of(content: Any) -> str:
    if content is None:
        return ""
    text = getattr(content, "text", None)
    if isinstance(text, str):
        return text
    return f"<{getattr(content, 'type', type(content).__name__)}>"


def _raw_input_str(raw: Any) -> str:
    if raw is None:
        return ""
    if isinstance(raw, str):
        return raw
    try:
        return json.dumps(raw, indent=2, ensure_ascii=False, default=str)
    except TypeError:
        return str(raw)


class TerminalClient(acp.Client):
    def __init__(self, agent: str, auto: str | None) -> None:
        self.agent = agent
        self.auto = auto
        self.update_types: collections.Counter[str] = collections.Counter()
        self.option_kinds: list[list[str]] = []
        self.decisions: list[str] = []
        self._streaming = ""  # which chunk kind is mid-line

    def _end_stream(self) -> None:
        if self._streaming:
            console.print()
            self._streaming = ""

    async def session_update(self, session_id: str, update: Any, **kwargs: Any) -> None:
        kind = getattr(update, "session_update", type(update).__name__)
        self.update_types[kind] += 1
        if kind in ("agent_message_chunk", "agent_thought_chunk"):
            if self._streaming != kind:
                self._end_stream()
                if kind == "agent_thought_chunk":
                    console.print("[dim](thinking) [/dim]", end="")
                self._streaming = kind
            style = "dim" if kind == "agent_thought_chunk" else None
            console.print(_text_of(update.content), end="", style=style, markup=False)
        elif kind in ("tool_call", "tool_call_update"):
            self._end_stream()
            title = getattr(update, "title", None) or ""
            tkind = getattr(update, "kind", None) or ""
            status = getattr(update, "status", None) or ""
            console.print(f"[cyan][tool][/cyan] {title} {tkind} {status}".rstrip(), markup=True)
        elif kind == "plan":
            self._end_stream()
            console.print("[magenta][plan][/magenta]")
            for e in update.entries:
                console.print(f"  - [{e.status}] ({e.priority}) {e.content}", markup=False)
        else:
            self._end_stream()
            console.print(f"[dim][update] {kind}[/dim]")

    async def request_permission(
        self, session_id: str, tool_call: Any, options: list[Any], **kwargs: Any
    ) -> RequestPermissionResponse:
        self._end_stream()
        kinds = [o.kind for o in options]
        self.option_kinds.append(kinds)
        console.rule(f"[bold yellow]{self.agent} asks permission")
        console.print(f"title    : {tool_call.title}", markup=False)
        console.print(f"kind     : {tool_call.kind}", markup=False)
        for loc in tool_call.locations or []:
            console.print(f"location : {loc.path}" + (f":{loc.line}" if loc.line is not None else ""), markup=False)
        raw = _raw_input_str(getattr(tool_call, "raw_input", None))
        if raw:
            console.print("raw input:", markup=False)
            console.print(raw[:RAW_INPUT_MAX] + (" ...(cut)" if len(raw) > RAW_INPUT_MAX else ""), markup=False)
        console.print("options  :", markup=False)
        for o in options:
            console.print(f"  {o.option_id}  {o.kind}  ({o.name})", markup=False)

        allow = next((o for o in options if o.kind == "allow_once"), None)
        reject = next((o for o in options if o.kind == "reject_once"), None)

        if self.auto:
            answer = "a" if self.auto == "approve" else "d"
            console.print(f"[auto] {answer}")
        else:
            answer = await ask_terminal(
                f"a = approve once, d = deny  (deny in {ANSWER_TIMEOUT_S}s) > ", ANSWER_TIMEOUT_S
            )
            if answer is None:
                console.print("[red]no answer in time: deny[/red]")
                answer = "d"

        if answer.lower().startswith("a"):
            if allow is None:
                console.print("[red]agent offered no allow_once option: denying instead[/red]")
            else:
                self.decisions.append("approved")
                console.print(f"[green]-> allow_once ({allow.option_id})[/green]")
                return RequestPermissionResponse(outcome=AllowedOutcome(option_id=allow.option_id))
        self.decisions.append("denied")
        if reject is not None:
            console.print(f"[red]-> reject_once ({reject.option_id})[/red]")
            return RequestPermissionResponse(outcome=AllowedOutcome(option_id=reject.option_id))
        # No reject_once offered: never fall back to reject_always; cancel the request instead.
        console.print("[red]-> no reject_once offered: outcome cancelled[/red]")
        return RequestPermissionResponse(outcome=DeniedOutcome())


# ---------------------------------------------------------------- main


async def run(agent: str, cwd: Path, prompt: str, auto: str | None) -> int:
    loop = asyncio.get_running_loop()
    if os.name == "nt" and type(loop).__name__ != "ProactorEventLoop":
        sys.exit(f"needs the Proactor event loop on Windows, got {type(loop).__name__}")

    cmd, env = agent_launch(agent)
    LOG_DIR.mkdir(exist_ok=True)
    stderr_log = LOG_DIR / f"{agent}-stderr.log"
    console.print(f"[dim]launch: {' '.join(_quote(c) for c in cmd)}[/dim]")
    console.print(f"[dim]env keys passed beyond defaults: {sorted(env) or 'none'}[/dim]")
    console.print(f"[dim]agent stderr -> {stderr_log}[/dim]")

    client = TerminalClient(agent, auto)
    started = time.monotonic()
    stop_reason = "error"
    with stderr_log.open("ab") as err:
        async with acp.spawn_agent_process(
            client,
            cmd[0],
            *cmd[1:],
            env=env,
            cwd=cwd,
            transport_kwargs={"stderr": err, "limit": 16 * 1024 * 1024},
        ) as (conn, proc):
            init = await conn.initialize(
                protocol_version=acp.PROTOCOL_VERSION,
                client_capabilities=ClientCapabilities(),
                client_info=Implementation(name="rafiq-step0", version="0.1.0"),
            )
            agent_info = getattr(init, "agent_info", None)
            console.print(
                f"[dim]initialized: protocol {init.protocol_version}, agent "
                f"{getattr(agent_info, 'name', '?')} {getattr(agent_info, 'version', '')}[/dim]"
            )
            session = await conn.new_session(cwd=str(cwd), mcp_servers=[])
            console.print(f"[dim]session: {session.session_id}[/dim]")
            modes = session.modes
            if modes is not None:
                console.print(f"[dim]session mode: {modes.current_mode_id}[/dim]")
                ids = {m.id for m in modes.available_modes}
                # claude-agent-acp starts in the user's Claude Code default mode (here "auto"), which
                # approves edits by itself. Force the mode where every action asks the client.
                if "default" in ids and modes.current_mode_id != "default":
                    await conn.set_session_mode(session_id=session.session_id, mode_id="default")
                    console.print("[dim]session mode -> default (every action asks)[/dim]")
            try:
                resp = await conn.prompt(
                    session_id=session.session_id,
                    prompt=[TextContentBlock(type="text", text=prompt)],
                )
                stop_reason = resp.stop_reason
            except (KeyboardInterrupt, asyncio.CancelledError):
                await conn.cancel(session_id=session.session_id)
                stop_reason = "cancelled (client)"
            client._end_stream()

    secs = time.monotonic() - started
    console.rule("done")
    console.print(f"stop reason     : {stop_reason}")
    console.print(f"seconds         : {secs:.1f}")
    console.print(f"session updates : {dict(client.update_types)}")
    console.print(f"option kinds    : {client.option_kinds}")
    console.print(f"decisions       : {client.decisions}")
    with (LOG_DIR / "observations.jsonl").open("a", encoding="utf-8") as f:
        f.write(
            json.dumps(
                {
                    "agent": agent,
                    "stop_reason": stop_reason,
                    "seconds": round(secs, 1),
                    "update_types": dict(client.update_types),
                    "option_kinds": client.option_kinds,
                    "decisions": client.decisions,
                    "launch": cmd,
                }
            )
            + "\n"
        )
    return 0


def _quote(s: str) -> str:
    return f'"{s}"' if " " in s else s


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--agent", choices=["dsh", "claude"], required=True)
    ap.add_argument("--cwd", required=True, help="repo the agent works in (spaces are fine)")
    ap.add_argument("--auto", choices=["approve", "deny"], help="answer every permission request automatically")
    ap.add_argument("prompt")
    a = ap.parse_args()
    cwd = Path(a.cwd).expanduser().resolve()
    if not cwd.is_dir():
        sys.exit(f"--cwd is not a directory: {cwd}")
    sys.exit(asyncio.run(run(a.agent, cwd, a.prompt, a.auto)))


if __name__ == "__main__":
    main()
