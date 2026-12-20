"""CF-23 (FR-25): nhúng lại toàn bộ kho sang không gian embedding mới, zero-downtime.

Luồng một lần nhúng lại (job `type=reembed`), giữ khoá theo kho suốt quá trình:

1. lấy `ReembedSpec` từ platform-api (409 = đã huỷ/thay thế → bỏ qua);
2. đọc chunk đã lưu ở bảng `chunks` (không parse/tải lại tệp; bỏ chunk `blocked` — CF-41), embed đúng chuỗi
   ingestion đã embed (`context_header` + nội dung) bằng spec đích, dense + sparse, upsert theo lô vào collection đích
   (point id = chunk id ⇒ chạy lại an toàn). Collection đích được xoá sạch point của kho trước (chạy lại từ đầu, không
   sót point mồ côi của lần chạy dở);
3. báo tiến độ sau mỗi tài liệu (409/404 giữa chừng = bị huỷ → dừng; job `purge_embedding` của platform dọn phần dở);
4. báo hoàn tất → platform hoán đổi embedding của kho trong một transaction → engine dời `collection_name` và xoá point
   của kho ở collection cũ (platform cũng đẩy job `purge_embedding` làm lưới an toàn nếu bước này hỏng).

Job `purge_embedding` (huỷ / sau hoán đổi / chuyển ngay / xoá kho): dưới cùng khoá, hỏi platform không gian hiện tại;
chỉ xoá point của kho ở collection được chỉ định khi đó **không** phải collection hiện tại (kho đã bị xoá ⇒ xoá luôn).
Khoá theo kho bảo đảm không lệnh xoá nào chen vào giữa một lần nhúng lại đang ghi.

Chat không bị gián đoạn: retriever dùng embedding trong `KnowledgeBaseRef` (do platform gửi) — vẫn là không gian cũ
cho tới khi hoán đổi.
"""

import asyncio
import hashlib
import time
from collections.abc import AsyncIterator, Awaitable, Callable
from contextlib import AbstractAsyncContextManager, asynccontextmanager
from dataclasses import dataclass
from typing import Protocol
from uuid import UUID

from sqlalchemy import select, text, update
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession, async_sessionmaker

from knowledge_engine.config import Settings
from knowledge_engine.ingestion.injection import InjectionStatus
from knowledge_engine.ingestion.platform_client import KnowledgeBaseGoneError, PlatformClient, ReembedStaleError
from knowledge_engine.logging import get_logger
from knowledge_engine.models import Chunk, IndexedDocument
from knowledge_engine.providers.base import EmbeddingModel, ProviderError
from knowledge_engine.providers.factory import ProviderFactory
from knowledge_engine.retrieval.doc_filter import EMPTY_ATTRIBUTES, DocumentAttributes
from knowledge_engine.retrieval.sparse import sparse_vector
from knowledge_engine.retrieval.vector_store import PointInput, VectorStore, collection_name
from knowledge_engine.schemas import ReembedCompletion, ReembedFailure, ReembedProgress, ReembedSpec

log = get_logger(__name__)

Heartbeat = Callable[[], Awaitable[None]]
"""Gọi định kỳ khi đang chạy lâu — consumer dùng để giữ message khỏi bị XAUTOCLAIM (XCLAIM JUSTID)."""

# Tài liệu lớn: báo tiến độ giữa chừng (giữ `reembed_updated_at` mới để platform không coi là kẹt) mỗi ngần này giây.
PROGRESS_INTERVAL_SECONDS = 30.0


async def _no_heartbeat() -> None:
    return None


@dataclass(slots=True, frozen=True)
class StoredChunk:
    id: UUID
    document_id: UUID
    ordinal: int
    text: str
    """Chuỗi đã embed lúc ingest: `context_header` + "\\n\\n" + nội dung."""
    attributes: DocumentAttributes = EMPTY_ATTRIBUTES
    """CF-24: metadata của tài liệu (từ `indexed_documents`) — ghi cùng payload như lúc ingest."""


class ChunkSource(Protocol):
    async def list_documents(self, workspace_id: UUID, knowledge_base_id: UUID) -> list[UUID]: ...

    async def load_chunks(self, workspace_id: UUID, knowledge_base_id: UUID, document_id: UUID) -> list[StoredChunk]:
        """Chunk được index (không `blocked`), theo ordinal."""
        ...

    async def set_collection(self, workspace_id: UUID, knowledge_base_id: UUID, collection: str) -> int: ...


class SqlChunkSource:
    """Đọc từ DB `knowledge` — luôn lọc workspace + kho."""

    def __init__(self, sessions: async_sessionmaker[AsyncSession]) -> None:
        self._sessions = sessions

    async def list_documents(self, workspace_id: UUID, knowledge_base_id: UUID) -> list[UUID]:
        async with self._sessions() as session:
            rows = await session.scalars(
                select(IndexedDocument.document_id)
                .where(
                    IndexedDocument.workspace_id == workspace_id,
                    IndexedDocument.knowledge_base_id == knowledge_base_id,
                )
                .order_by(IndexedDocument.document_id)
            )
            return list(rows)

    async def load_chunks(self, workspace_id: UUID, knowledge_base_id: UUID, document_id: UUID) -> list[StoredChunk]:
        async with self._sessions() as session:
            rows = await session.execute(
                select(
                    Chunk.id,
                    Chunk.document_id,
                    Chunk.ordinal,
                    Chunk.context_header,
                    Chunk.content,
                    IndexedDocument.doc_type,
                    IndexedDocument.tags,
                    IndexedDocument.effective_from,
                    IndexedDocument.effective_to,
                )
                .join(IndexedDocument, IndexedDocument.document_id == Chunk.document_id)
                .where(
                    Chunk.document_id == document_id,
                    Chunk.workspace_id == workspace_id,
                    Chunk.knowledge_base_id == knowledge_base_id,
                    Chunk.injection_status != InjectionStatus.BLOCKED.value,  # CF-41: không bao giờ có point
                )
                .order_by(Chunk.ordinal)
            )
            return [
                StoredChunk(
                    id=r.id,
                    document_id=r.document_id,
                    ordinal=r.ordinal,
                    text=f"{r.context_header}\n\n{r.content}",
                    attributes=DocumentAttributes.from_row(r),
                )
                for r in rows
            ]

    async def set_collection(self, workspace_id: UUID, knowledge_base_id: UUID, collection: str) -> int:
        async with self._sessions() as session, session.begin():
            result = await session.execute(
                update(IndexedDocument)
                .where(
                    IndexedDocument.workspace_id == workspace_id,
                    IndexedDocument.knowledge_base_id == knowledge_base_id,
                    IndexedDocument.collection_name != collection,
                )
                .values(collection_name=collection)
            )
            return int(getattr(result, "rowcount", 0) or 0)


class LockBusyError(Exception):
    """Không lấy được khoá của kho trong thời gian chờ — message không ACK, được thử lại sau."""


class KnowledgeBaseLocks(Protocol):
    def hold(self, knowledge_base_id: UUID) -> AbstractAsyncContextManager[None]: ...


def lock_key(knowledge_base_id: UUID) -> int:
    """Khoá advisory 64-bit (có dấu) riêng cho nhúng lại theo kho."""
    digest = hashlib.blake2b(b"cf23-reembed:" + knowledge_base_id.bytes, digest_size=8).digest()
    return int.from_bytes(digest, "big", signed=True)


class PgAdvisoryLocks:
    """`pg_try_advisory_xact_lock` trên một kết nối riêng giữ transaction mở suốt job ⇒ worker chết = khoá tự nhả."""

    def __init__(self, engine: AsyncEngine, wait_seconds: float, poll_seconds: float = 2.0) -> None:
        self._engine = engine
        self._wait = wait_seconds
        self._poll = poll_seconds

    @asynccontextmanager
    async def hold(self, knowledge_base_id: UUID) -> AsyncIterator[None]:
        key = lock_key(knowledge_base_id)
        async with self._engine.connect() as conn:
            transaction = await conn.begin()
            try:
                deadline = time.monotonic() + self._wait
                while not await conn.scalar(text("SELECT pg_try_advisory_xact_lock(:key)"), {"key": key}):
                    if time.monotonic() >= deadline:
                        raise LockBusyError(str(knowledge_base_id))
                    await asyncio.sleep(self._poll)
                yield
            finally:
                await transaction.rollback()


@dataclass(slots=True)
class ReembedOutcome:
    knowledge_base_id: UUID
    documents: int
    chunks: int
    source_collection: str
    target_collection: str


class ReembedService:
    def __init__(
        self,
        platform: PlatformClient,
        chunks: ChunkSource,
        store: VectorStore,
        providers: ProviderFactory,
        locks: KnowledgeBaseLocks,
        settings: Settings,
    ) -> None:
        self._platform = platform
        self._chunks = chunks
        self._store = store
        self._providers = providers
        self._locks = locks
        self._settings = settings

    async def run(
        self, knowledge_base_id: UUID, reembed_id: UUID, heartbeat: Heartbeat | None = None
    ) -> ReembedOutcome | None:
        """Chạy một lần nhúng lại. `None` = bỏ qua/huỷ/lỗi đã báo. Lỗi hạ tầng bất ngờ được ném lại (thử lại sau)."""

        beat = heartbeat or _no_heartbeat
        kb = str(knowledge_base_id)
        async with self._locks.hold(knowledge_base_id):
            try:
                spec = await self._platform.get_reembed_spec(knowledge_base_id, reembed_id)
            except KnowledgeBaseGoneError, ReembedStaleError:
                log.info("reembed.skipped_not_running", knowledge_base_id=kb, reembed_id=str(reembed_id))
                return None
            try:
                outcome = await self._reembed(spec, beat)
            except KnowledgeBaseGoneError, ReembedStaleError:
                # Bị huỷ/thay thế giữa chừng: dừng ngay; job purge_embedding của platform dọn point dở dang.
                log.info("reembed.cancelled", knowledge_base_id=kb, reembed_id=str(reembed_id))
                return None
            except (ProviderError, ValueError) as exc:
                message = exc.message if isinstance(exc, ProviderError) else str(exc)
                log.warning("reembed.failed", knowledge_base_id=kb, error=message)
                await self._report_failure(knowledge_base_id, reembed_id, message)
                return None
            await self._cleanup_source(spec, outcome)
        log.info(
            "reembed.completed",
            knowledge_base_id=kb,
            documents=outcome.documents,
            chunks=outcome.chunks,
            collection=outcome.target_collection,
        )
        return outcome

    async def _reembed(self, spec: ReembedSpec, beat: Heartbeat) -> ReembedOutcome:
        ws, kb, rid = spec.workspace_id, spec.knowledge_base_id, spec.reembed_id
        source = collection_name(spec.source.model, spec.source.dimensions)
        target = collection_name(spec.target.model, spec.target.dimensions)
        documents = await self._chunks.list_documents(ws, kb)
        total = len(documents)
        await self._platform.report_reembed_progress(kb, rid, ReembedProgress(done=0, total=total))

        await self._store.ensure_collection(target, spec.target.dimensions)
        if target != source:
            # Chạy lại từ đầu: bỏ point của lần chạy dở trước (kể cả của tài liệu đã bị xoá sau đó).
            await self._store.delete_knowledge_base(target, ws, kb)
        embedder = self._providers.embedding(spec.target)
        batch_size = max(1, self._settings.embedding_batch_size)
        written = 0
        last_report = time.monotonic()
        for done, document_id in enumerate(documents, start=1):
            chunks = await self._chunks.load_chunks(ws, kb, document_id)
            for start in range(0, len(chunks), batch_size):
                written += await self._write_batch(spec, target, embedder, chunks[start : start + batch_size])
                await beat()
                if time.monotonic() - last_report >= PROGRESS_INTERVAL_SECONDS:
                    await self._platform.report_reembed_progress(kb, rid, ReembedProgress(done=done - 1, total=total))
                    last_report = time.monotonic()
            await self._platform.report_reembed_progress(kb, rid, ReembedProgress(done=done, total=total))
            last_report = time.monotonic()
            await beat()

        await self._platform.complete_reembed(kb, rid, ReembedCompletion(documents=total, chunks=written))
        return ReembedOutcome(kb, total, written, source, target)

    async def _write_batch(
        self, spec: ReembedSpec, target: str, embedder: EmbeddingModel, batch: list[StoredChunk]
    ) -> int:
        vectors = await embedder.embed([c.text for c in batch])
        if len(vectors) != len(batch):
            raise ValueError("Provider trả về số embedding không khớp số đoạn")
        points = []
        for chunk, vector in zip(batch, vectors, strict=True):
            indices, values = sparse_vector(chunk.text)
            points.append(
                PointInput(
                    id=chunk.id,
                    dense=vector,
                    sparse_indices=indices,
                    sparse_values=values,
                    workspace_id=spec.workspace_id,
                    knowledge_base_id=spec.knowledge_base_id,
                    document_id=chunk.document_id,
                    ordinal=chunk.ordinal,
                    attributes=chunk.attributes,
                )
            )
        await self._store.upsert(target, points)
        return len(points)

    async def _cleanup_source(self, spec: ReembedSpec, outcome: ReembedOutcome) -> None:
        """Sau hoán đổi (vẫn giữ khoá): trỏ `indexed_documents` sang collection mới, xoá point cũ. Lỗi ở đây không làm
        hỏng kho — job `purge_embedding` của platform làm lại."""
        try:
            await self._chunks.set_collection(spec.workspace_id, spec.knowledge_base_id, outcome.target_collection)
            if outcome.source_collection != outcome.target_collection:
                await self._store.delete_knowledge_base(
                    outcome.source_collection, spec.workspace_id, spec.knowledge_base_id
                )
        except Exception:
            log.exception("reembed.cleanup_failed", knowledge_base_id=str(spec.knowledge_base_id))

    async def _report_failure(self, knowledge_base_id: UUID, reembed_id: UUID, message: str) -> bool:
        """Best effort. True nếu platform đã ghi FAILED (hoặc lần chạy/kho không còn)."""
        try:
            await self._platform.fail_reembed(knowledge_base_id, reembed_id, ReembedFailure(error=message[:1000]))
            return True
        except KnowledgeBaseGoneError, ReembedStaleError:
            return True
        except Exception:
            log.exception("reembed.failure_report_failed", knowledge_base_id=str(knowledge_base_id))
            return False

    async def mark_failed(self, knowledge_base_id: UUID, reembed_id: UUID, message: str) -> bool:
        """Đường dead-letter: bỏ cuộc với lần nhúng lại liên tục làm worker sập."""
        return await self._report_failure(knowledge_base_id, reembed_id, message)

    async def purge(self, knowledge_base_id: UUID, workspace_id: UUID, model: str, dimensions: int) -> bool:
        """Xoá point của kho ở collection của không gian (`model`, `dimensions`) nếu đó không phải không gian hiện tại.
        Trả True nếu đã xoá."""

        collection = collection_name(model, dimensions)
        kb = str(knowledge_base_id)
        async with self._locks.hold(knowledge_base_id):
            state = await self._platform.get_embedding_state(knowledge_base_id)
            if state is None:
                await self._store.delete_knowledge_base(collection, workspace_id, knowledge_base_id)
                log.info("reembed.purged", knowledge_base_id=kb, collection=collection, reason="knowledge_base_gone")
                return True
            if state.workspace_id != workspace_id:
                log.warning("reembed.purge_workspace_mismatch", knowledge_base_id=kb)
                return False
            current = collection_name(state.model, state.dimensions)
            await self._chunks.set_collection(workspace_id, knowledge_base_id, current)
            if collection == current:
                log.info("reembed.purge_skipped_current", knowledge_base_id=kb, collection=collection)
                return False
            await self._store.delete_knowledge_base(collection, workspace_id, knowledge_base_id)
            log.info("reembed.purged", knowledge_base_id=kb, collection=collection)
            return True
