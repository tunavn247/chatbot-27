"""Qdrant access. One collection per embedding space (model + dimensions); tenants isolated by payload filter."""

import re
from dataclasses import dataclass
from uuid import UUID

from qdrant_client import AsyncQdrantClient, models

from knowledge_engine.retrieval.doc_filter import (
    EMPTY_ATTRIBUTES,
    PAYLOAD_INTEGER_FIELDS,
    PAYLOAD_KEYWORD_FIELDS,
    ActiveFilter,
    DocumentAttributes,
    qdrant_conditions,
)

DENSE = "dense"
SPARSE = "sparse"


def collection_name(model: str, dimensions: int) -> str:
    slug = re.sub(r"[^a-z0-9]+", "_", model.lower()).strip("_")[:80] or "model"
    return f"chunks__{slug}__{dimensions}"


@dataclass(slots=True)
class PointInput:
    id: UUID
    dense: list[float]
    sparse_indices: list[int]
    sparse_values: list[float]
    workspace_id: UUID
    knowledge_base_id: UUID
    document_id: UUID
    ordinal: int
    attributes: DocumentAttributes = EMPTY_ATTRIBUTES
    """CF-24: metadata tài liệu chép vào payload (để lọc)."""


@dataclass(slots=True)
class Hit:
    id: UUID
    score: float


class VectorStore:
    def __init__(self, client: AsyncQdrantClient) -> None:
        self._client = client
        self._known: set[str] = set()

    async def ensure_collection(self, name: str, dimensions: int) -> None:
        if name in self._known:
            return
        if not await self._client.collection_exists(name):
            await self._client.create_collection(
                collection_name=name,
                vectors_config={DENSE: models.VectorParams(size=dimensions, distance=models.Distance.COSINE)},
                sparse_vectors_config={SPARSE: models.SparseVectorParams(modifier=models.Modifier.IDF)},
            )
            await self._client.create_payload_index(
                name,
                "knowledge_base_id",
                field_schema=models.KeywordIndexParams(type=models.KeywordIndexType.KEYWORD, is_tenant=True),
            )
            for field in ("workspace_id", "document_id"):
                await self._client.create_payload_index(name, field, field_schema=models.PayloadSchemaType.KEYWORD)
        await self._ensure_metadata_indexes(name)
        self._known.add(name)

    async def _ensure_metadata_indexes(self, name: str) -> None:
        """CF-24: index payload cho bộ lọc tài liệu — bổ sung cả cho collection tạo trước CF-24 (thiếu index vẫn lọc
        đúng, chỉ chậm hơn)."""
        info = await self._client.get_collection(name)
        existing = set((info.payload_schema or {}).keys())
        for field in PAYLOAD_KEYWORD_FIELDS:
            if field not in existing:
                await self._client.create_payload_index(name, field, field_schema=models.PayloadSchemaType.KEYWORD)
        for field in PAYLOAD_INTEGER_FIELDS:
            if field not in existing:
                await self._client.create_payload_index(name, field, field_schema=models.PayloadSchemaType.INTEGER)

    async def exists(self, name: str) -> bool:
        if name in self._known:
            return True
        return await self._client.collection_exists(name)

    async def upsert(self, name: str, points: list[PointInput], batch_size: int = 256) -> None:
        for start in range(0, len(points), batch_size):
            batch = [
                models.PointStruct(
                    id=str(p.id),
                    vector={
                        DENSE: p.dense,
                        SPARSE: models.SparseVector(indices=p.sparse_indices, values=p.sparse_values),
                    },
                    payload={
                        "workspace_id": str(p.workspace_id),
                        "knowledge_base_id": str(p.knowledge_base_id),
                        "document_id": str(p.document_id),
                        "ordinal": p.ordinal,
                        **p.attributes.payload(),
                    },
                )
                for p in points[start : start + batch_size]
            ]
            await self._client.upsert(collection_name=name, points=batch, wait=True)

    async def delete_document(self, name: str, document_id: UUID) -> None:
        if not await self.exists(name):
            return
        await self._client.delete(
            collection_name=name,
            points_selector=models.FilterSelector(
                filter=models.Filter(
                    must=[models.FieldCondition(key="document_id", match=models.MatchValue(value=str(document_id)))]
                )
            ),
            wait=True,
        )

    async def delete_knowledge_base(self, name: str, workspace_id: UUID, knowledge_base_id: UUID) -> None:
        """CF-23: xoá mọi point của một kho trong collection `name` (lọc cả workspace lẫn kho)."""
        if not await self.exists(name):
            return
        await self._client.delete(
            collection_name=name,
            points_selector=models.FilterSelector(filter=self._scope(workspace_id, [knowledge_base_id])),
            wait=True,
        )

    async def set_document_attributes(
        self,
        name: str,
        workspace_id: UUID,
        knowledge_base_id: UUID,
        document_id: UUID,
        attributes: DocumentAttributes,
    ) -> None:
        """CF-24: ghi đè metadata trên mọi point của tài liệu (lọc cả workspace + kho)."""
        if not await self.exists(name):
            return
        await self._client.set_payload(
            collection_name=name,
            payload=attributes.payload(),
            points=models.FilterSelector(
                filter=models.Filter(
                    must=[
                        models.FieldCondition(key="workspace_id", match=models.MatchValue(value=str(workspace_id))),
                        models.FieldCondition(
                            key="knowledge_base_id", match=models.MatchValue(value=str(knowledge_base_id))
                        ),
                        models.FieldCondition(key="document_id", match=models.MatchValue(value=str(document_id))),
                    ]
                )
            ),
            wait=True,
        )

    @staticmethod
    def _scope(workspace_id: UUID, kb_ids: list[UUID], doc_filter: ActiveFilter | None = None) -> models.Filter:
        """Phạm vi tenant (workspace + kho) + CF-24 bộ lọc tài liệu (None ⇒ không thêm điều kiện nào)."""
        return models.Filter(
            must=[
                models.FieldCondition(key="workspace_id", match=models.MatchValue(value=str(workspace_id))),
                models.FieldCondition(key="knowledge_base_id", match=models.MatchAny(any=[str(k) for k in kb_ids])),
                *qdrant_conditions(doc_filter),
            ]
        )

    async def search_dense(
        self,
        name: str,
        vector: list[float],
        workspace_id: UUID,
        kb_ids: list[UUID],
        limit: int,
        doc_filter: ActiveFilter | None = None,
    ) -> list[Hit]:
        response = await self._client.query_points(
            collection_name=name,
            query=vector,
            using=DENSE,
            query_filter=self._scope(workspace_id, kb_ids, doc_filter),
            limit=limit,
            with_payload=False,
        )
        return [Hit(UUID(str(p.id)), float(p.score)) for p in response.points]

    async def search_sparse(
        self,
        name: str,
        indices: list[int],
        values: list[float],
        workspace_id: UUID,
        kb_ids: list[UUID],
        limit: int,
        doc_filter: ActiveFilter | None = None,
    ) -> list[Hit]:
        if not indices:
            return []
        response = await self._client.query_points(
            collection_name=name,
            query=models.SparseVector(indices=indices, values=values),
            using=SPARSE,
            query_filter=self._scope(workspace_id, kb_ids, doc_filter),
            limit=limit,
            with_payload=False,
        )
        return [Hit(UUID(str(p.id)), float(p.score)) for p in response.points]
