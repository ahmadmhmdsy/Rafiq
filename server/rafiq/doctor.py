"""`rafiqsham doctor`: check this PC is ready to run RafiqSham. Prints OK / WARN / FIX and a fix for each.

Secrets: only variable *names* are checked and printed, never values. Commands run here are fixed
argument lists without a shell (`<agent> --version`, `git`, `tailscale serve status --json`), and only
when you run `rafiqsham doctor` yourself; the coordinator never runs commands.
"""

from __future__ import annotations

import json
import os
import shutil
import socket
import struct
import subprocess
import sys
import time
import uuid
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from pathlib import Path

from rafiq.config import AgentConfig, Settings

OK, WARN, FIX = "OK", "WARN", "FIX"
NTP_HOST = "pool.ntp.org"
MAX_DRIFT_S = 5.0  # pairing codes and push timestamps tolerate a few seconds
TELEGRAM_KEYS = ("TELEGRAM_BOT_TOKEN", "TELEGRAM_ALLOWED_USER_ID")

Runner = Callable[[list[str], float], tuple[int, str]]


@dataclass(frozen=True)
class Check:
    name: str
    status: str
    detail: str
    fix: str = ""


def run_command(argv: list[str], timeout: float) -> tuple[int, str]:
    """Run a fixed argument list (no shell), stdin closed. Returns (exit code, first output line)."""
    try:
        p = subprocess.run(argv, stdin=subprocess.DEVNULL, capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=timeout)
    except subprocess.TimeoutExpired:
        return -1, "timed out"
    except OSError as e:
        return -1, type(e).__name__
    return p.returncode, (p.stdout or p.stderr).strip()


def sntp_offset(host: str = NTP_HOST, timeout: float = 3.0) -> float:
    """Seconds this clock is ahead (+) or behind (-) an NTP server (one SNTP v3 query)."""
    packet = b"\x1b" + 47 * b"\0"
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.settimeout(timeout)
        sent = time.time()
        sock.sendto(packet, (host, 123))
        data, _ = sock.recvfrom(48)
        received = time.time()
    secs, frac = struct.unpack("!II", data[40:48])
    server = secs - 2_208_988_800 + frac / 2**32
    return (sent + received) / 2 - server


# ---------------------------------------------------------------- checks


def check_python(version: tuple[int, int] | None = None) -> Check:
    if version is None:
        version = (sys.version_info[0], sys.version_info[1])
    shown = f"{version[0]}.{version[1]}"
    if version[:2] == (3, 12):
        return Check("Python", OK, shown)
    return Check(
        "Python", FIX, "RafiqSham needs Python 3.12 (pyproject pins >=3.12,<3.13)",
        f"Install Python 3.12 ({shown} found): uv python install 3.12 && uv sync",
    )


def check_data_dir(data_dir: Path) -> list[Check]:
    out: list[Check] = []
    try:
        data_dir.mkdir(parents=True, exist_ok=True)
        probe = data_dir / f".doctor-{uuid.uuid4().hex}"
        probe.write_text("x", encoding="utf-8")
        probe.unlink()
        out.append(Check("Data folder", OK, str(data_dir)))
    except OSError as e:
        out.append(Check("Data folder", FIX, f"{data_dir} is not writable ({type(e).__name__})",
                         f"Give your user write access to {data_dir}, or set RAFIQ_DATA_DIR"))
        return out
    env = data_dir / ".env"
    if not env.exists():
        out.append(Check(".env file", WARN, f"{env} not found",
                         f"Create {env} and put your keys in it yourself (see docs/SETUP.md)"))
    elif os.name != "nt" and env.stat().st_mode & 0o077:
        out.append(Check(".env file", FIX, "readable by other users", f"chmod 600 {env}"))
    else:
        out.append(Check(".env file", OK, "present (contents not shown)"))
    return out


def check_database(database_url: str) -> Check:
    from alembic.script import ScriptDirectory
    from sqlalchemy import create_engine, inspect, text

    from rafiq.db.migrate import alembic_config

    head = ScriptDirectory.from_config(alembic_config()).get_current_head()
    sync_url = database_url.replace("+aiosqlite", "")
    try:
        engine = create_engine(sync_url)
        try:
            with engine.connect() as conn:
                current = None
                if inspect(conn).has_table("alembic_version"):
                    current = conn.execute(text("SELECT version_num FROM alembic_version")).scalar()
        finally:
            engine.dispose()
    except Exception as e:  # noqa: BLE001 - reported, not raised
        return Check("Database", FIX, f"cannot open ({type(e).__name__})",
                     "Check data_dir / RAFIQ_DATABASE_URL")
    if current == head:
        return Check("Database", OK, f"migrations at {head}")
    shown = f"at {current}" if current else "not created yet"
    return Check("Database", WARN, f"{shown}, latest is {head}",
                 "Nothing to do: `rafiqsham serve` migrates on start")


def _path_args(args: list[str]) -> list[Path]:
    """Arguments that name local files (D:\\x\\bin.ts, file:///D:/x.mjs, ./x), to check they exist."""
    out = []
    for a in args:
        if a.startswith("-"):
            continue
        if a.startswith("file:///"):
            out.append(Path(a[len("file:///"):]))
        elif (len(a) > 2 and a[1] == ":" and a[2] in "\\/") or a.startswith(("/", "./", ".\\")):
            out.append(Path(a))
    return out


def check_agent(
    key: str, agent: AgentConfig, env: Mapping[str, str], which: Callable[[str], str | None], run: Runner
) -> list[Check]:
    label = f"Agent {key}" + (" (untested)" if agent.untested else "")
    exe = which(agent.command)
    if exe is None:
        return [Check(label, WARN if agent.untested else FIX, f"`{agent.command}` not found on PATH",
                      f"Install it or set agents.{key}.command to its full path in config.yaml")]
    missing_files = [str(p) for p in _path_args(agent.args) if not p.exists()]
    if missing_files:
        return [Check(label, FIX, "missing: " + ", ".join(missing_files),
                      f"Fix agents.{key}.args in config.yaml")]
    code, first = run([exe, "--version"], 15)
    version = f"{agent.command} {first.splitlines()[0][:60]}" if first else ""
    out = [Check(label, OK if code == 0 else WARN,
                 version if code == 0 else f"`{agent.command} --version` gave no version ({version or code})",
                 "" if code == 0 else f"Run `{agent.command} --version` yourself to see why")]
    missing = [k for k in agent.env_keys if not env.get(k)]
    if missing:
        hint = "Add them to ~/.rafiq/.env yourself if this agent needs them"
        if "ANTHROPIC_API_KEY" in missing:
            hint += " (ANTHROPIC_API_KEY is not needed with a Claude subscription login)"
        out.append(Check(f"Agent {key} keys", WARN, "not set: " + ", ".join(missing), hint))
    return out


def check_repo(name: str, path: Path, which: Callable[[str], str | None], run: Runner) -> Check:
    label = f"Repo {name}"
    if not path.is_dir():
        return Check(label, FIX, f"{path} does not exist", f"Fix repos.{name} in config.yaml")
    git = which("git")
    if git is None:
        return Check(label, FIX, "git not found on PATH", "Install Git for Windows: winget install Git.Git")
    code, out = run([git, "-C", str(path), "rev-parse", "--is-inside-work-tree"], 15)
    if code == 0 and out == "true":
        return Check(label, OK, str(path))
    return Check(label, FIX, f"{path} is not a git repository", f'git -C "{path}" init')


def check_coordinator_key(model: str, env: Mapping[str, str]) -> Check:
    try:
        import litellm

        missing = [k for k in litellm.validate_environment(model).get("missing_keys", []) if not env.get(k)]
    except Exception as e:  # noqa: BLE001
        return Check("Coordinator key", WARN, f"cannot check {model} ({type(e).__name__})")
    if missing:
        return Check("Coordinator key", FIX, f"{model} needs " + ", ".join(missing),
                     "Add it to ~/.rafiq/.env yourself")
    return Check("Coordinator key", OK, f"{model}: key set")


def check_telegram(env: Mapping[str, str]) -> Check:
    have = [k for k in TELEGRAM_KEYS if env.get(k)]
    if len(have) == len(TELEGRAM_KEYS):
        return Check("Telegram", OK, "bot token and user id set")
    if not have:
        return Check("Telegram", WARN, "not set up (optional)",
                     "Create a bot with @BotFather, then add TELEGRAM_BOT_TOKEN and "
                     "TELEGRAM_ALLOWED_USER_ID to ~/.rafiq/.env yourself")
    missing = sorted(set(TELEGRAM_KEYS) - set(have))
    return Check("Telegram", FIX, "not set: " + ", ".join(missing), "Add it to ~/.rafiq/.env yourself")


def check_tailscale(port: int, which: Callable[[str], str | None], run: Runner) -> list[Check]:
    exe = which("tailscale")
    if exe is None:
        return [Check("Tailscale", FIX, "not installed", "winget install Tailscale.Tailscale, then sign in")]
    code, version = run([exe, "version"], 15)
    out = [Check("Tailscale", OK if code == 0 else WARN, (version.splitlines() or ["?"])[0])]
    code, raw = run([exe, "serve", "status", "--json"], 15)
    targets = {f"127.0.0.1:{port}", f"localhost:{port}"}
    proxies: list[str] = []
    try:
        for host in (json.loads(raw or "{}").get("Web") or {}).values():
            for handler in (host.get("Handlers") or {}).values():
                if handler.get("Proxy"):
                    proxies.append(handler["Proxy"])
    except (json.JSONDecodeError, AttributeError):
        code = -1
    if code == 0 and any(any(t in p for t in targets) for p in proxies):
        out.append(Check("tailscale serve", OK, f"proxies to 127.0.0.1:{port}"))
    else:
        shown = ", ".join(proxies) if proxies else "nothing served"
        out.append(Check("tailscale serve", FIX, shown, f"tailscale serve --bg {port}"))
    return out


def check_vapid(data_dir: Path) -> Check:
    from rafiq.notify.vapid import FILE_NAME

    if (data_dir / FILE_NAME).exists():
        return Check("Push key (VAPID)", OK, "present")
    return Check("Push key (VAPID)", WARN, "not created yet",
                 "Nothing to do: `rafiqsham serve` creates it on start")


def check_clock(offset: Callable[[], float]) -> Check:
    try:
        drift = offset()
    except OSError as e:
        return Check("Clock", WARN, f"could not reach {NTP_HOST} ({type(e).__name__})")
    shown = f"{drift:+.1f} s vs {NTP_HOST}"
    if abs(drift) <= MAX_DRIFT_S:
        return Check("Clock", OK, shown)
    return Check("Clock", FIX, shown, "Settings > Time & language > Date & time > Sync now")


def run_checks(
    settings: Settings,
    *,
    env: Mapping[str, str] | None = None,
    which: Callable[[str], str | None] = shutil.which,
    run: Runner = run_command,
    offset: Callable[[], float] = sntp_offset,
) -> list[Check]:
    env = os.environ if env is None else env
    checks = [check_python(), *check_data_dir(settings.data_dir), check_database(settings.database_url)]
    if not settings.agents:
        checks.append(Check("Agents", FIX, "none configured",
                            "Copy config.example.yaml to ~/.rafiq/config.yaml"))
    for key, agent in settings.agents.items():
        checks += check_agent(key, agent, env, which, run)
    if not settings.repos:
        checks.append(Check("Repos", WARN, "none configured", "Add repos: to ~/.rafiq/config.yaml"))
    for name, path in settings.repos.items():
        checks.append(check_repo(name, Path(path), which, run))
    checks += [check_coordinator_key(settings.coordinator_model, env), check_telegram(env)]
    checks += check_tailscale(settings.port, which, run)
    checks += [check_vapid(settings.data_dir), check_clock(offset)]
    return checks


def render(checks: list[Check]) -> str:
    w_name = max(len(c.name) for c in checks)
    w_status = 4
    lines = []
    for c in checks:
        lines.append(f"{c.status:<{w_status}}  {c.name:<{w_name}}  {c.detail}")
        if c.fix and c.status != OK:
            lines.append(f"{'':<{w_status}}  {'':<{w_name}}  -> {c.fix}")
    fixes = sum(c.status == FIX for c in checks)
    warns = sum(c.status == WARN for c in checks)
    lines.append("")
    lines.append(f"{len(checks) - fixes - warns} OK, {warns} WARN, {fixes} FIX")
    return "\n".join(lines)
