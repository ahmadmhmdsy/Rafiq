"""B9: `rafiqsham doctor` with PATH, commands and the clock faked (nothing real is run)."""

from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

from typer.testing import CliRunner

from rafiq import doctor
from rafiq.config import AgentConfig, Settings
from rafiq.db.migrate import upgrade_head
from rafiq.doctor import FIX, OK, WARN, Check, render, run_checks
from rafiq.notify.vapid import ensure_vapid

SECRET = "sk-THIS-MUST-NEVER-BE-PRINTED-123456"
SERVE_OK = {"Web": {"pc.tail.ts.net:443": {"Handlers": {"/": {"Proxy": "http://127.0.0.1:8787"}}}}}


class FakeRunner:
    def __init__(self, serve: dict | None = None, fail: set[str] = frozenset()) -> None:  # type: ignore[assignment]
        self.serve = SERVE_OK if serve is None else serve
        self.fail = fail
        self.calls: list[list[str]] = []

    def __call__(self, argv: list[str], timeout: float) -> tuple[int, str]:
        self.calls.append(argv)
        name = Path(argv[0]).stem
        if name in self.fail:
            return 1, "boom"
        if name == "git":
            return 0, "true"
        if argv[1:] == ["serve", "status", "--json"]:
            return 0, json.dumps(self.serve)
        if argv[1:] == ["version"]:
            return 0, "1.80.0\n  tailscale commit: abc"
        return 0, f"{name} 1.2.3"


def which_all(name: str) -> str | None:
    return f"C:\\Tools\\{name}.exe"


def ready(tmp_path: Path) -> tuple[Settings, dict[str, str]]:
    repo = tmp_path / "my repo"
    repo.mkdir()
    settings = Settings(
        agents={"dsh": AgentConfig(name="dsh", command="dsh", env_keys=["DEEPSEEK_API_KEY"])},
        repos={"app": repo},
    )
    settings.data_dir.mkdir(parents=True, exist_ok=True)
    (settings.data_dir / ".env").write_text("x=1\n", encoding="utf-8")
    if sys.platform != "win32":
        (settings.data_dir / ".env").chmod(0o600)
    upgrade_head(settings.database_url)
    ensure_vapid(settings.data_dir)
    env = {"DEEPSEEK_API_KEY": SECRET, "TELEGRAM_BOT_TOKEN": SECRET, "TELEGRAM_ALLOWED_USER_ID": "42"}
    return settings, env


def by_name(checks: list[Check]) -> dict[str, Check]:
    return {c.name: c for c in checks}


def test_everything_ok_and_no_secret_in_output(tmp_path):
    settings, env = ready(tmp_path)
    run = FakeRunner()
    checks = run_checks(settings, env=env, which=which_all, run=run, offset=lambda: 0.4)
    assert [c for c in checks if c.status != OK] == []
    names = by_name(checks)
    assert names["Agent dsh"].detail == "dsh dsh 1.2.3"
    assert names["tailscale serve"].detail == "proxies to 127.0.0.1:8787"
    assert names["Database"].detail == "migrations at 0004"
    text = render(checks)
    assert SECRET not in text and text.endswith(f"{len(checks)} OK, 0 WARN, 0 FIX")
    # every command is a fixed argument list, run without a shell
    assert ["C:\\Tools\\dsh.exe", "--version"] in run.calls
    assert all(isinstance(a, list) for a in run.calls)


def test_problems_get_fix_lines(tmp_path):
    settings = Settings(
        agents={
            "dsh": AgentConfig(
                name="dsh", command="node", args=["--import", "file:///Z:/nope/tsx.mjs", "Z:\\nope\\bin.ts"]
            ),
            "claude": AgentConfig(name="Claude", command="claude-agent-acp", env_keys=["ANTHROPIC_API_KEY"]),
            "goose": AgentConfig(name="Goose", command="goose", untested=True),
        },
        repos={"gone": tmp_path / "missing", "plain": tmp_path},
    )
    on_path = {"node", "tailscale", "claude-agent-acp"}

    def which(name: str) -> str | None:
        return f"/usr/bin/{name}" if name in on_path else None

    run = FakeRunner(serve={}, fail={"claude-agent-acp"})
    checks = by_name(run_checks(settings, env={"TELEGRAM_BOT_TOKEN": "x"}, which=which, run=run,
                                offset=lambda: -42.0))
    assert checks["Agent dsh"].status == FIX and "Z:\\nope\\bin.ts" in checks["Agent dsh"].detail
    assert checks["Agent claude"].status == WARN  # on PATH, but --version failed
    assert checks["Agent claude keys"].status == WARN
    assert "subscription" in checks["Agent claude keys"].fix
    assert checks["Agent goose (untested)"].status == WARN
    assert checks["Repo gone"].status == FIX
    assert checks["Repo plain"].status == FIX and "git not found" in checks["Repo plain"].detail
    assert checks["Coordinator key"].status == FIX
    assert "DEEPSEEK_API_KEY" in checks["Coordinator key"].detail
    assert checks["Telegram"].status == FIX
    assert checks["Telegram"].detail == "not set: TELEGRAM_ALLOWED_USER_ID"
    assert checks["tailscale serve"].status == FIX
    assert checks["tailscale serve"].fix == "tailscale serve --bg 8787"
    assert checks["Clock"].status == FIX and "-42.0 s" in checks["Clock"].detail
    assert checks["Database"].status == WARN
    assert checks["Database"].detail == "not created yet, latest is 0004"
    assert checks["Push key (VAPID)"].status == WARN
    assert checks[".env file"].status == WARN


def test_tailscale_serving_something_else_and_missing(tmp_path):
    other = {"Web": {"h:443": {"Handlers": {"/": {"Proxy": "http://127.0.0.1:3000"}}}}}
    [_, serve] = doctor.check_tailscale(8787, which_all, FakeRunner(serve=other))
    assert serve.status == FIX and serve.detail == "http://127.0.0.1:3000"
    [ts] = doctor.check_tailscale(8787, lambda n: None, FakeRunner())
    assert ts.status == FIX and "winget install Tailscale.Tailscale" in ts.fix
    [_, bad] = doctor.check_tailscale(8787, which_all, lambda argv, t: (0, "not json"))
    assert bad.status == FIX


def test_clock_unreachable_and_python_too_old():
    def offline() -> float:
        raise TimeoutError("no network")

    assert doctor.check_clock(offline).status == WARN
    assert doctor.check_python((3, 11)).status == FIX
    assert doctor.check_python((3, 12)).status == OK
    assert doctor.check_python((3, 13)).status == FIX


def test_check_python_pins_exactly_312(monkeypatch):
    message = "RafiqSham needs Python 3.12 (pyproject pins >=3.12,<3.13)"
    for version, status in [((3, 11), FIX), ((3, 12), OK), ((3, 13), FIX)]:
        monkeypatch.setattr(doctor.sys, "version_info", version)
        check = doctor.check_python()
        assert check.status == status, version
        if status == FIX:
            assert check.detail == message
            assert "3.12" in check.fix
        else:
            assert check.detail == "3.12"


def test_unwritable_data_dir_is_fix(tmp_path, monkeypatch):
    def deny(self, *a, **kw):  # type: ignore[no-untyped-def]
        raise PermissionError("no")

    monkeypatch.setattr(Path, "write_text", deny)
    [c] = doctor.check_data_dir(tmp_path / "d")
    assert c.status == FIX and "PermissionError" in c.detail


def test_run_command_never_uses_a_shell_and_handles_missing_programs(monkeypatch):
    seen = {}
    real = subprocess.run

    def spy(argv, **kw):  # type: ignore[no-untyped-def]
        seen.update(kw)
        return real(argv, **kw)

    monkeypatch.setattr(subprocess, "run", spy)
    code, out = doctor.run_command([sys.executable, "--version"], 30)
    assert code == 0 and out.startswith("Python 3.")
    assert "shell" not in seen and seen["stdin"] is subprocess.DEVNULL
    assert doctor.run_command(["surely-not-a-real-program-xyz"], 5)[0] == -1


def test_sntp_offset_parses_a_server_reply(monkeypatch):
    import socket as socket_mod
    import struct

    class FakeSock:
        def __init__(self, *a):  # type: ignore[no-untyped-def]
            pass

        def __enter__(self):  # type: ignore[no-untyped-def]
            return self

        def __exit__(self, *a):  # type: ignore[no-untyped-def]
            return False

        def settimeout(self, t):  # type: ignore[no-untyped-def]
            pass

        def sendto(self, data, addr):  # type: ignore[no-untyped-def]
            assert addr == ("pool.ntp.org", 123) and data[0] == 0x1B

        def recvfrom(self, n):  # type: ignore[no-untyped-def]
            server = 1_800_000_000.0  # NTP time = unix + 2208988800
            secs = int(server) + 2_208_988_800
            return b"\0" * 40 + struct.pack("!II", secs, 0), None

    times = iter([1_800_000_010.0, 1_800_000_010.2])
    monkeypatch.setattr(socket_mod, "socket", FakeSock)
    monkeypatch.setattr(doctor.time, "time", lambda: next(times))
    assert abs(doctor.sntp_offset() - 10.1) < 1e-6


def test_cli_doctor_exit_codes(monkeypatch):
    from rafiq import cli

    good = [Check("Python", OK, "3.12")]
    monkeypatch.setattr(doctor, "run_checks", lambda settings: good)
    result = CliRunner().invoke(cli.app, ["doctor"])
    assert result.exit_code == 0 and "1 OK, 0 WARN, 0 FIX" in result.output
    monkeypatch.setattr(doctor, "run_checks", lambda settings: [*good, Check("Tailscale", FIX, "x", "do y")])
    result = CliRunner().invoke(cli.app, ["doctor"])
    assert result.exit_code == 1 and "-> do y" in result.output
