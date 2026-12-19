"""FastAPI application factory."""

from __future__ import annotations

from fastapi import FastAPI

from rafiq import __version__
from rafiq.config import Settings, get_settings
from rafiq.identity import load_or_create_server_id


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or get_settings()
    server_id = load_or_create_server_id(settings.data_dir)

    app = FastAPI(title="Rafiq", version=__version__)
    app.state.settings = settings
    app.state.server_id = server_id

    @app.get("/v1/health")
    async def health() -> dict[str, str]:
        return {
            "status": "ok",
            "version": __version__,
            "server_id": server_id,
            "server_name": settings.server_name,
        }

    return app
