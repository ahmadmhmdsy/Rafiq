"""`rafiqsham setup`: write a first config.yaml and, if asked, start RafiqSham when you log in.

It only runs when you type it. It never overwrites a file, never reads or creates `.env`, and never
changes the network: `tailscale serve` stays a step you take yourself.
"""

from __future__ import annotations

import json
import re
from collections.abc import Callable
from pathlib import Path
from typing import Any

import yaml

from rafiq.config import AgentConfig
from rafiq.doctor import OK, Runner, check_repo

# Keeps the first name: a second file beside an older rafiq.cmd would start the server twice.
AUTOSTART_NAME = "rafiq.cmd"

# Agents that need no paths of their own. Others are added by hand from config.example.yaml.
KNOWN_AGENTS: dict[str, AgentConfig] = {
    "claude": AgentConfig(name="Claude Code", command="claude-agent-acp",
                          env_keys=["ANTHROPIC_API_KEY"], session_mode="default"),
    "dsh": AgentConfig(name="DeepSeek Harness", command="dsh", args=["--profile", "acp"],
                       env_keys=["DEEPSEEK_API_KEY", "DSH_HOME"]),
}
NO_AGENT = (
    "No coding agent found on PATH. Install one, open a new terminal and run this again:\n"
    "  Claude Code: npm install -g @agentclientprotocol/claude-agent-acp\n"
    "  dsh: put `dsh` on PATH, or copy config.example.yaml to config.yaml and set its paths"
)
NO_REPO = 'Name at least one project folder: uv run rafiqsham setup --repo "C:\\path\\to\\project"'


class SetupError(Exception):
    """Something the user has to fix first. Nothing was written."""


def find_agents(which: Callable[[str], str | None]) -> dict[str, AgentConfig]:
    return {key: agent for key, agent in KNOWN_AGENTS.items() if which(agent.command)}


def named_repos(paths: list[Path], which: Callable[[str], str | None], run: Runner) -> dict[str, str]:
    """Folder name -> full path. Every folder must be a Git repository and have its own name."""
    repos: dict[str, str] = {}
    for given in paths:
        path = given.expanduser().resolve()
        check = check_repo(path.name, path, which, run)
        if check.status != OK:
            raise SetupError(f"{check.detail}\n  -> {check.fix}" if path.is_dir() else check.detail)
        if repos.get(path.name, str(path)) != str(path):
            raise SetupError(f"Two folders are named {path.name}. Add one now and the other in config.yaml.")
        repos[path.name] = str(path)
    return repos


def tailscale_url(which: Callable[[str], str | None], run: Runner) -> str | None:
    """This PC's https address in the tailnet, or None when Tailscale is missing or signed out."""
    exe = which("tailscale")
    if exe is None:
        return None
    code, raw = run([exe, "status", "--json"], 15)
    try:
        name = json.loads(raw)["Self"]["DNSName"].rstrip(".") if code == 0 else ""
    except (json.JSONDecodeError, KeyError, TypeError, AttributeError):
        return None
    return f"https://{name}" if re.fullmatch(r"[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+", name) else None


def render_config(agents: dict[str, AgentConfig], repos: dict[str, str], public_url: str | None) -> str:
    data: dict[str, Any] = {}
    if public_url:
        data["public_url"] = public_url
    data["agents"] = {k: a.model_dump(exclude_defaults=True) for k, a in agents.items()}
    data["repos"] = repos
    return (
        "# Written by `rafiqsham setup`. Edit it freely: setup never overwrites it.\n"
        "# All settings are in server/config.example.yaml. Keep secrets in .env, not here.\n"
        + yaml.safe_dump(data, sort_keys=False, allow_unicode=True)
    )


def create_file(path: Path, text: str) -> bool:
    """Create path with text. Returns False, changing nothing, when it already exists."""
    path.parent.mkdir(parents=True, exist_ok=True)
    try:
        with path.open("x", encoding="utf-8", newline="") as f:
            f.write(text)
    except FileExistsError:
        return False
    return True


def startup_folder(appdata: str) -> Path:
    return Path(appdata) / "Microsoft" / "Windows" / "Start Menu" / "Programs" / "Startup"


def autostart_script(serve_ps1: Path, data_dir: str | None) -> str:
    def quoted(value: object) -> str:
        return str(value).replace("%", "%%")  # a single % starts a variable in a .cmd file

    lines = ["@echo off", "chcp 65001 >nul"]
    if data_dir:
        lines.append(f'set "RAFIQ_DATA_DIR={quoted(data_dir)}"')
    lines.append(
        'start "" powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden '
        f'-File "{quoted(serve_ps1)}"'
    )
    return "\r\n".join(lines) + "\r\n"
