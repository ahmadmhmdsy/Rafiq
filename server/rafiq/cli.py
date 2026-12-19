"""`rafiq` command line."""

from __future__ import annotations

import asyncio
import sys

import typer

app = typer.Typer(no_args_is_help=True, add_completion=False)


@app.callback()
def main() -> None:
    """Rafiq: self-hosted agent coordinator."""


@app.command()
def serve() -> None:
    """Start the API server on bind_host:port (default 127.0.0.1:8787)."""
    import uvicorn

    from rafiq.app import create_app
    from rafiq.config import get_settings

    if sys.platform == "win32":
        # ACP agents are subprocesses: they need the Proactor loop on Windows.
        asyncio.set_event_loop_policy(asyncio.WindowsProactorEventLoopPolicy())

    settings = get_settings()
    uvicorn.run(create_app(settings), host=settings.bind_host, port=settings.port, loop="asyncio")


if __name__ == "__main__":
    app()
