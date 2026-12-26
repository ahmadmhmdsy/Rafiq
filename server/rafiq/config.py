"""Settings: RAFIQ_* environment variables, then <data_dir>/config.yaml, then defaults.

Secrets are never stored here. Agents get secrets by *name* (``env_keys``) from the server's own
environment at launch time.
"""

from __future__ import annotations

import os
import socket
from functools import lru_cache
from pathlib import Path

from pydantic import BaseModel, Field, field_validator, model_validator
from pydantic_settings import (
    BaseSettings,
    PydanticBaseSettingsSource,
    SettingsConfigDict,
    YamlConfigSettingsSource,
)
from tzlocal import get_localzone_name

from rafiq.logging_setup import LOG_LEVELS


def default_data_dir() -> Path:
    # ~/.rafiq, RAFIQ_* and rafiq.db keep the first name, so existing setups go on working.
    return Path(os.environ.get("RAFIQ_DATA_DIR") or Path.home() / ".rafiq").expanduser()


def config_file() -> Path:
    return default_data_dir() / "config.yaml"


class AgentConfig(BaseModel):
    name: str
    command: str
    args: list[str] = Field(default_factory=list)
    env_keys: list[str] = Field(default_factory=list)
    """Names of environment variables passed through to the agent (values never logged)."""
    env: dict[str, str] = Field(default_factory=dict)
    """Fixed, non-secret environment values for the agent (e.g. TSX_TSCONFIG_PATH)."""
    session_mode: str | None = None
    """ACP session mode forced after new_session, so every action asks (claude: "default")."""
    untested: bool = False


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="RAFIQ_", env_nested_delimiter="__", extra="ignore")

    data_dir: Path = Field(default_factory=default_data_dir)
    bind_host: str = "127.0.0.1"
    port: int = 8787
    server_name: str = Field(default_factory=socket.gethostname)
    debug: bool = False  # RAFIQ_DEBUG=1 enables /v1/debug/* routes
    log_level: str = "INFO"  # RAFIQ_LOG_LEVEL: DEBUG, INFO, WARNING or ERROR
    public_url: str | None = None  # base URL the phone uses, e.g. https://pc.tailnet.ts.net
    database_url: str = ""
    coordinator_model: str = "deepseek/deepseek-chat"
    approval_timeout_min: float = Field(default=30, gt=0)
    approval_sweep_seconds: float = Field(default=15, gt=0)  # how often pending approvals are expired
    max_parallel_tasks: int = Field(default=3, ge=1)
    agent_idle_min: float = Field(default=30, ge=0)  # stop an agent idle this long after a turn; 0 = never
    timezone: str = Field(default_factory=get_localzone_name)  # this computer's own time zone
    brief_time: str = "08:00"
    push_contact: str = "mailto:rafiq@localhost"  # VAPID "sub" claim: mailto: or https: of the owner
    agents: dict[str, AgentConfig] = Field(default_factory=dict)
    repos: dict[str, Path] = Field(default_factory=dict)

    @field_validator("log_level", mode="before")
    @classmethod
    def _check_log_level(cls, value: object) -> str:
        if isinstance(value, str):
            name = value.strip().upper()
            if name in LOG_LEVELS:
                return name
        raise ValueError("log_level must be one of DEBUG, INFO, WARNING, ERROR")

    @model_validator(mode="after")
    def _derive(self) -> Settings:
        self.data_dir = Path(self.data_dir).expanduser()
        if not self.database_url:
            self.database_url = f"sqlite+aiosqlite:///{(self.data_dir / 'rafiq.db').as_posix()}"
        return self

    @classmethod
    def settings_customise_sources(
        cls,
        settings_cls: type[BaseSettings],
        init_settings: PydanticBaseSettingsSource,
        env_settings: PydanticBaseSettingsSource,
        dotenv_settings: PydanticBaseSettingsSource,
        file_secret_settings: PydanticBaseSettingsSource,
    ) -> tuple[PydanticBaseSettingsSource, ...]:
        # No dotenv source on purpose: ~/.rafiq/.env is never read by the settings loader.
        yaml_source = YamlConfigSettingsSource(
            settings_cls, yaml_file=config_file(), yaml_file_encoding="utf-8"
        )
        return (init_settings, env_settings, yaml_source)


@lru_cache
def get_settings() -> Settings:
    return Settings()
