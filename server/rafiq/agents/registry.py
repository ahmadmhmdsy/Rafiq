"""Agents from config, whether their command exists, and the environment they are launched with."""

from __future__ import annotations

import os
import shutil
from collections.abc import Mapping
from pathlib import Path

from rafiq.config import AgentConfig, Settings
from rafiq.contracts.models import AgentInfo

BASE_ENV_KEYS = ("PATH", "SYSTEMROOT", "HOME", "USERPROFILE")
"""Always passed through. The ACP SDK also adds its own Windows essentials (APPDATA, TEMP, ...:
acp.transports.DEFAULT_INHERITED_ENV_VARS); none of them holds a secret."""


def command_available(command: str) -> bool:
    if shutil.which(command):
        return True
    p = Path(command)
    return p.is_absolute() and p.is_file()


def agent_env(agent: AgentConfig, environ: Mapping[str, str] | None = None) -> dict[str, str]:
    """os.environ filtered to BASE_ENV_KEYS + the agent's env_keys, plus its fixed env values.

    Every other variable (API keys of other tools, tokens, ...) is dropped. Names compare
    case-insensitively because Windows environment names do.
    """
    source = os.environ if environ is None else environ
    wanted = {k.upper() for k in (*BASE_ENV_KEYS, *agent.env_keys)}
    env = {k: v for k, v in source.items() if k.upper() in wanted}
    env.update(agent.env)
    return env


class AgentRegistry:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings

    def get(self, agent_id: str) -> AgentConfig | None:
        return self.settings.agents.get(agent_id)

    def list(self) -> list[AgentInfo]:
        return [
            AgentInfo(id=agent_id, name=cfg.name, available=command_available(cfg.command))
            for agent_id, cfg in self.settings.agents.items()
        ]
