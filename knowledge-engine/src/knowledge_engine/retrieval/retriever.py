"""Hybrid retrieval: dense + sparse per embedding space → RRF → (rerank) → fallback gate → neighbor expansion."""

import time
from dataclasses import dataclass, field
from typing import Any, Protocol
from uuid import UUID

from sqlalchemy import and_, or_, select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from knowledge_engine.config import Settings
from knowledge_engine.ingestion.injection import InjectionStatus
from knowledge_engine.logging import get_logger
from knowledge_engine.models import Chunk, IndexedDocument
from knowledge_engine.providers.factory import ProviderFactory
from knowledge_engine.retrieval.context import (
    ChunkRow,
    RankedChunk,
    build_sources,
    decide_fallback,
    fill_passages,
    lexical_coverage,
    neighbor_ranges,
    render_context,
)
from knowledge_engine.retrieval.doc_filter import ActiveFilter, active_filter, sql_conditions
from knowledge_engine.retrieval.fusion import reciprocal_rank_fusion
from knowledge_engine.retrieval.sparse import sparse_vector
from knowledge_engine.retrieval.vector_store import VectorStore, collection_name
from knowledge_engine.schemas import ChatRequest, EmbeddingSpec, Source

log = get_logger(__name__)

# CF-41: chunk `blocked` không có point trong Qdrant, nhưng neighbor expansion nạp theo ordinal từ Postgres
# → mọi truy vấn nạp chunk cho ngữ cảnh đều phải loại chúng.
_RETRIEVABLE = Chunk.injection_status != InjectionStatus.BLOCKED.value


@dataclass(slots=True)
class RetrievalResult:
    sources: list[Source]
    context: str
    fallback_reason: str | None = None
    debug: dict[str, Any] = field(default_factory=dict)
    contents: list[str] = field(default_factory=list)
    """Full passage text per source (same order as `sources`); used by the eval runner."""


class Retriever(Protocol):
    async def retrieve(self, request: ChatRequest, query: str) -> RetrievalResult: ...


class HybridRetriever:
    def __init__(
        self,
        store: VectorStore,
        session_factory: async_sessionmaker[AsyncSession],
        providers: ProviderFactory,
        settings: Settings,
    ) -> None:
        self._store = store
        self._sessions = session_factory
        self._providers = providers
        self._settings = settings

    async def retrieve(self, request: ChatRequest, query: str) -> RetrievalResult:
        params = request.retrieval
        workspace_id = request.workspace_id
        if not request.knowledge_bases:
            return RetrievalResult([], "", "no_knowledge_base")

        groups: dict[str, tuple[EmbeddingSpec, list[UUID]]] = {}
        for kb in request.knowledge_bases:
            name = collection_name(kb.embedding.model, kb.embedding.dimensions)
            groups.setdefault(name, (kb.embedding, []))[1].append(kb.id)
        all_kb_ids = [kb.id for kb in request.knowledge_bases]
        # CF-24: bộ lọc tài liệu — áp như nhau cho dense, sparse, nạp chunk và neighbor expansion. None ⇒ không đổi gì.
        doc_filter = active_filter(params.document_filter)

        timings = {"embedMs": 0.0, "searchMs": 0.0, "rerankMs": 0.0}
        sparse_idx, sparse_val = sparse_vector(query)
        rankings: list[list[UUID]] = []
        dense_scores: dict[UUID, float] = {}
        sparse_ids: set[UUID] = set()
        for name, (embedding, kb_ids) in groups.items():
            if not await self._store.exists(name):
                continue  # KB chưa có tài liệu nào được index
            t = time.perf_counter()
            query_vector = (await self._providers.embedding(embedding).embed([query]))[0]
            timings["embedMs"] += (time.perf_counter() - t) * 1000
            t = time.perf_counter()
            dense = await self._store.search_dense(
                name, query_vector, workspace_id, kb_ids, params.candidate_k, doc_filter
            )
            sparse = await self._store.search_sparse(
                name, sparse_idx, sparse_val, workspace_id, kb_ids, params.candidate_k, doc_filter
            )
            timings["searchMs"] += (time.perf_counter() - t) * 1000
            rankings.extend([[h.id for h in dense], [h.id for h in sparse]])
            for hit in dense:
                dense_scores[hit.id] = max(hit.score, dense_scores.get(hit.id, -1.0))
            sparse_ids.update(h.id for h in sparse)

        fused = reciprocal_rank_fusion(rankings, k=self._settings.rrf_k)[: params.candidate_k]
        rows = await self._load_chunks([cid for cid, _ in fused], workspace_id, all_kb_ids, doc_filter)
        ranked = [RankedChunk(rows[cid], dense_scores.get(cid, 0.0)) for cid, _ in fused if cid in rows]

        top_rerank: float | None = None
        if params.rerank and ranked:
            reranker = self._providers.rerank(params.rerank)
            t = time.perf_counter()
            scored = await reranker.rerank(query, [r.chunk.search_text for r in ranked], top_n=len(ranked))
            timings["rerankMs"] = (time.perf_counter() - t) * 1000
            ranked = [RankedChunk(ranked[i].chunk, score) for i, score in scored]
            top_rerank = ranked[0].score if ranked else None

        coverage = max(
            (lexical_coverage(query, r.chunk.search_text) for r in ranked if r.chunk.id in sparse_ids), default=0.0
        )
        debug: dict[str, Any] = {
            "candidates": len(ranked),
            "topDense": round(max(dense_scores.values(), default=0.0), 4),
            "topRerank": top_rerank,
            "lexicalCoverage": round(coverage, 3),
            "threshold": params.score_threshold,
            "reranked": top_rerank is not None,
            **{k: int(v) for k, v in timings.items()},
        }
        if doc_filter is not None:
            debug["documentFilter"] = doc_filter.trace()
        reason = decide_fallback(
            has_candidates=bool(ranked),
            threshold=params.score_threshold,
            top_rerank=top_rerank,
            top_dense=max(dense_scores.values(), default=None),
            top_lexical_coverage=coverage,
        )
        if reason:
            log.info("retrieval.fallback", reason=reason, **debug)
            return RetrievalResult([], "", reason, {**debug, "topCandidates": _top_candidates(ranked, dense_scores, 0)})

        top = ranked[: params.top_k]
        passages = neighbor_ranges(top, params.neighbor_window)
        # Luôn nạp theo khoảng ordinal: kể cả window=0, hai hit liền kề được gộp thành một passage.
        neighbors = await self._load_ranges(
            {(p.anchor.document_id, p.lo, p.hi) for p in passages}, workspace_id, doc_filter
        )
        passages = fill_passages(passages, neighbors)
        sources, contents = build_sources(passages, self._settings.context_token_budget)
        log.info("retrieval.done", sources=len(sources), **debug)
        debug["topCandidates"] = _top_candidates(ranked, dense_scores, params.top_k)
        return RetrievalResult(sources, render_context(sources, contents), None, debug, contents)

    @staticmethod
    def _row_columns() -> tuple[Any, ...]:
        return (
            Chunk.id,
            Chunk.document_id,
            IndexedDocument.filename,
            Chunk.ordinal,
            Chunk.content,
            Chunk.context_header,
            Chunk.heading_path,
            Chunk.page,
            Chunk.token_count,
            Chunk.overlap_chars,
        )

    async def _load_chunks(
        self, ids: list[UUID], workspace_id: UUID, kb_ids: list[UUID], doc_filter: ActiveFilter | None = None
    ) -> dict[UUID, ChunkRow]:
        if not ids:
            return {}
        stmt = (
            select(*self._row_columns())
            .join(IndexedDocument, IndexedDocument.document_id == Chunk.document_id)
            .where(
                Chunk.id.in_(ids),
                Chunk.workspace_id == workspace_id,
                Chunk.knowledge_base_id.in_(kb_ids),
                _RETRIEVABLE,
                *sql_conditions(doc_filter),  # CF-24: payload Qdrant có thể trễ — Postgres là bản chuẩn của engine
            )
        )
        async with self._sessions() as session:
            result = await session.execute(stmt)
            return {row[0]: ChunkRow(*row) for row in result.all()}

    async def _load_ranges(
        self, ranges: set[tuple[UUID, int, int]], workspace_id: UUID, doc_filter: ActiveFilter | None = None
    ) -> dict[UUID, list[ChunkRow]]:
        if not ranges:
            return {}
        condition = or_(*[and_(Chunk.document_id == d, Chunk.ordinal.between(lo, hi)) for d, lo, hi in ranges])
        stmt = (
            select(*self._row_columns())
            .join(IndexedDocument, IndexedDocument.document_id == Chunk.document_id)
            # CF-24: neighbor expansion không bao giờ mở rộng vào tài liệu bị bộ lọc loại.
            .where(Chunk.workspace_id == workspace_id, condition, _RETRIEVABLE, *sql_conditions(doc_filter))
        )
        grouped: dict[UUID, list[ChunkRow]] = {}
        async with self._sessions() as session:
            for row in (await session.execute(stmt)).all():
                chunk = ChunkRow(*row)
                grouped.setdefault(chunk.document_id, []).append(chunk)
        return grouped


_TRACE_CANDIDATES = 10
_TRACE_PREVIEW_CHARS = 200


def _top_candidates(ranked: list[RankedChunk], dense_scores: dict[UUID, float], top_k: int) -> list[dict[str, Any]]:
    """CF-34: các ứng viên đứng đầu sau fusion/rerank — xem vì sao đoạn đúng không lọt vào top_k."""
    return [
        {
            "rank": i + 1,
            "documentId": str(r.chunk.document_id),
            "documentName": r.chunk.document_name,
            "ordinal": r.chunk.ordinal,
            "page": r.chunk.page,
            "score": round(r.score, 4),
            "dense": round(dense_scores[r.chunk.id], 4) if r.chunk.id in dense_scores else None,
            "selected": i < top_k,
            "preview": r.chunk.content[:_TRACE_PREVIEW_CHARS],
        }
        for i, r in enumerate(ranked[:_TRACE_CANDIDATES])
    ]
