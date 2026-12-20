"""CF-23: nhúng lại kho sang không gian embedding mới (ReembedService), job purge, consumer và client platform.

Toàn bộ offline: Qdrant/Postgres/platform/provider đều là test double.
"""

import asyncio
import json
import uuid
from collections import defaultdict
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Any
from uuid import UUID

import httpx
import pytest
import respx

from knowledge_engine.config import Settings
from knowledge_engine.ingestion.consumer import IngestionConsumer
from knowledge_engine.ingestion.pipeline import IngestionService
from knowledge_engine.ingestion.platform_client import (
    KnowledgeBaseBusyError,
    KnowledgeBaseGoneError,
    PlatformClient,
    ReembedStaleError,
)
from knowledge_engine.ingestion.reembed import ReembedService, SqlChunkSource, StoredChunk, lock_key
from knowledge_engine.providers.base import ProviderError
from knowledge_engine.providers.mock import HashEmbedding
from knowledge_engine.retrieval.vector_store import PointInput, collection_name
from knowledge_engine.schemas import (
    EmbeddingSpec,
    EmbeddingState,
    IngestionStatusUpdate,
    ProviderSpec,
    ProviderType,
    ReembedCompletion,
    ReembedFailure,
    ReembedProgress,
    ReembedSpec,
)

WS = uuid.UUID("00000000-0000-7000-8000-000000000001")
KB = uuid.UUID("00000000-0000-7000-8000-0000000000aa")
OTHER_KB = uuid.UUID("00000000-0000-7000-8000-0000000000bb")
SOURCE = collection_name("mock-embedding", 8)
TARGET = collection_name("mock-embedding-v2", 16)


def embedding(model: str, dims: int) -> EmbeddingSpec:
    return EmbeddingSpec(provider=ProviderSpec(type=ProviderType.MOCK), model=model, dimensions=dims)


def make_spec(
    reembed_id: UUID | None = None, *, target_model: str = "mock-embedding-v2", target_dims: int = 16
) -> ReembedSpec:
    return ReembedSpec(
        reembed_id=reembed_id or uuid.uuid4(),
        knowledge_base_id=KB,
        workspace_id=WS,
        source=embedding("mock-embedding", 8),
        target=embedding(target_model, target_dims),
    )


# --- test doubles ----------------------------------------------------------------------------------------------------


class FakePlatform:
    def __init__(self, spec: ReembedSpec | None = None) -> None:
        self.spec = spec or make_spec()
        self.spec_error: Exception | None = None
        self.progress: list[tuple[int, int]] = []
        self.completed: list[ReembedCompletion] = []
        self.failures: list[str] = []
        self.stale_after_progress: int | None = None  # huỷ sau n lần báo tiến độ
        self.state: EmbeddingState | None = EmbeddingState(
            knowledge_base_id=KB, workspace_id=WS, model="mock-embedding", dimensions=8
        )
        self.progress_gate: asyncio.Event | None = None

    async def get_reembed_spec(self, knowledge_base_id: UUID, reembed_id: UUID) -> ReembedSpec:
        if self.spec_error:
            raise self.spec_error
        return self.spec.model_copy(update={"reembed_id": reembed_id})

    async def report_reembed_progress(self, knowledge_base_id: UUID, reembed_id: UUID, p: ReembedProgress) -> None:
        if self.progress_gate is not None:
            await self.progress_gate.wait()
        if self.stale_after_progress is not None and len(self.progress) >= self.stale_after_progress:
            raise ReembedStaleError(str(knowledge_base_id))
        self.progress.append((p.done, p.total))

    async def complete_reembed(self, knowledge_base_id: UUID, reembed_id: UUID, result: ReembedCompletion) -> None:
        self.completed.append(result)
        # platform hoán đổi trong transaction
        self.state = EmbeddingState(
            knowledge_base_id=KB,
            workspace_id=WS,
            model=self.spec.target.model,
            dimensions=self.spec.target.dimensions,
        )

    async def fail_reembed(self, knowledge_base_id: UUID, reembed_id: UUID, failure: ReembedFailure) -> None:
        self.failures.append(failure.error)

    async def get_embedding_state(self, knowledge_base_id: UUID) -> EmbeddingState | None:
        return self.state


class FakeChunks:
    """Bảng `chunks` đã lọc sẵn (SqlChunkSource bỏ `blocked` — kiểm riêng bằng câu SQL)."""

    def __init__(self, docs: dict[UUID, list[StoredChunk]]) -> None:
        self.docs = docs
        self.collections: list[str] = []

    async def list_documents(self, workspace_id: UUID, knowledge_base_id: UUID) -> list[UUID]:
        assert (workspace_id, knowledge_base_id) == (WS, KB)
        return list(self.docs)

    async def load_chunks(self, workspace_id: UUID, knowledge_base_id: UUID, document_id: UUID) -> list[StoredChunk]:
        assert (workspace_id, knowledge_base_id) == (WS, KB)
        return self.docs[document_id]

    async def set_collection(self, workspace_id: UUID, knowledge_base_id: UUID, collection: str) -> int:
        self.collections.append(collection)
        return len(self.docs)


class FakeStore:
    def __init__(self) -> None:
        self.collections: dict[str, dict[UUID, PointInput]] = defaultdict(dict)
        self.created: dict[str, int] = {}
        self.batches: list[tuple[str, int]] = []
        self.deleted: list[tuple[str, UUID]] = []

    async def ensure_collection(self, name: str, dimensions: int) -> None:
        self.created.setdefault(name, dimensions)
        self.collections.setdefault(name, {})

    async def upsert(self, name: str, points: list[PointInput]) -> None:
        self.batches.append((name, len(points)))
        for p in points:
            self.collections[name][p.id] = p

    async def delete_knowledge_base(self, name: str, workspace_id: UUID, knowledge_base_id: UUID) -> None:
        self.deleted.append((name, knowledge_base_id))
        points = self.collections.get(name, {})
        for pid in [
            pid
            for pid, p in points.items()
            if (p.workspace_id, p.knowledge_base_id) == (workspace_id, knowledge_base_id)
        ]:
            del points[pid]

    def kb_points(self, name: str, kb: UUID = KB) -> dict[UUID, PointInput]:
        return {pid: p for pid, p in self.collections.get(name, {}).items() if p.knowledge_base_id == kb}


class RecordingEmbedding(HashEmbedding):
    def __init__(self, dimensions: int, fail: bool = False) -> None:
        super().__init__(dimensions)
        self.calls: list[list[str]] = []
        self.fail = fail

    async def embed(self, texts: list[str]) -> list[list[float]]:
        if self.fail:
            raise ProviderError("provider_auth", "Sai API key")
        self.calls.append(list(texts))
        return await super().embed(texts)


class FakeProviders:
    def __init__(self, fail: bool = False) -> None:
        self.fail = fail
        self.models: list[RecordingEmbedding] = []

    def embedding(self, spec: EmbeddingSpec) -> RecordingEmbedding:
        model = RecordingEmbedding(spec.dimensions, self.fail)
        self.models.append(model)
        return model

    @property
    def texts(self) -> list[str]:
        return [t for m in self.models for call in m.calls for t in call]


class MemoryLocks:
    def __init__(self) -> None:
        self._locks: dict[UUID, asyncio.Lock] = defaultdict(asyncio.Lock)
        self.events: list[str] = []

    @asynccontextmanager
    async def hold(self, knowledge_base_id: UUID) -> AsyncIterator[None]:
        async with self._locks[knowledge_base_id]:
            self.events.append("acquire")
            try:
                yield
            finally:
                self.events.append("release")


def chunk(doc: UUID, ordinal: int) -> StoredChunk:
    return StoredChunk(
        id=uuid.uuid7(), document_id=doc, ordinal=ordinal, text=f"Tài liệu: d › H{ordinal}\n\nNội dung {ordinal}"
    )


def point(pid: UUID, kb: UUID = KB, ws: UUID = WS) -> PointInput:
    return PointInput(pid, [0.0], [], [], ws, kb, uuid.uuid4(), 0)


def make_service(
    docs: dict[UUID, list[StoredChunk]] | None = None,
    *,
    platform: FakePlatform | None = None,
    providers: FakeProviders | None = None,
    batch_size: int = 2,
) -> tuple[ReembedService, FakePlatform, FakeChunks, FakeStore, FakeProviders, MemoryLocks]:
    platform = platform or FakePlatform()
    chunks = FakeChunks(docs if docs is not None else {})
    store, providers, locks = FakeStore(), providers or FakeProviders(), MemoryLocks()
    service = ReembedService(
        platform,  # type: ignore[arg-type]
        chunks,
        store,  # type: ignore[arg-type]
        providers,  # type: ignore[arg-type]
        locks,
        Settings(embedding_batch_size=batch_size),
    )
    return service, platform, chunks, store, providers, locks


def two_documents() -> dict[UUID, list[StoredChunk]]:
    d1, d2 = uuid.uuid4(), uuid.uuid4()
    return {d1: [chunk(d1, 0), chunk(d1, 1), chunk(d1, 3)], d2: [chunk(d2, 0), chunk(d2, 1)]}


# --- ReembedService.run --------------------------------------------------------------------------------------------


async def test_reembeds_stored_chunks_in_batches_then_swaps_and_cleans_old_collection() -> None:
    docs = two_documents()
    service, platform, chunks, store, providers, locks = make_service(docs)
    # Point cũ của kho ở collection nguồn + point của kho khác dùng chung collection (không được đụng tới).
    old_ids = [c.id for cs in docs.values() for c in cs]
    store.collections[SOURCE].update({pid: point(pid) for pid in old_ids})
    foreign = uuid.uuid4()
    store.collections[SOURCE][foreign] = point(foreign, kb=OTHER_KB)
    beats: list[int] = []

    async def heartbeat() -> None:
        beats.append(1)

    outcome = await service.run(KB, uuid.uuid4(), heartbeat)

    assert outcome is not None and (outcome.documents, outcome.chunks) == (2, 5)
    assert store.created == {TARGET: 16}  # collection đích tạo đúng số chiều
    assert store.batches == [(TARGET, 2), (TARGET, 1), (TARGET, 2)]  # theo lô embedding_batch_size, từng tài liệu
    # Embed đúng chuỗi ingestion đã embed (header + nội dung), không parse/tải lại tệp.
    assert providers.texts == [c.text for cs in docs.values() for c in cs]
    target_points = store.kb_points(TARGET)
    assert set(target_points) == set(old_ids)  # point id = chunk id
    assert all(len(p.dense) == 16 and p.sparse_indices for p in target_points.values())
    assert {p.workspace_id for p in target_points.values()} == {WS}
    assert platform.progress == [(0, 2), (1, 2), (2, 2)]
    assert platform.completed == [ReembedCompletion(documents=2, chunks=5)]
    assert platform.failures == []
    # Sau hoán đổi: indexed_documents trỏ collection mới, point cũ của kho bị xoá, kho khác nguyên vẹn.
    assert chunks.collections == [TARGET]
    assert store.kb_points(SOURCE) == {}
    assert foreign in store.collections[SOURCE]
    assert beats and locks.events == ["acquire", "release"]


async def test_rerun_is_idempotent_and_drops_orphans_of_a_partial_attempt() -> None:
    docs = two_documents()
    service, platform, _, store, _, _ = make_service(docs)
    orphan = uuid.uuid4()  # point dở dang của lần chạy trước (tài liệu đã bị xoá sau đó)
    store.collections[TARGET][orphan] = point(orphan)
    foreign = uuid.uuid4()
    store.collections[TARGET][foreign] = point(foreign, kb=OTHER_KB)

    await service.run(KB, uuid.uuid4())
    first = dict(store.kb_points(TARGET))
    platform.state = EmbeddingState(knowledge_base_id=KB, workspace_id=WS, model="mock-embedding", dimensions=8)
    await service.run(KB, uuid.uuid4())  # chạy lại (vd. job bản sao / thử lại)

    assert orphan not in store.collections[TARGET]
    assert foreign in store.collections[TARGET]
    assert set(store.kb_points(TARGET)) == set(first) and len(first) == 5
    assert all(store.kb_points(TARGET)[pid].dense == p.dense for pid, p in first.items())


async def test_empty_knowledge_base_still_completes() -> None:
    service, platform, _, store, providers, _ = make_service({})
    outcome = await service.run(KB, uuid.uuid4())
    assert outcome is not None and outcome.chunks == 0
    assert platform.progress == [(0, 0)] and platform.completed == [ReembedCompletion(documents=0, chunks=0)]
    assert providers.texts == [] and TARGET in store.created


async def test_cancelled_midway_stops_without_completing_or_cleaning_source() -> None:
    docs = two_documents()
    platform = FakePlatform()
    platform.stale_after_progress = 2  # (0,2), (1,2) rồi bị huỷ
    service, platform, chunks, store, providers, _ = make_service(docs, platform=platform)
    old = uuid.uuid4()
    store.collections[SOURCE][old] = point(old)

    assert await service.run(KB, uuid.uuid4()) is None

    assert platform.completed == [] and platform.failures == []
    assert old in store.collections[SOURCE]  # kho vẫn phục vụ bằng collection cũ
    assert chunks.collections == []
    assert len(providers.texts) == 5  # tài liệu thứ hai đã ghi, chưa kịp báo; job purge của platform dọn


async def test_provider_error_is_reported_as_failure_and_keeps_old_embedding() -> None:
    service, platform, chunks, store, _, _ = make_service(two_documents(), providers=FakeProviders(fail=True))
    old = uuid.uuid4()
    store.collections[SOURCE][old] = point(old)

    assert await service.run(KB, uuid.uuid4()) is None

    assert platform.failures == ["Sai API key"]
    assert platform.completed == []
    assert old in store.collections[SOURCE] and chunks.collections == []


async def test_unexpected_error_propagates_for_retry_without_failure_report() -> None:
    service, platform, _, store, _, _ = make_service(two_documents())

    async def boom(name: str, points: list[PointInput]) -> None:
        raise ConnectionError("qdrant down")

    store.upsert = boom  # type: ignore[method-assign]
    with pytest.raises(ConnectionError):
        await service.run(KB, uuid.uuid4())
    assert platform.failures == [] and platform.completed == []


@pytest.mark.parametrize("error", [ReembedStaleError("x"), KnowledgeBaseGoneError("x")])
async def test_stale_or_deleted_job_is_skipped(error: Exception) -> None:
    platform = FakePlatform()
    platform.spec_error = error
    service, platform, _, store, providers, _ = make_service(two_documents(), platform=platform)
    assert await service.run(KB, uuid.uuid4()) is None
    assert store.created == {} and providers.texts == [] and platform.progress == []


async def test_same_collection_is_rewritten_in_place_without_deleting() -> None:
    # Slug trùng (model khác chữ hoa/thường) ⇒ cùng collection: không bao giờ xoá point đang phục vụ.
    platform = FakePlatform(make_spec(target_model="Mock-Embedding", target_dims=8))
    service, platform, chunks, store, _, _ = make_service(two_documents(), platform=platform)

    outcome = await service.run(KB, uuid.uuid4())

    assert outcome is not None and outcome.source_collection == outcome.target_collection == SOURCE
    assert store.deleted == []
    assert len(store.kb_points(SOURCE)) == 5 and chunks.collections == [SOURCE]


async def test_purge_waits_for_running_reembed_of_the_same_knowledge_base() -> None:
    platform = FakePlatform()
    platform.progress_gate = asyncio.Event()
    service, platform, _, store, _, _ = make_service(two_documents(), platform=platform)

    running = asyncio.create_task(service.run(KB, uuid.uuid4()))
    await asyncio.sleep(0)
    purge = asyncio.create_task(service.purge(KB, WS, "mock-embedding-v2", 16))
    await asyncio.sleep(0.01)
    assert not purge.done() and store.deleted == []  # đang chờ khoá

    platform.progress_gate.set()
    await running
    # Lần chạy đã hoán đổi ⇒ đích là không gian hiện tại ⇒ purge không được xoá.
    assert await purge is False
    assert len(store.kb_points(TARGET)) == 5


# --- purge ---------------------------------------------------------------------------------------------------------


async def test_purge_deletes_only_when_not_the_current_space() -> None:
    service, _, chunks, store, _, _ = make_service()
    for name in (SOURCE, TARGET):
        pid = uuid.uuid4()
        store.collections[name][pid] = point(pid)

    assert await service.purge(KB, WS, "mock-embedding", 8) is False  # hiện tại = SOURCE
    assert len(store.kb_points(SOURCE)) == 1
    assert await service.purge(KB, WS, "mock-embedding-v2", 16) is True
    assert store.kb_points(TARGET) == {}
    assert chunks.collections == [SOURCE, SOURCE]  # đồng bộ lại collection_name theo không gian hiện tại


async def test_purge_of_deleted_knowledge_base_removes_points() -> None:
    service, platform, chunks, store, _, _ = make_service()
    platform.state = None
    pid = uuid.uuid4()
    store.collections[TARGET][pid] = point(pid)
    assert await service.purge(KB, WS, "mock-embedding-v2", 16) is True
    assert store.kb_points(TARGET) == {} and chunks.collections == []


async def test_purge_ignores_workspace_mismatch() -> None:
    service, _, _, store, _, _ = make_service()
    pid = uuid.uuid4()
    store.collections[TARGET][pid] = point(pid)
    assert await service.purge(KB, uuid.uuid4(), "mock-embedding-v2", 16) is False
    assert pid in store.collections[TARGET]


# --- SqlChunkSource: lọc blocked + workspace/kho -------------------------------------------------------------------


class _Rows(list[Any]):
    pass


class RecordingSession:
    def __init__(self, statements: list[str]) -> None:
        self._statements = statements

    async def __aenter__(self) -> RecordingSession:
        return self

    async def __aexit__(self, *exc: object) -> None:
        pass

    async def execute(self, stmt: Any) -> _Rows:
        self._statements.append(str(stmt.compile()))
        return _Rows()

    async def scalars(self, stmt: Any) -> _Rows:
        self._statements.append(str(stmt.compile()))
        return _Rows()


async def test_sql_source_never_loads_blocked_chunks_and_scopes_by_tenant() -> None:
    statements: list[str] = []
    source = SqlChunkSource(lambda: RecordingSession(statements))  # type: ignore[arg-type,return-value]

    assert await source.load_chunks(WS, KB, uuid.uuid4()) == []
    assert await source.list_documents(WS, KB) == []

    load, listing = statements
    assert "chunks.injection_status !=" in load
    assert "chunks.workspace_id" in load and "chunks.knowledge_base_id" in load
    assert "ORDER BY chunks.ordinal" in load
    assert "indexed_documents.workspace_id" in listing and "indexed_documents.knowledge_base_id" in listing


def test_lock_key_is_stable_signed_64_bit_and_per_knowledge_base() -> None:
    assert lock_key(KB) == lock_key(UUID(str(KB)))
    assert lock_key(KB) != lock_key(OTHER_KB)
    assert -(2**63) <= lock_key(KB) < 2**63


# --- consumer ------------------------------------------------------------------------------------------------------


class ConsumerRedis:
    def __init__(self, pending: dict[str, int] | None = None) -> None:
        self.fields: dict[str, dict[str, str]] = {}
        self.acked: list[str] = []
        self.claims: list[tuple[int, list[str], bool]] = []
        self.dead: list[dict[Any, Any]] = []
        self.pending = pending or {}

    async def xack(self, name: str, group: str, *ids: str) -> int:
        self.acked.extend(ids)
        return len(ids)

    async def xclaim(self, name: str, group: str, consumer: str, min_idle_time: int, ids: list[str], **kw: Any) -> Any:
        self.claims.append((min_idle_time, ids, kw.get("justid", False)))
        return ids

    async def xpending_range(self, name: str, group: str, min: str, max: str, count: int) -> list[dict[str, Any]]:
        return [{"message_id": min, "times_delivered": self.pending.get(min, 1)}]

    async def xautoclaim(self, name: str, group: str, consumer: str, **kw: Any) -> list[Any]:
        return ["0-0", [[mid, self.fields[mid]] for mid in self.pending], []]

    async def xadd(self, name: str, fields: dict[Any, Any], **kw: Any) -> str:
        self.dead.append(fields)
        return "1-0"


class FakeReembed:
    def __init__(self, report_ok: bool = True) -> None:
        self.runs: list[tuple[UUID, UUID]] = []
        self.purges: list[tuple[UUID, UUID, str, int]] = []
        self.failed: list[tuple[UUID, UUID, str]] = []
        self.report_ok = report_ok

    async def run(self, knowledge_base_id: UUID, reembed_id: UUID, heartbeat: Any = None) -> None:
        self.runs.append((knowledge_base_id, reembed_id))
        await heartbeat()

    async def purge(self, knowledge_base_id: UUID, workspace_id: UUID, model: str, dimensions: int) -> bool:
        self.purges.append((knowledge_base_id, workspace_id, model, dimensions))
        return True

    async def mark_failed(self, knowledge_base_id: UUID, reembed_id: UUID, message: str) -> bool:
        self.failed.append((knowledge_base_id, reembed_id, message))
        return self.report_ok


def consumer(redis: ConsumerRedis, reembed: FakeReembed) -> IngestionConsumer:
    return IngestionConsumer(redis, None, Settings(worker_max_deliveries=3), reembed)  # type: ignore[arg-type]


async def drain(c: IngestionConsumer) -> None:
    while c._tasks:
        await asyncio.gather(*list(c._tasks))


async def test_consumer_dispatches_reembed_with_keepalive_and_purge_jobs() -> None:
    redis, reembed = ConsumerRedis(), FakeReembed()
    c = consumer(redis, reembed)
    rid = uuid.uuid4()

    await c._dispatch("1-0", {"type": "reembed", "knowledgeBaseId": str(KB), "reembedId": str(rid)})
    await c._dispatch(
        "2-0",
        {
            "type": "purge_embedding",
            "knowledgeBaseId": str(KB),
            "workspaceId": str(WS),
            "model": "m",
            "dimensions": "8",
        },
    )
    await drain(c)

    assert reembed.runs == [(KB, rid)]
    assert reembed.purges == [(KB, WS, "m", 8)]
    assert redis.claims == [(0, ["1-0"], True)]  # XCLAIM JUSTID: không tăng số lần giao
    assert redis.acked == ["1-0", "2-0"]


@pytest.mark.parametrize(
    "fields",
    [
        {"type": "reembed", "knowledgeBaseId": "x", "reembedId": str(uuid.uuid4())},
        {"type": "purge_embedding", "knowledgeBaseId": str(KB), "workspaceId": str(WS), "model": "m"},
        {"type": "mystery"},
        {},
    ],
)
async def test_consumer_acks_invalid_jobs_without_running_them(fields: dict[str, str]) -> None:
    redis, reembed = ConsumerRedis(), FakeReembed()
    c = consumer(redis, reembed)
    await c._dispatch("1-0", fields)
    await drain(c)
    assert redis.acked == ["1-0"] and reembed.runs == [] and reembed.purges == []


@pytest.mark.parametrize("report_ok", [True, False])
async def test_poison_reembed_job_is_reported_failed_before_dead_letter(report_ok: bool) -> None:
    rid = uuid.uuid4()
    redis, reembed = ConsumerRedis({"1-0": 4}), FakeReembed(report_ok)
    redis.fields = {"1-0": {"type": "reembed", "knowledgeBaseId": str(KB), "reembedId": str(rid)}}
    c = consumer(redis, reembed)

    await c.reclaim_stale()

    assert reembed.failed and reembed.failed[0][:2] == (KB, rid)
    assert reembed.runs == []
    if report_ok:
        assert redis.acked == ["1-0"] and redis.dead[0]["type"] == "reembed"
    else:
        assert redis.acked == [] and redis.dead == []  # giữ trong PEL tới khi platform ghi nhận


# --- ingestion bỏ qua kho đang nhúng lại ---------------------------------------------------------------------------


class BusyPlatform:
    def __init__(self, busy_on_spec: bool) -> None:
        self.busy_on_spec = busy_on_spec
        self.reports: list[str] = []

    async def get_ingestion_spec(self, document_id: UUID) -> Any:
        if self.busy_on_spec:
            raise KnowledgeBaseBusyError(str(document_id))
        return object()

    async def report_status(self, document_id: UUID, update: IngestionStatusUpdate) -> None:
        self.reports.append(update.status)
        raise KnowledgeBaseBusyError(str(document_id))


@pytest.mark.parametrize("busy_on_spec", [True, False])
async def test_ingestion_skips_documents_of_a_reembedding_knowledge_base(busy_on_spec: bool) -> None:
    platform = BusyPlatform(busy_on_spec)
    service = IngestionService(platform, None, None, None, Settings())  # type: ignore[arg-type]
    assert await service.process(uuid.uuid4()) is None
    assert platform.reports == ([] if busy_on_spec else ["PROCESSING"])  # không báo FAILED


# --- PlatformClient ------------------------------------------------------------------------------------------------


@respx.mock
async def test_platform_client_maps_reembed_status_codes() -> None:
    base = "http://platform/internal/v1/knowledge-bases"
    rid = uuid.uuid4()
    url = f"{base}/{KB}/reembeds/{rid}"
    spec = make_spec(rid)
    respx.get(url).mock(return_value=httpx.Response(200, json=spec.to_wire()))
    progress = respx.post(f"{url}/progress").mock(
        return_value=httpx.Response(409, json={"code": "reembed_not_running"})
    )
    respx.post(f"{url}/complete").mock(return_value=httpx.Response(404))
    failure = respx.post(f"{url}/failure").mock(return_value=httpx.Response(204))
    respx.get(f"{base}/{KB}/embedding").mock(return_value=httpx.Response(404))
    respx.get(f"http://platform/internal/v1/documents/{KB}/ingestion-spec").mock(return_value=httpx.Response(409))

    async with httpx.AsyncClient() as http:
        client = PlatformClient("http://platform/", "token", http)
        assert await client.get_reembed_spec(KB, rid) == spec
        with pytest.raises(ReembedStaleError):
            await client.report_reembed_progress(KB, rid, ReembedProgress(done=1, total=2))
        with pytest.raises(KnowledgeBaseGoneError):
            await client.complete_reembed(KB, rid, ReembedCompletion(documents=1, chunks=2))
        await client.fail_reembed(KB, rid, ReembedFailure(error="x"))
        assert await client.get_embedding_state(KB) is None
        with pytest.raises(KnowledgeBaseBusyError):
            await client.get_ingestion_spec(KB)

    assert progress.calls.last.request.headers["X-Service-Token"] == "token"
    assert json.loads(failure.calls.last.request.content) == {"error": "x"}
