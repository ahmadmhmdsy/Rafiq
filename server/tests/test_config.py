from pathlib import Path
from zoneinfo import ZoneInfo

from tzlocal import get_localzone_name

from rafiq.config import Settings


def test_defaults(isolated_data_dir):
    s = Settings()
    assert s.data_dir == isolated_data_dir
    assert (s.bind_host, s.port) == ("127.0.0.1", 8787)
    assert s.database_url == f"sqlite+aiosqlite:///{(isolated_data_dir / 'rafiq.db').as_posix()}"
    assert s.coordinator_model == "deepseek/deepseek-chat"
    assert s.approval_timeout_min == 30
    assert (s.timezone, s.brief_time) == (get_localzone_name(), "08:00")
    ZoneInfo(s.timezone)  # a real IANA name, on Windows too
    assert s.server_name


def test_yaml_and_env(isolated_data_dir, monkeypatch):
    isolated_data_dir.mkdir(parents=True)
    (isolated_data_dir / "config.yaml").write_text(
        "port: 9000\nserver_name: test-pc\n"
        "agents:\n  claude:\n    name: Claude Code\n    command: claude-agent-acp\n"
        "    env_keys: [ANTHROPIC_API_KEY]\n    session_mode: default\n"
        "repos:\n  demo: C:\\Users\\Some One\\my repo\n",
        encoding="utf-8",
    )
    monkeypatch.setenv("RAFIQ_PORT", "9100")  # env wins over yaml
    s = Settings()
    assert s.port == 9100
    assert s.server_name == "test-pc"
    assert s.agents["claude"].session_mode == "default"
    assert s.agents["claude"].env_keys == ["ANTHROPIC_API_KEY"]
    assert s.repos["demo"] == Path("C:\\Users\\Some One\\my repo")


def test_example_config_parses(isolated_data_dir):
    example = Path(__file__).resolve().parents[1] / "config.example.yaml"
    isolated_data_dir.mkdir(parents=True)
    (isolated_data_dir / "config.yaml").write_text(example.read_text(encoding="utf-8"), encoding="utf-8")
    s = Settings()
    assert set(s.agents) == {"dsh", "claude", "goose"}
    assert s.agents["goose"].untested is True
    assert s.agents["claude"].session_mode == "default"
