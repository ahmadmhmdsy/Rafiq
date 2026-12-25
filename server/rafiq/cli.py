"""`rafiqsham` command line. `rafiq`, its first name, still works."""

from __future__ import annotations

import asyncio
import io
import os
import shutil
import sys
from collections.abc import Awaitable, Callable
from pathlib import Path

import structlog
import typer

from rafiq import __version__

log = structlog.get_logger("rafiq.cli")

app = typer.Typer(no_args_is_help=True, add_completion=False)
devices_app = typer.Typer(no_args_is_help=True, help="List or revoke paired devices.")
app.add_typer(devices_app, name="devices")
worktree_app = typer.Typer(no_args_is_help=True, help="Manage task worktrees.")
app.add_typer(worktree_app, name="worktree")

REPO_OPTION = typer.Option([], "--repo", help="A Git folder agents may work in. Repeat for more.")
LOOPBACK = {"127.0.0.1", "localhost", "::1"}


def _use_proactor() -> None:
    if sys.platform == "win32":
        # ACP agents are subprocesses: they need the Proactor loop on Windows.
        asyncio.set_event_loop_policy(asyncio.WindowsProactorEventLoopPolicy())


def _with_db[T](fn: Callable[..., Awaitable[T]]) -> T:
    """Migrate, open the database, run fn(db, settings), close."""
    from rafiq.config import get_settings
    from rafiq.db import Database
    from rafiq.db.migrate import upgrade_head

    _use_proactor()
    settings = get_settings()
    upgrade_head(settings.database_url)

    async def run() -> T:
        db = Database(settings.database_url)
        try:
            return await fn(db, settings)
        finally:
            await db.dispose()

    return asyncio.run(run())


def _utf8_stdout() -> None:
    for stream in (sys.stdout, sys.stderr):
        if isinstance(stream, io.TextIOWrapper) and (stream.encoding or "").lower() != "utf-8":
            stream.reconfigure(encoding="utf-8", errors="replace")


@app.callback()
def main() -> None:
    """RafiqSham: self-hosted agent coordinator."""


@app.command()
def serve(
    allow_lan: bool = typer.Option(False, "--allow-lan", help="Allow binding to a non-loopback address."),
) -> None:
    """Start the API server on bind_host:port (default 127.0.0.1:8787)."""
    import uvicorn

    from rafiq.app import create_app
    from rafiq.config import get_settings
    from rafiq.logging_setup import configure_logging

    settings = get_settings()
    if settings.bind_host not in LOOPBACK:
        if not allow_lan:
            typer.echo(
                f"Refusing to bind {settings.bind_host}: RafiqSham listens on 127.0.0.1 only. "
                "Use `tailscale serve` to reach it from the phone, or pass --allow-lan.",
                err=True,
            )
            raise typer.Exit(2)
        typer.echo(
            f"WARNING: binding {settings.bind_host}. Traffic on this port is NOT encrypted; "
            "anyone on the network can see device tokens.",
            err=True,
        )
    log_dir = settings.data_dir / "logs"
    configure_logging(settings.log_level, log_dir)
    log.info(
        "server_starting",
        version=__version__,
        bind_host=settings.bind_host,
        port=settings.port,
        data_dir=str(settings.data_dir),
        log_file=str(log_dir / "server.log"),
    )
    from rafiq.secrets import load_env_file

    loaded = load_env_file(settings.data_dir / ".env")  # secrets: names counted, values never shown
    if loaded:
        typer.echo(f"Loaded {loaded} setting(s) from {settings.data_dir / '.env'}")
    _use_proactor()
    uvicorn.run(
        create_app(settings),
        host=settings.bind_host,
        port=settings.port,
        loop="asyncio",
        log_config=None,
    )


@app.command()
def setup(
    repo: list[Path] = REPO_OPTION,
    autostart: bool = typer.Option(
        False, "--autostart", help="Also start RafiqSham when you log in (Windows)."),
) -> None:
    """Write a first config.yaml from what is installed here. Never overwrites files or touches .env."""
    from rafiq import setup as steps
    from rafiq.config import config_file, get_settings
    from rafiq.doctor import run_command

    _utf8_stdout()
    if autostart and sys.platform != "win32":
        typer.echo("--autostart works on Windows only. Nothing was changed.", err=True)
        raise typer.Exit(2)
    target = config_file()
    if target.exists():
        typer.echo(f"Kept your config: {target}")
        if repo:
            typer.echo("  --repo was not used. Add folders under `repos:` in that file.")
    else:
        try:
            agents = steps.find_agents(shutil.which)
            if not agents:
                raise steps.SetupError(steps.NO_AGENT)
            if not repo:
                raise steps.SetupError(steps.NO_REPO)
            repos = steps.named_repos(repo, shutil.which, run_command)
        except steps.SetupError as e:
            typer.echo(f"{e}\nNothing was changed.", err=True)
            raise typer.Exit(1) from None
        url = steps.tailscale_url(shutil.which, run_command)
        if not steps.create_file(target, steps.render_config(agents, repos, url)):
            typer.echo(f"{target} appeared meanwhile and was kept.", err=True)
            raise typer.Exit(1)
        typer.echo(f"Created {target}")
        typer.echo(f"  Agents: {', '.join(a.name for a in agents.values())}")
        typer.echo(f"  Projects: {', '.join(repos)}")
        typer.echo(f"  Phone address: {url or 'not set (Tailscale is not ready)'}")
    if autostart:
        serve_ps1 = Path(__file__).resolve().parents[1] / "scripts" / "serve.ps1"
        link = steps.startup_folder(os.environ["APPDATA"]) / steps.AUTOSTART_NAME
        script = steps.autostart_script(serve_ps1, os.environ.get("RAFIQ_DATA_DIR"))
        if steps.create_file(link, script):
            typer.echo(f"RafiqSham starts when you log in. To undo, delete {link}")
        else:
            typer.echo(f"Kept the existing login start file: {link}")
    port = get_settings().port
    typer.echo(
        "\nNext:\n"
        f"  1. Put your API keys in {target.parent / '.env'} yourself (names are in docs/SETUP.md)\n"
        f"  2. tailscale serve --bg {port}\n"
        "  3. uv run rafiqsham doctor\n"
        "  4. uv run rafiqsham serve, then uv run rafiqsham pair in a second terminal"
    )


@app.command()
def doctor() -> None:
    """Check this PC is ready: Python, data folder, database, agents, repos, keys (names only),
    Tailscale serve, push key and clock. Exits 1 if anything needs fixing."""
    from rafiq.config import get_settings
    from rafiq.doctor import FIX, render, run_checks
    from rafiq.secrets import load_env_file

    _utf8_stdout()
    settings = get_settings()
    load_env_file(settings.data_dir / ".env")  # so key checks match `rafiqsham serve`; values never printed
    checks = run_checks(settings)
    typer.echo(render(checks))
    if any(c.status == FIX for c in checks):
        raise typer.Exit(1)


@app.command()
def brief(
    now: bool = typer.Option(False, "--now", help="Post the morning list now."),
) -> None:
    """Post the morning list (pending approvals, blocked, done, yesterday's cost) to the chat now.

    The list is stored as a chat message and pushed to the paired phones (and Telegram, if set).
    A running `rafiqsham serve` shows it in the app on the next stream sync.
    """
    from rafiq.config import get_settings
    from rafiq.events import EventBus, EventLog
    from rafiq.schedule import BriefService
    from rafiq.secrets import load_env_file

    if not now:
        typer.echo("Pass --now to post the morning list immediately. It is also posted daily at brief_time.",
                   err=True)
        raise typer.Exit(2)
    _utf8_stdout()
    load_env_file(get_settings().data_dir / ".env")

    async def run(db, settings):  # type: ignore[no-untyped-def]
        events = EventLog(db, EventBus())
        message, event = await BriefService(db, events, settings.timezone).post()
        await _notify_once(db, events, settings, event)
        return message

    message = _with_db(run)
    typer.echo(message.text)


async def _notify_once(db, events, settings, event) -> None:  # type: ignore[no-untyped-def]
    """Send one event to the configured notifiers from a CLI process (no hub, no Telegram polling)."""
    import asyncio

    from rafiq.notify import telegram
    from rafiq.notify.vapid import ensure_vapid
    from rafiq.notify.webpush import NtfyNotifier

    keys = await asyncio.to_thread(ensure_vapid, settings.data_dir)
    notifiers: list = [NtfyNotifier(db, events, lambda: keys, settings.push_contact)]
    tg = telegram.from_env(approvals=None)
    if tg is not None:
        notifiers.append(tg)
    for n in notifiers:
        try:
            await n.notify(event)
        except Exception as exc:  # noqa: BLE001
            typer.echo(f"Could not send to {n.name}: {type(exc).__name__}", err=True)
    if tg is not None:
        await tg.shutdown()


@app.command()
def pair(
    url: str = typer.Option(None, "--url", help="Base URL the phone uses to reach this server."),
) -> None:
    """Create a one-time pairing code (10 minutes) and show it as a QR code and a rafiq:// link."""
    import qrcode

    from rafiq.auth.pairing import EMULATOR_URL, PairingService
    from rafiq.identity import load_or_create_server_id

    _utf8_stdout()

    async def issue(db, settings):  # type: ignore[no-untyped-def]
        base = url or settings.public_url
        if not base:
            typer.echo(
                f"WARNING: no --url and no public_url in config; using {EMULATOR_URL}. "
                "This only works from the Android emulator on this PC.",
                err=True,
            )
            base = EMULATOR_URL
        service = PairingService(db, load_or_create_server_id(settings.data_dir), settings.server_name)
        return await service.issue_code(base)

    issued = _with_db(issue)
    qr = qrcode.QRCode(border=2)
    qr.add_data(issued.link)
    qr.make(fit=True)
    qr.print_ascii(out=sys.stdout, invert=True)
    typer.echo(issued.link)
    typer.echo(f"Single use, expires {issued.expires_at} (UTC).")


@devices_app.command("list")
def devices_list() -> None:
    """List active (not revoked) devices."""
    from rafiq.db import DeviceRepo

    async def run(db, _settings):  # type: ignore[no-untyped-def]
        async with db.session() as s:
            return await DeviceRepo(s).list_active()

    found = _with_db(run)
    if not found:
        typer.echo("No paired devices.")
    for d in found:
        seen = d.last_seen_at or "-"
        typer.echo(f"{d.id}  {d.name}  {d.platform}  paired {d.created_at}  last seen {seen}")


@devices_app.command("revoke")
def devices_revoke(device_id: str) -> None:
    """Revoke a device: its token stops working at once."""
    from rafiq.db import DeviceRepo

    async def run(db, _settings):  # type: ignore[no-untyped-def]
        async with db.session() as s:
            return await DeviceRepo(s).revoke(device_id)

    if not _with_db(run):
        typer.echo(f"No active device {device_id}.", err=True)
        raise typer.Exit(1)
    typer.echo(f"Revoked {device_id}.")


@worktree_app.command("prune")
def worktree_prune(
    done: bool = typer.Option(False, "--done", help="Remove worktrees of tasks that are done or cancelled."),
    yes: bool = typer.Option(False, "--yes", help="Do not ask for confirmation."),
) -> None:
    """Remove worktrees of finished tasks. Their rafiq/<task> branches are kept."""
    from pathlib import Path

    from rafiq.agents import GitError, WorktreeManager
    from rafiq.contracts.models import TaskState
    from rafiq.db import TaskRepo

    if not done:
        typer.echo("Nothing to do: pass --done to remove worktrees of done or cancelled tasks.", err=True)
        raise typer.Exit(2)

    async def finished(db, _settings):  # type: ignore[no-untyped-def]
        found = []
        async with db.session() as s:
            repo = TaskRepo(s)
            for state in (TaskState.DONE, TaskState.CANCELLED):
                for t in await repo.list(state, limit=10_000):
                    rt = await repo.runtime(t.id)
                    if rt and rt.worktree_path and rt.repo and Path(rt.worktree_path).is_dir():
                        found.append(rt)
        return found

    found = _with_db(finished)
    if not found:
        typer.echo("No worktrees of done or cancelled tasks.")
        return
    for rt in found:
        typer.echo(f"{rt.id}  {rt.repo}  {rt.worktree_path}")
    if not yes and not typer.confirm(f"Remove these {len(found)} worktrees?", default=False):
        typer.echo("Nothing removed.")
        raise typer.Exit(1)

    async def remove(db, settings):  # type: ignore[no-untyped-def]
        manager, failed = WorktreeManager(settings), 0
        for rt in found:
            try:
                await manager.remove(rt.repo, Path(rt.worktree_path))
            except (GitError, Exception) as exc:  # noqa: BLE001
                failed += 1
                typer.echo(f"Could not remove {rt.worktree_path}: {exc}", err=True)
                continue
            async with db.session() as s:
                await TaskRepo(s).update(rt.id, worktree_path=None)
            typer.echo(f"Removed {rt.worktree_path}")
        return failed

    if _with_db(remove):
        raise typer.Exit(1)


if __name__ == "__main__":
    app()
