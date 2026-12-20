"""CF-24: đồng bộ metadata tài liệu (job `document_metadata`) sang `indexed_documents` + payload Qdrant.

Mô hình nhất quán (07-api-contracts § Job Redis, plan/tasks/CF-24):

1. Giữ khoá advisory theo kho (cùng khoá với nhúng lại/dọn point CF-23) ⇒ không chen vào giữa một lần nhúng lại.
2. Lấy metadata **mới nhất** từ platform-api (job chỉ chứa id ⇒ job trùng/đến trễ vô hại; 404 ⇒ tài liệu đã xoá).
3. `SELECT … FOR UPDATE` hàng `indexed_documents`: chưa có ⇒ tài liệu chưa index xong (ingest mang metadata theo spec);
   version đã lưu > version vừa đọc ⇒ job cũ, bỏ; ngược lại cập nhật hàng và `set_payload` **trước khi commit** — hai
   job chồng nhau không thể ghi payload cũ đè payload mới.
"""

from dataclasses import dataclass
from typing import Protocol
from uuid import UUID

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from knowledge_engine.ingestion.reembed import KnowledgeBaseLocks
from knowledge_engine.logging import get_logger
from knowledge_engine.models import IndexedDocument
from knowledge_engine.retrieval.doc_filter import DocumentAttributes
from knowledge_engine.schemas import DocumentMetadataSpec

log = get_logger(__name__)


class MetadataSource(Protocol):
    async def get_document_metadata(self, document_id: UUID) -> DocumentMetadataSpec | None: ...


class PayloadWriter(Protocol):
    async def set_document_attributes(
        self,
        name: str,
        workspace_id: UUID,
        knowledge_base_id: UUID,
        document_id: UUID,
        attributes: DocumentAttributes,
    ) -> None: ...


@dataclass(slots=True)
class MetadataSyncResult:
    outcome: str
    """`synced` · `not_indexed` · `stale` · `gone` · `scope_mismatch`."""
    version: int | None = None


class MetadataSyncService:
    def __init__(
        self,
        platform: MetadataSource,
        sessions: async_sessionmaker[AsyncSession],
        store: PayloadWriter,
        locks: KnowledgeBaseLocks,
    ) -> None:
        self._platform = platform
        self._sessions = sessions
        self._store = store
        self._locks = locks

    async def sync(self, document_id: UUID, knowledge_base_id: UUID) -> MetadataSyncResult:
        doc = str(document_id)
        async with self._locks.hold(knowledge_base_id):
            spec = await self._platform.get_document_metadata(document_id)
            if spec is None:
                log.info("metadata.document_gone", document_id=doc)
                return MetadataSyncResult("gone")
            if spec.knowledge_base_id != knowledge_base_id:
                log.warning("metadata.knowledge_base_mismatch", document_id=doc)
                return MetadataSyncResult("scope_mismatch")
            attributes = DocumentAttributes.from_metadata(spec)
            async with self._sessions() as session, session.begin():
                row = await session.scalar(
                    select(IndexedDocument)
                    .where(
                        IndexedDocument.document_id == document_id,
                        IndexedDocument.workspace_id == spec.workspace_id,
                        IndexedDocument.knowledge_base_id == spec.knowledge_base_id,
                    )
                    .with_for_update()
                )
                if row is None:
                    log.info("metadata.not_indexed", document_id=doc, version=spec.version)
                    return MetadataSyncResult("not_indexed", spec.version)
                if row.metadata_version > spec.version:
                    log.info("metadata.stale_job", document_id=doc, stored=row.metadata_version, got=spec.version)
                    return MetadataSyncResult("stale", row.metadata_version)
                row.doc_type = attributes.doc_type
                row.tags = list(attributes.tags)
                row.effective_from = attributes.effective_from
                row.effective_to = attributes.effective_to
                row.metadata_version = spec.version
                await session.flush()
                # Ghi payload khi còn giữ khoá hàng (trước commit). Lỗi Qdrant ⇒ rollback, job được thử lại.
                await self._store.set_document_attributes(
                    row.collection_name, spec.workspace_id, spec.knowledge_base_id, document_id, attributes
                )
        log.info("metadata.synced", document_id=doc, version=spec.version)
        return MetadataSyncResult("synced", spec.version)
