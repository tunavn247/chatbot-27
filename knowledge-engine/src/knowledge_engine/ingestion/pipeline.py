"""Ingestion pipeline: fetch → parse → chunk → scan injection → embed → store (Postgres) → index (Qdrant).

Idempotent per document.
"""

import uuid
from collections import Counter
from dataclasses import dataclass
from typing import Any
from uuid import UUID

from sqlalchemy import delete, func, select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from knowledge_engine.config import Settings
from knowledge_engine.ingestion.chunker import ChunkDraft, chunk_document, context_header
from knowledge_engine.ingestion.injection import UNSCANNED, InjectionStatus, InjectionVerdict, scan_text
from knowledge_engine.ingestion.parsers import UnsupportedDocumentError, parse_document
from knowledge_engine.ingestion.platform_client import DocumentGoneError, KnowledgeBaseBusyError, PlatformClient
from knowledge_engine.logging import get_logger
from knowledge_engine.models import Chunk, IndexedDocument
from knowledge_engine.providers.base import ProviderError
from knowledge_engine.providers.factory import ProviderFactory
from knowledge_engine.retrieval.doc_filter import DocumentAttributes
from knowledge_engine.retrieval.sparse import sparse_vector
from knowledge_engine.retrieval.vector_store import PointInput, VectorStore, collection_name
from knowledge_engine.schemas import ChunkPage, ChunkView, IngestionSpec, IngestionStatusUpdate

log = get_logger(__name__)


class IngestionError(Exception):
    """Expected, user-facing ingestion failure."""


@dataclass(slots=True)
class IngestionResult:
    document_id: UUID
    chunk_count: int
    """Tổng số chunk đã lưu (kể cả `blocked`) — khớp `total` của xem trước CF-28."""
    blocked_count: int = 0
    """CF-41: chunk bị chặn vì nghi prompt injection — không embed, không index."""


class IngestionService:
    def __init__(
        self,
        platform: PlatformClient,
        sessions: async_sessionmaker[AsyncSession],
        store: VectorStore,
        providers: ProviderFactory,
        settings: Settings,
    ) -> None:
        self._platform = platform
        self._sessions = sessions
        self._store = store
        self._providers = providers
        self._settings = settings

    async def process(self, document_id: UUID) -> IngestionResult | None:
        """Run the full pipeline and report status to platform-api. Returns None if the document no longer exists."""

        try:
            spec = await self._platform.get_ingestion_spec(document_id)
            await self._platform.report_status(document_id, IngestionStatusUpdate(status="PROCESSING"))
        except DocumentGoneError:
            log.info("ingestion.document_gone", document_id=str(document_id))
            return None
        except KnowledgeBaseBusyError:
            # CF-23: kho đang nhúng lại — platform chặn mọi thay đổi nội dung nên đây chỉ có thể là bản sao trễ.
            log.info("ingestion.skipped_reembed_in_progress", document_id=str(document_id))
            return None

        try:
            result = await self._ingest(spec)
        except DocumentGoneError:
            return None
        except (IngestionError, UnsupportedDocumentError, ProviderError, ValueError) as exc:
            message = exc.message if isinstance(exc, ProviderError) else str(exc)
            log.warning("ingestion.failed", document_id=str(document_id), error=message)
            await self._report_failure(document_id, message)
            return None
        except Exception:
            log.exception("ingestion.crashed", document_id=str(document_id))
            await self._report_failure(document_id, "Lỗi nội bộ khi xử lý tài liệu")
            raise

        try:
            # CF-24: báo version metadata đã dùng — platform đồng bộ lại nếu metadata bị sửa trong lúc ingest.
            await self._platform.report_status(
                document_id,
                IngestionStatusUpdate(
                    status="READY", chunk_count=result.chunk_count, metadata_version=spec.metadata.version
                ),
            )
        except DocumentGoneError:
            # Tài liệu bị xoá trong lúc đang index: lệnh xoá của platform đã chạy TRƯỚC khi ta ghi chunk,
            # nên phải tự dọn để không để lại chunk/vector mồ côi.
            log.info("ingestion.document_deleted_during_indexing", document_id=str(document_id))
            await self.delete_document(document_id)
            return None
        log.info(
            "ingestion.ready", document_id=str(document_id), chunks=result.chunk_count, blocked=result.blocked_count
        )
        return result

    async def _report_failure(self, document_id: UUID, message: str) -> bool:
        """Best effort. True if platform-api recorded FAILED (or the document no longer exists)."""
        try:
            await self._platform.report_status(
                document_id, IngestionStatusUpdate(status="FAILED", error=message[:1000])
            )
            return True
        except DocumentGoneError:
            return True
        except Exception:
            log.exception("ingestion.status_report_failed", document_id=str(document_id))
            return False

    async def mark_failed(self, document_id: UUID, message: str) -> bool:
        """Used by the dead-letter path: give up on a document that keeps crashing the worker."""
        return await self._report_failure(document_id, message)

    async def _ingest(self, spec: IngestionSpec) -> IngestionResult:
        data = await self._platform.get_content(spec.document_id, self._settings.max_document_bytes)
        return await self.index_bytes(spec, data)

    async def index_bytes(self, spec: IngestionSpec, data: bytes) -> IngestionResult:
        """Parse → chunk → embed → store → index already-fetched bytes. No status reporting (eval runner uses this)."""

        parsed = parse_document(spec.filename, data)
        drafts = chunk_document(parsed, spec.chunk_size, spec.chunk_overlap)
        if not drafts:
            raise IngestionError(
                "Không trích xuất được nội dung văn bản (tệp rỗng hoặc là ảnh scan — cần OCR, dự kiến ở M3)"
            )
        title = parsed.title or spec.filename
        headers = [context_header(title, d.heading_path) for d in drafts]
        texts = [f"{h}\n\n{d.content}" for h, d in zip(headers, drafts, strict=True)]

        # CF-41: quét đúng văn bản sẽ embed/đưa vào prompt (header gồm tên tài liệu + heading cũng là đầu vào LLM).
        verdicts = self._scan(spec.document_id, texts)
        indexable = [i for i, v in enumerate(verdicts) if v.status is not InjectionStatus.BLOCKED]
        if not indexable:
            raise IngestionError(
                "Mọi đoạn của tài liệu đều bị chặn vì nghi chứa prompt injection — kiểm tra lại nội dung tệp"
            )

        vectors = await self._providers.embedding(spec.embedding).embed([texts[i] for i in indexable])
        collection = collection_name(spec.embedding.model, spec.embedding.dimensions)
        await self._store.ensure_collection(collection, spec.embedding.dimensions)

        chunk_ids = [uuid.uuid7() for _ in drafts]
        previous_collection = await self._replace_rows(spec, collection, drafts, headers, chunk_ids, verdicts)

        # Xoá vector cũ (kể cả khi KB đã đổi model → collection khác) rồi ghi mới. Point id = chunk id.
        for name in {collection, previous_collection} - {None}:
            await self._store.delete_document(name, spec.document_id)  # type: ignore[arg-type]
        attributes = DocumentAttributes.from_metadata(spec.metadata)
        points = []
        for i, vector in zip(indexable, vectors, strict=True):  # chunk `blocked` không bao giờ vào Qdrant
            chunk_id, draft, text = chunk_ids[i], drafts[i], texts[i]
            indices, values = sparse_vector(text)
            points.append(
                PointInput(
                    id=chunk_id,
                    dense=vector,
                    sparse_indices=indices,
                    sparse_values=values,
                    workspace_id=spec.workspace_id,
                    knowledge_base_id=spec.knowledge_base_id,
                    document_id=spec.document_id,
                    ordinal=draft.ordinal,
                    attributes=attributes,
                )
            )
        await self._store.upsert(collection, points)
        return IngestionResult(spec.document_id, len(drafts), len(drafts) - len(indexable))

    def _scan(self, document_id: UUID, texts: list[str]) -> list[InjectionVerdict]:
        settings = self._settings
        if not settings.injection_scan_enabled:
            return [UNSCANNED] * len(texts)
        verdicts = [
            scan_text(
                text,
                flag_threshold=settings.injection_flag_threshold,
                block_threshold=settings.injection_block_threshold,
            )
            for text in texts
        ]
        statuses = Counter(v.status for v in verdicts)
        blocked, flagged = statuses[InjectionStatus.BLOCKED], statuses[InjectionStatus.RISK]
        if blocked or flagged:
            # Chỉ log id luật + số đếm, không bao giờ log nội dung chunk.
            rules = Counter(rule for v in verdicts if v.status is not InjectionStatus.CLEAN for rule in v.rules)
            log.warning(
                "ingestion.injection_detected",
                document_id=str(document_id),
                blocked=blocked,
                flagged=flagged,
                rules=dict(rules),
            )
        return verdicts

    async def _replace_rows(
        self,
        spec: IngestionSpec,
        collection: str,
        drafts: list[ChunkDraft],
        headers: list[str],
        chunk_ids: list[UUID],
        verdicts: list[InjectionVerdict],
    ) -> str | None:
        async with self._sessions() as session, session.begin():
            existing = await session.scalar(
                select(IndexedDocument).where(IndexedDocument.document_id == spec.document_id).with_for_update()
            )
            previous_collection = existing.collection_name if existing else None
            await session.execute(delete(Chunk).where(Chunk.document_id == spec.document_id))
            if existing is None:
                existing = IndexedDocument(document_id=spec.document_id)
                session.add(existing)
            existing.workspace_id = spec.workspace_id
            existing.knowledge_base_id = spec.knowledge_base_id
            existing.filename = spec.filename
            existing.collection_name = collection
            existing.checksum = spec.sha256
            existing.chunk_count = len(drafts)
            # CF-24: metadata theo spec (có thể lùi version nếu job đồng bộ chạy giữa chừng — READY kèm version để
            # platform đẩy lại job, xem 07-api-contracts).
            attributes = DocumentAttributes.from_metadata(spec.metadata)
            existing.doc_type = attributes.doc_type
            existing.tags = list(attributes.tags)
            existing.effective_from = attributes.effective_from
            existing.effective_to = attributes.effective_to
            existing.metadata_version = spec.metadata.version
            await session.flush()
            session.add_all(
                Chunk(
                    id=chunk_id,
                    document_id=spec.document_id,
                    workspace_id=spec.workspace_id,
                    knowledge_base_id=spec.knowledge_base_id,
                    ordinal=draft.ordinal,
                    content=draft.content,
                    context_header=header,
                    heading_path=draft.heading_path,
                    page=draft.page,
                    token_count=draft.token_count,
                    overlap_chars=draft.overlap_chars,
                    injection_status=verdict.status.value,
                    metadata_=_injection_metadata(verdict),
                )
                for chunk_id, draft, header, verdict in zip(chunk_ids, drafts, headers, verdicts, strict=True)
            )
        return previous_collection

    async def indexed_checksum(self, document_id: UUID) -> str | None:
        async with self._sessions() as session:
            existing = await session.get(IndexedDocument, document_id)
            return existing.checksum if existing else None

    async def list_chunks(self, document_id: UUID, offset: int, limit: int) -> ChunkPage:
        """CF-28: chunk theo thứ tự trong tài liệu. Tài liệu chưa lập chỉ mục → trang rỗng."""
        async with self._sessions() as session:
            total = await session.scalar(select(func.count()).where(Chunk.document_id == document_id))
            blocked = await session.scalar(
                select(func.count()).where(
                    Chunk.document_id == document_id, Chunk.injection_status == InjectionStatus.BLOCKED.value
                )
            )
            rows = await session.scalars(
                select(Chunk)
                .where(Chunk.document_id == document_id)
                .order_by(Chunk.ordinal)
                .offset(offset)
                .limit(limit)
            )
            chunks = [
                ChunkView(
                    ordinal=c.ordinal,
                    content=c.content,
                    context_header=c.context_header,
                    heading_path=c.heading_path,
                    page=c.page,
                    token_count=c.token_count,
                    overlap_chars=c.overlap_chars,
                    injection_status=c.injection_status,
                    injection_rules=list(c.metadata_.get("injection", {}).get("rules", [])),
                )
                for c in rows
            ]
        return ChunkPage(total=total or 0, chunks=chunks, blocked_count=blocked or 0)

    async def delete_document(self, document_id: UUID) -> bool:
        async with self._sessions() as session, session.begin():
            existing = await session.get(IndexedDocument, document_id)
            if existing is None:
                return False
            collection = existing.collection_name
            await session.delete(existing)  # chunks xoá theo ON DELETE CASCADE
        await self._store.delete_document(collection, document_id)
        return True


def _injection_metadata(verdict: InjectionVerdict) -> dict[str, Any]:
    if not verdict.rules:
        return {}
    return {"injection": {"score": verdict.score, "rules": list(verdict.rules)}}
