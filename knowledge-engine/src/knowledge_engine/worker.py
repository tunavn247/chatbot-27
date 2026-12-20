"""Ingestion worker entrypoint (ingest + nhúng lại kho CF-23): `python -m knowledge_engine.worker`."""

import asyncio
import contextlib
import signal

from knowledge_engine.config import get_settings
from knowledge_engine.deps import build_deps
from knowledge_engine.ingestion.consumer import IngestionConsumer
from knowledge_engine.logging import configure_logging
from knowledge_engine.telemetry import configure_tracing


async def main() -> None:
    settings = get_settings()
    configure_logging(settings.log_level, settings.log_json)
    configure_tracing("knowledge-engine-worker")
    deps = build_deps(settings)
    consumer = IngestionConsumer(deps.redis, deps.ingestion, settings, deps.reembed, deps.metadata)

    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        # Windows không hỗ trợ add_signal_handler → Ctrl+C sẽ raise KeyboardInterrupt.
        with contextlib.suppress(NotImplementedError):
            loop.add_signal_handler(sig, consumer.stop)
    try:
        await consumer.run()
    finally:
        await deps.aclose()


if __name__ == "__main__":
    with contextlib.suppress(KeyboardInterrupt):
        asyncio.run(main())
