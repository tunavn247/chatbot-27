"""CF-24: metadata tài liệu trên payload Qdrant + bộ lọc tài liệu khi truy vấn + job đồng bộ metadata."""

import asyncio
import uuid
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import date
from types import SimpleNamespace
from typing import Any
from uuid import UUID

import pytest
from qdrant_client import models

from knowledge_engine.config import Settings
from knowledge_engine.ingestion.consumer import IngestionConsumer
from knowledge_engine.ingestion.metadata_sync import MetadataSyncService
from knowledge_engine.ingestion.reembed import ReembedService, SqlChunkSource, StoredChunk
from knowledge_engine.providers.mock import HashEmbedding
from knowledge_engine.retrieval.context import ChunkRow
from knowledge_engine.retrieval.doc_filter import (
    ActiveFilter,
    DocumentAttributes,
    active_filter,
    normalize_label,
    qdrant_conditions,
    sql_conditions,
)
from knowledge_engine.retrieval.retriever import HybridRetriever
from knowledge_engine.retrieval.vector_store import Hit, PointInput, VectorStore
from knowledge_engine.schemas import (
    AssistantSpec,
    ChatRequest,
    DocumentFilter,
    DocumentMetadata,
    DocumentMetadataSpec,
    EmbeddingSpec,
    KnowledgeBaseRef,
    LlmSpec,
    ProviderSpec,
    ProviderType,
    RetrievalSpec,
)

MOCK = ProviderSpec(type=ProviderType.MOCK)
WS, KB = uuid.uuid4(), uuid.uuid4()


# --- chuẩn hoá + payload -------------------------------------------------------------------------------------------


def test_normalize_label_matches_platform_rules_and_is_idempotent() -> None:
    decomposed = "Quy  chế\t"  # NFD + khoảng trắng thừa
    assert normalize_label(decomposed) == "quy chế"
    assert normalize_label(normalize_label(decomposed)) == "quy chế"
    assert normalize_label("   ") is None and normalize_label(None) is None


def test_attributes_payload_always_has_every_key() -> None:
    attrs = DocumentAttributes.from_metadata(
        DocumentMetadata(doc_type="Quy Chế", tags=["Nhân sự", "nhân  sự", "An toàn"], effective_from=date(2026, 1, 2))
    )
    assert attrs.payload() == {
        "doc_type": "quy chế",
        "tags": ["nhân sự", "an toàn"],
        "effective_from": 20260102,
        "effective_to": None,
    }
    assert DocumentAttributes().payload() == {
        "doc_type": None,
        "tags": [],
        "effective_from": None,
        "effective_to": None,
    }


def test_wire_contract_is_camel_case_and_optional() -> None:
    spec = RetrievalSpec.model_validate(
        {"topK": 6, "documentFilter": {"tags": ["a"], "docTypes": ["quy chế"], "effectiveOn": "2026-12-06"}}
    )
    assert spec.document_filter == DocumentFilter(tags=["a"], doc_types=["quy chế"], effective_on=date(2026, 12, 6))
    assert RetrievalSpec.model_validate({"topK": 6}).document_filter is None
    assert RetrievalSpec.model_validate({"documentFilter": None}).document_filter is None


# --- dịch bộ lọc ---------------------------------------------------------------------------------------------------


def test_empty_filter_adds_no_condition() -> None:
    assert active_filter(None) is None
    assert active_filter(DocumentFilter()) is None
    assert active_filter(DocumentFilter(tags=["  "], doc_types=[""])) is None
    assert qdrant_conditions(None) == [] and sql_conditions(None) == []


def test_tags_and_doc_types_are_any_of_and_normalised() -> None:
    flt = active_filter(DocumentFilter(tags=["Nhân Sự", "an toàn"], doc_types=["Biểu Mẫu"]))
    assert flt == ActiveFilter(("nhân sự", "an toàn"), ("biểu mẫu",), None)
    assert qdrant_conditions(flt) == [
        models.FieldCondition(key="tags", match=models.MatchAny(any=["nhân sự", "an toàn"])),
        models.FieldCondition(key="doc_type", match=models.MatchAny(any=["biểu mẫu"])),
    ]


def test_effective_date_range_is_open_ended_on_both_sides() -> None:
    flt = active_filter(DocumentFilter(effective_on=date(2026, 12, 6)))
    assert flt is not None
    assert qdrant_conditions(flt) == [
        models.Filter(
            should=[
                models.IsEmptyCondition(is_empty=models.PayloadField(key="effective_from")),
                models.FieldCondition(key="effective_from", range=models.Range(lte=20261206)),
            ]
        ),
        models.Filter(
            should=[
                models.IsEmptyCondition(is_empty=models.PayloadField(key="effective_to")),
                models.FieldCondition(key="effective_to", range=models.Range(gte=20261206)),
            ]
        ),
    ]


def _matches(payload: dict[str, Any], flt: ActiveFilter) -> bool:
    """Bộ đánh giá tối giản cho đúng các điều kiện `qdrant_conditions` sinh ra — kiểm chứng ngữ nghĩa biên."""

    def check(cond: Any) -> bool:
        if isinstance(cond, models.Filter):
            return any(check(c) for c in cond.should or [])
        if isinstance(cond, models.IsEmptyCondition):
            value = payload.get(cond.is_empty.key)
            return value is None or value == []
        value = payload.get(cond.key)
        if cond.match is not None:
            wanted = set(cond.match.any)
            return bool(wanted & set(value if isinstance(value, list) else [value]))
        if value is None:
            return False
        rng = cond.range
        return (rng.lte is None or value <= rng.lte) and (rng.gte is None or value >= rng.gte)

    return all(check(c) for c in qdrant_conditions(flt))


@pytest.mark.parametrize(
    ("start", "end", "expected"),
    [
        (None, None, True),  # không có ngày = luôn hiệu lực
        (date(2026, 12, 6), None, True),  # bắt đầu đúng hôm nay (tính cả ngày biên)
        (date(2026, 12, 7), None, False),  # chưa hiệu lực
        (None, date(2026, 12, 6), True),  # hết hạn cuối ngày hôm nay
        (None, date(2026, 12, 5), False),  # đã hết hiệu lực
        (date(2026, 1, 1), date(2026, 12, 31), True),
    ],
)
def test_effective_semantics(start: date | None, end: date | None, expected: bool) -> None:
    payload = DocumentAttributes(effective_from=start, effective_to=end).payload()
    flt = active_filter(DocumentFilter(effective_on=date(2026, 12, 6)))
    assert flt is not None
    assert _matches(payload, flt) is expected
    # Point trước CF-24 (không có khoá nào) = luôn hiệu lực.
    assert _matches({}, flt) is True


def test_document_without_tags_is_excluded_by_tag_filter() -> None:
    flt = active_filter(DocumentFilter(tags=["a"]))
    assert flt is not None
    assert _matches(DocumentAttributes().payload(), flt) is False
    assert _matches(DocumentAttributes(tags=("b", "a")).payload(), flt) is True


def test_sql_conditions_filter_indexed_documents() -> None:
    flt = active_filter(DocumentFilter(tags=["a"], doc_types=["b"], effective_on=date(2026, 12, 6)))
    sql = " AND ".join(str(c.compile()) for c in sql_conditions(flt))
    assert "indexed_documents.tags && " in sql
    assert "indexed_documents.doc_type IN" in sql
    assert "indexed_documents.effective_from IS NULL OR indexed_documents.effective_from <=" in sql
    assert "indexed_documents.effective_to IS NULL OR indexed_documents.effective_to >=" in sql


# --- VectorStore ---------------------------------------------------------------------------------------------------


class FakeQdrant:
    def __init__(self, payload_schema: dict[str, Any] | None = None, exists: bool = True) -> None:
        self.queries: list[dict[str, Any]] = []
        self.upserts: list[list[models.PointStruct]] = []
        self.indexes: list[tuple[str, Any]] = []
        self.set_payloads: list[dict[str, Any]] = []
        self.payload_schema = payload_schema or {}
        self._exists = exists

    async def query_points(self, **kw: Any) -> Any:
        self.queries.append(kw)
        return SimpleNamespace(points=[])

    async def upsert(self, collection_name: str, points: list[models.PointStruct], wait: bool) -> None:
        self.upserts.append(points)

    async def collection_exists(self, name: str) -> bool:
        return self._exists

    async def create_collection(self, **kw: Any) -> None:
        self._exists = True

    async def create_payload_index(self, name: str, field: str, field_schema: Any) -> None:
        self.indexes.append((field, field_schema))

    async def get_collection(self, name: str) -> Any:
        return SimpleNamespace(payload_schema=self.payload_schema)

    async def set_payload(self, **kw: Any) -> None:
        self.set_payloads.append(kw)


def _scope_keys(query_filter: models.Filter) -> list[Any]:
    return [getattr(c, "key", type(c).__name__) for c in query_filter.must or []]


async def test_dense_and_sparse_searches_carry_the_same_filter() -> None:
    client = FakeQdrant()
    store = VectorStore(client)  # type: ignore[arg-type]
    flt = active_filter(DocumentFilter(tags=["a"], effective_on=date(2026, 12, 6)))

    await store.search_dense("c", [0.1], WS, [KB], 10, flt)
    await store.search_sparse("c", [1], [1.0], WS, [KB], 10, flt)

    for query in client.queries:
        assert _scope_keys(query["query_filter"]) == ["workspace_id", "knowledge_base_id", "tags", "Filter", "Filter"]


async def test_no_filter_keeps_the_original_scope() -> None:
    client = FakeQdrant()
    store = VectorStore(client)  # type: ignore[arg-type]

    await store.search_dense("c", [0.1], WS, [KB], 10)
    await store.search_sparse("c", [1], [1.0], WS, [KB], 10, None)

    expected = models.Filter(
        must=[
            models.FieldCondition(key="workspace_id", match=models.MatchValue(value=str(WS))),
            models.FieldCondition(key="knowledge_base_id", match=models.MatchAny(any=[str(KB)])),
        ]
    )
    assert [q["query_filter"] for q in client.queries] == [expected, expected]


async def test_upsert_writes_metadata_payload() -> None:
    client = FakeQdrant()
    store = VectorStore(client)  # type: ignore[arg-type]
    doc = uuid.uuid4()
    attrs = DocumentAttributes(doc_type="quy chế", tags=("a",), effective_to=date(2027, 1, 31))

    await store.upsert("c", [PointInput(uuid.uuid4(), [0.0], [1], [1.0], WS, KB, doc, 3, attrs)])
    await store.upsert("c", [PointInput(uuid.uuid4(), [0.0], [1], [1.0], WS, KB, doc, 4)])

    first, second = client.upserts[0][0].payload, client.upserts[1][0].payload
    assert first == {
        "workspace_id": str(WS),
        "knowledge_base_id": str(KB),
        "document_id": str(doc),
        "ordinal": 3,
        "doc_type": "quy chế",
        "tags": ["a"],
        "effective_from": None,
        "effective_to": 20270131,
    }
    assert second is not None and second["tags"] == [] and second["doc_type"] is None


async def test_ensure_collection_adds_missing_metadata_indexes_to_existing_collection() -> None:
    client = FakeQdrant(payload_schema={"workspace_id": 1, "knowledge_base_id": 1, "document_id": 1, "tags": 1})
    store = VectorStore(client)  # type: ignore[arg-type]

    await store.ensure_collection("c", 8)
    await store.ensure_collection("c", 8)  # lần hai: đã biết, không gọi lại

    assert client.indexes == [
        ("doc_type", models.PayloadSchemaType.KEYWORD),
        ("effective_from", models.PayloadSchemaType.INTEGER),
        ("effective_to", models.PayloadSchemaType.INTEGER),
    ]


async def test_set_document_attributes_is_scoped_to_workspace_kb_and_document() -> None:
    client = FakeQdrant()
    store = VectorStore(client)  # type: ignore[arg-type]
    doc = uuid.uuid4()

    await store.set_document_attributes("c", WS, KB, doc, DocumentAttributes(tags=("x",)))

    call = client.set_payloads[0]
    assert call["payload"] == {"doc_type": None, "tags": ["x"], "effective_from": None, "effective_to": None}
    must = call["points"].filter.must
    assert [(c.key, c.match.value) for c in must] == [
        ("workspace_id", str(WS)),
        ("knowledge_base_id", str(KB)),
        ("document_id", str(doc)),
    ]


# --- retriever -----------------------------------------------------------------------------------------------------


class RecordingStore:
    def __init__(self, hits: list[Hit]) -> None:
        self.hits = hits
        self.filters: dict[str, Any] = {}

    async def exists(self, name: str) -> bool:
        return True

    async def search_dense(
        self, name: str, vector: list[float], ws: UUID, kbs: list[UUID], limit: int, flt: Any
    ) -> Any:
        self.filters["dense"] = flt
        return self.hits

    async def search_sparse(
        self, name: str, idx: list[int], val: list[float], ws: UUID, kbs: list[UUID], limit: int, flt: Any
    ) -> Any:
        self.filters["sparse"] = flt
        return self.hits


class Providers:
    def embedding(self, spec: EmbeddingSpec) -> HashEmbedding:
        return HashEmbedding(spec.dimensions)


def chat_request(document_filter: DocumentFilter | None) -> ChatRequest:
    return ChatRequest(
        run_id=uuid.uuid4(),
        workspace_id=WS,
        query="thời gian thử việc",
        assistant=AssistantSpec(),
        llm=LlmSpec(provider=MOCK, model="mock"),
        knowledge_bases=[KnowledgeBaseRef(id=KB, embedding=EmbeddingSpec(provider=MOCK, model="m", dimensions=8))],
        retrieval=RetrievalSpec(document_filter=document_filter),
    )


async def run_retrieval(
    monkeypatch: pytest.MonkeyPatch, document_filter: DocumentFilter | None
) -> tuple[RecordingStore, dict[str, Any], Any]:
    doc, cid = uuid.uuid4(), uuid.uuid4()
    store = RecordingStore([Hit(cid, 0.9)])
    retriever = HybridRetriever(store, None, Providers(), Settings())  # type: ignore[arg-type]
    seen: dict[str, Any] = {}

    async def load_chunks(ids: list[UUID], ws: UUID, kbs: list[UUID], flt: Any = None) -> dict[UUID, ChunkRow]:
        seen["chunks"] = flt
        return {cid: ChunkRow(cid, doc, "d.md", 1, "Thử việc 60 ngày", "Tài liệu: d", None, None, 5)}

    async def load_ranges(ranges: set[tuple[UUID, int, int]], ws: UUID, flt: Any = None) -> dict[UUID, Any]:
        seen["neighbors"] = flt
        return {}

    monkeypatch.setattr(retriever, "_load_chunks", load_chunks)
    monkeypatch.setattr(retriever, "_load_ranges", load_ranges)
    result = await retriever.retrieve(chat_request(document_filter), "thời gian thử việc")
    return store, seen, result


async def test_filter_reaches_dense_sparse_chunk_loading_and_neighbor_expansion(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    store, seen, result = await run_retrieval(monkeypatch, DocumentFilter(doc_types=["Quy chế"]))

    expected = ActiveFilter((), ("quy chế",), None)
    assert store.filters == {"dense": expected, "sparse": expected}
    assert seen == {"chunks": expected, "neighbors": expected}
    assert result.debug["documentFilter"] == {"tags": [], "docTypes": ["quy chế"], "effectiveOn": None}
    assert len(result.sources) == 1


async def test_no_filter_path_is_unchanged(monkeypatch: pytest.MonkeyPatch) -> None:
    store, seen, result = await run_retrieval(monkeypatch, None)

    assert store.filters == {"dense": None, "sparse": None}
    assert seen == {"chunks": None, "neighbors": None}
    assert "documentFilter" not in result.debug


class _Result:
    def all(self) -> list[Any]:
        return []

    def __iter__(self) -> Any:
        return iter([])


class RecordingSession:
    def __init__(self, statements: list[str]) -> None:
        self._statements = statements

    async def __aenter__(self) -> RecordingSession:
        return self

    async def __aexit__(self, *exc: object) -> None:
        pass

    async def execute(self, stmt: Any) -> _Result:
        self._statements.append(str(stmt.compile()))
        return _Result()


async def test_chunk_and_neighbor_sql_apply_the_filter_only_when_present() -> None:
    statements: list[str] = []
    retriever = HybridRetriever(None, lambda: RecordingSession(statements), None, Settings())  # type: ignore[arg-type]
    flt = active_filter(DocumentFilter(tags=["a"]))

    await retriever._load_chunks([uuid.uuid4()], WS, [KB], flt)
    await retriever._load_ranges({(uuid.uuid4(), 0, 2)}, WS, flt)
    await retriever._load_chunks([uuid.uuid4()], WS, [KB])
    await retriever._load_ranges({(uuid.uuid4(), 0, 2)}, WS)

    assert ["indexed_documents.tags &&" in s for s in statements] == [True, True, False, False]


# --- re-embed (CF-23) giữ payload metadata --------------------------------------------------------------------------


async def test_reembed_writes_the_document_metadata_payload() -> None:
    class Chunks:
        async def load_chunks(self, *_: Any) -> list[StoredChunk]:
            return []

    class Store:
        def __init__(self) -> None:
            self.points: list[PointInput] = []

        async def upsert(self, name: str, points: list[PointInput]) -> None:
            self.points.extend(points)

    store = Store()
    service = ReembedService(None, Chunks(), store, None, None, Settings())  # type: ignore[arg-type]
    attrs = DocumentAttributes(doc_type="quy chế", tags=("a",), effective_from=date(2026, 1, 1))
    doc = uuid.uuid4()
    batch = [StoredChunk(uuid.uuid4(), doc, i, f"text {i}", attrs) for i in range(2)]
    spec = SimpleNamespace(workspace_id=WS, knowledge_base_id=KB)

    written = await service._write_batch(spec, "target", HashEmbedding(8), batch)  # type: ignore[arg-type]

    assert written == 2 and all(p.attributes == attrs for p in store.points)


async def test_reembed_loads_metadata_from_indexed_documents() -> None:
    statements: list[str] = []
    source = SqlChunkSource(lambda: RecordingSession(statements))  # type: ignore[arg-type, return-value]

    await source.load_chunks(WS, KB, uuid.uuid4())

    assert "JOIN indexed_documents" in statements[0] and "indexed_documents.tags" in statements[0]


# --- job đồng bộ metadata -------------------------------------------------------------------------------------------


class Row(SimpleNamespace):
    pass


class FakeTxnSession:
    def __init__(self, row: Row | None, log: list[str]) -> None:
        self.row = row
        self.log = log
        self.statements: list[str] = []

    async def __aenter__(self) -> FakeTxnSession:
        return self

    async def __aexit__(self, *exc: object) -> None:
        pass

    @asynccontextmanager
    async def _txn(self) -> AsyncIterator[None]:
        self.log.append("begin")
        try:
            yield
        except BaseException:
            self.log.append("rollback")
            raise
        self.log.append("commit")

    def begin(self) -> Any:
        return self._txn()

    async def scalar(self, stmt: Any) -> Row | None:
        self.statements.append(str(stmt.compile()))
        return self.row

    async def flush(self) -> None:
        pass


class FakeMetadataPlatform:
    def __init__(self, spec: DocumentMetadataSpec | None) -> None:
        self.spec = spec

    async def get_document_metadata(self, document_id: UUID) -> DocumentMetadataSpec | None:
        return self.spec


class PayloadStore:
    def __init__(self, log: list[str], fail: bool = False) -> None:
        self.calls: list[tuple[str, UUID, UUID, UUID, DocumentAttributes]] = []
        self.log = log
        self.fail = fail

    async def set_document_attributes(
        self, name: str, ws: UUID, kb: UUID, doc: UUID, attributes: DocumentAttributes
    ) -> None:
        self.log.append("set_payload")
        if self.fail:
            raise RuntimeError("qdrant down")
        self.calls.append((name, ws, kb, doc, attributes))


class Locks:
    def __init__(self, log: list[str]) -> None:
        self.log = log

    @asynccontextmanager
    async def hold(self, knowledge_base_id: UUID) -> AsyncIterator[None]:
        self.log.append(f"lock:{knowledge_base_id}")
        yield
        self.log.append("unlock")


def metadata_spec(doc: UUID, version: int, kb: UUID = KB) -> DocumentMetadataSpec:
    return DocumentMetadataSpec(
        document_id=doc,
        workspace_id=WS,
        knowledge_base_id=kb,
        doc_type="Biểu mẫu",
        tags=["Mẫu đơn"],
        effective_from=date(2027, 3, 1),
        version=version,
    )


def sync_service(
    spec: DocumentMetadataSpec | None, row: Row | None, *, fail: bool = False
) -> tuple[MetadataSyncService, PayloadStore, list[str], FakeTxnSession]:
    log: list[str] = []
    session = FakeTxnSession(row, log)
    store = PayloadStore(log, fail)
    service = MetadataSyncService(FakeMetadataPlatform(spec), lambda: session, store, Locks(log))  # type: ignore[arg-type]
    return service, store, log, session


def indexed_row(version: int) -> Row:
    return Row(
        collection_name="chunks__m__8",
        doc_type=None,
        tags=[],
        effective_from=None,
        effective_to=None,
        metadata_version=version,
    )


async def test_sync_updates_row_and_payload_inside_the_row_lock() -> None:
    doc = uuid.uuid4()
    row = indexed_row(1)
    service, store, log, session = sync_service(metadata_spec(doc, 2), row)

    result = await service.sync(doc, KB)

    assert result.outcome == "synced" and result.version == 2
    assert (row.doc_type, row.tags, row.effective_from, row.metadata_version) == (
        "biểu mẫu",
        ["mẫu đơn"],
        date(2027, 3, 1),
        2,
    )
    assert store.calls == [
        ("chunks__m__8", WS, KB, doc, DocumentAttributes("biểu mẫu", ("mẫu đơn",), date(2027, 3, 1), None))
    ]
    # Khoá kho → transaction → set_payload TRƯỚC commit → nhả khoá.
    assert log == [f"lock:{KB}", "begin", "set_payload", "commit", "unlock"]
    sql = session.statements[0]
    assert (
        "FOR UPDATE" in sql and "indexed_documents.workspace_id" in sql and "indexed_documents.knowledge_base_id" in sql
    )


async def test_sync_skips_documents_not_indexed_yet() -> None:
    doc = uuid.uuid4()
    service, store, _, _ = sync_service(metadata_spec(doc, 3), None)

    assert (await service.sync(doc, KB)).outcome == "not_indexed"
    assert store.calls == []


async def test_sync_ignores_a_stale_job() -> None:
    doc = uuid.uuid4()
    row = indexed_row(5)
    service, store, _, _ = sync_service(metadata_spec(doc, 4), row)

    assert (await service.sync(doc, KB)).outcome == "stale"
    assert store.calls == [] and row.metadata_version == 5 and row.tags == []


async def test_sync_handles_deleted_documents_and_kb_mismatch() -> None:
    doc = uuid.uuid4()
    gone, store, _, _ = sync_service(None, indexed_row(0))
    assert (await gone.sync(doc, KB)).outcome == "gone"
    other, store2, _, _ = sync_service(metadata_spec(doc, 1, kb=uuid.uuid4()), indexed_row(0))
    assert (await other.sync(doc, KB)).outcome == "scope_mismatch"
    assert store.calls == [] and store2.calls == []


async def test_sync_rolls_back_when_qdrant_fails() -> None:
    doc = uuid.uuid4()
    service, _, log, _ = sync_service(metadata_spec(doc, 2), indexed_row(1), fail=True)

    with pytest.raises(RuntimeError):
        await service.sync(doc, KB)
    assert "commit" not in log and "rollback" in log


# --- consumer ------------------------------------------------------------------------------------------------------


class AckRedis:
    def __init__(self) -> None:
        self.acked: list[str] = []

    async def xack(self, name: str, group: str, *ids: str) -> int:
        self.acked.extend(ids)
        return len(ids)


class RecordingSync:
    def __init__(self) -> None:
        self.calls: list[tuple[UUID, UUID]] = []

    async def sync(self, document_id: UUID, knowledge_base_id: UUID) -> None:
        self.calls.append((document_id, knowledge_base_id))


async def test_consumer_routes_document_metadata_jobs() -> None:
    redis, sync = AckRedis(), RecordingSync()
    consumer = IngestionConsumer(redis, None, Settings(), None, sync)  # type: ignore[arg-type]
    doc = uuid.uuid4()

    await consumer._dispatch("1-0", {"type": "document_metadata", "documentId": str(doc), "knowledgeBaseId": str(KB)})
    await consumer._dispatch("2-0", {"type": "document_metadata", "documentId": "nope"})  # thiếu/sai ⇒ bỏ, vẫn ACK
    await asyncio.gather(*list(consumer._tasks))

    assert sync.calls == [(doc, KB)]
    assert redis.acked == ["1-0", "2-0"]


# --- ingest ghi payload metadata ------------------------------------------------------------------------------------


async def test_ingest_writes_spec_metadata_on_every_point(monkeypatch: pytest.MonkeyPatch) -> None:
    from knowledge_engine.ingestion.pipeline import IngestionService
    from knowledge_engine.schemas import IngestionSpec

    class Store:
        def __init__(self) -> None:
            self.points: list[PointInput] = []

        async def ensure_collection(self, name: str, dimensions: int) -> None:
            pass

        async def delete_document(self, name: str, document_id: UUID) -> None:
            pass

        async def upsert(self, name: str, points: list[PointInput]) -> None:
            self.points.extend(points)

    store = Store()
    service = IngestionService(None, None, store, Providers(), Settings())  # type: ignore[arg-type]

    async def replace_rows(*_: Any) -> None:
        return None

    monkeypatch.setattr(service, "_replace_rows", replace_rows)
    spec = IngestionSpec(
        document_id=uuid.uuid4(),
        workspace_id=WS,
        knowledge_base_id=KB,
        filename="quy-che.md",
        sha256="x",
        embedding=EmbeddingSpec(provider=MOCK, model="m", dimensions=8),
        metadata=DocumentMetadata(doc_type="Quy chế", tags=["A"], effective_to=date(2027, 1, 1), version=3),
    )

    await service.index_bytes(spec, b"# Muc 1\n\nNoi dung mot.\n\n# Muc 2\n\nNoi dung hai.\n")

    assert store.points
    assert {p.attributes for p in store.points} == {DocumentAttributes("quy chế", ("a",), None, date(2027, 1, 1))}
