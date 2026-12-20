from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from fastapi import FastAPI

from knowledge_engine.api import health, internal
from knowledge_engine.config import Settings, get_settings
from knowledge_engine.deps import build_deps
from knowledge_engine.logging import configure_logging, get_logger
from knowledge_engine.telemetry import configure_tracing, instrument_app


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or get_settings()
    configure_logging(settings.log_level, settings.log_json)
    configure_tracing("knowledge-engine-api")
    log = get_logger("knowledge_engine")

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        app.state.deps = build_deps(settings)
        log.info("api.started", qdrant=settings.qdrant_url, platform=settings.platform_base_url)
        try:
            yield
        finally:
            await app.state.deps.aclose()

    app = FastAPI(
        title="Tuna knowledge-engine",
        version="0.1.0",
        description="RAG engine — internal API for platform-api (X-Service-Token).",
        lifespan=lifespan,
    )
    app.include_router(health.router)
    app.include_router(internal.router)
    instrument_app(app)
    return app


app = create_app()
