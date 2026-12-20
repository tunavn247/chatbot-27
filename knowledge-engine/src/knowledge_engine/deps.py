"""Process-wide dependency container shared by the API and the worker."""

from dataclasses import dataclass

import httpx
from qdrant_client import AsyncQdrantClient
from redis.asyncio import Redis
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession, async_sessionmaker

from knowledge_engine.config import Settings
from knowledge_engine.db import create_engine, create_session_factory
from knowledge_engine.ingestion.metadata_sync import MetadataSyncService
from knowledge_engine.ingestion.pipeline import IngestionService
from knowledge_engine.ingestion.platform_client import PlatformClient
from knowledge_engine.ingestion.reembed import PgAdvisoryLocks, ReembedService, SqlChunkSource
from knowledge_engine.providers.factory import ProviderFactory
from knowledge_engine.retrieval.retriever import HybridRetriever
from knowledge_engine.retrieval.vector_store import VectorStore

# redis-py 8 mặc định socket_timeout=5s — phải lớn hơn XREADGROUP BLOCK của worker (consumer.READ_BLOCK_MS).
REDIS_SOCKET_TIMEOUT_SECONDS = 15.0


@dataclass(slots=True)
class Deps:
    settings: Settings
    engine: AsyncEngine
    sessions: async_sessionmaker[AsyncSession]
    http: httpx.AsyncClient
    qdrant: AsyncQdrantClient
    redis: Redis
    providers: ProviderFactory
    store: VectorStore
    retriever: HybridRetriever
    ingestion: IngestionService
    reembed: ReembedService
    metadata: MetadataSyncService

    async def aclose(self) -> None:
        await self.http.aclose()
        await self.qdrant.close()
        await self.redis.aclose()
        await self.engine.dispose()


def build_deps(settings: Settings) -> Deps:
    engine = create_engine(settings.database_url)
    sessions = create_session_factory(engine)
    http = httpx.AsyncClient(
        timeout=httpx.Timeout(settings.provider_timeout_seconds, connect=10.0),
        limits=httpx.Limits(max_connections=100, max_keepalive_connections=20),
        follow_redirects=False,
    )
    qdrant = AsyncQdrantClient(url=settings.qdrant_url, api_key=settings.qdrant_api_key or None, timeout=30)
    redis = Redis.from_url(settings.redis_url, decode_responses=True, socket_timeout=REDIS_SOCKET_TIMEOUT_SECONDS)
    providers = ProviderFactory(http, settings)
    store = VectorStore(qdrant)
    retriever = HybridRetriever(store, sessions, providers, settings)
    platform = PlatformClient(settings.platform_base_url, settings.service_token, http)
    ingestion = IngestionService(platform, sessions, store, providers, settings)
    locks = PgAdvisoryLocks(engine, settings.reembed_lock_wait_seconds)
    reembed = ReembedService(platform, SqlChunkSource(sessions), store, providers, locks, settings)
    # CF-24: cùng khoá theo kho với nhúng lại ⇒ đồng bộ metadata không chen vào giữa một lần nhúng lại.
    metadata = MetadataSyncService(platform, sessions, store, locks)
    return Deps(
        settings, engine, sessions, http, qdrant, redis, providers, store, retriever, ingestion, reembed, metadata
    )
