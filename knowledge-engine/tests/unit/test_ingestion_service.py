"""IngestionService.process — status reporting and the delete-during-indexing race."""

import uuid
from typing import Any
from uuid import UUID

import pytest

from knowledge_engine.config import Settings
from knowledge_engine.ingestion.pipeline import IngestionError, IngestionResult, IngestionService
from knowledge_engine.ingestion.platform_client import DocumentGoneError
from knowledge_engine.schemas import (
    DocumentMetadata,
    EmbeddingSpec,
    IngestionSpec,
    IngestionStatusUpdate,
    ProviderSpec,
    ProviderType,
)


class FakePlatform:
    def __init__(self, gone_on: set[str] | None = None) -> None:
        self.reports: list[str] = []
        self.updates: list[IngestionStatusUpdate] = []
        self._gone_on = gone_on or set()

    async def get_ingestion_spec(self, document_id: UUID) -> Any:
        return IngestionSpec(
            document_id=document_id,
            workspace_id=uuid.uuid4(),
            knowledge_base_id=uuid.uuid4(),
            filename="a.md",
            sha256="x",
            embedding=EmbeddingSpec(provider=ProviderSpec(type=ProviderType.MOCK), model="m", dimensions=8),
            metadata=DocumentMetadata(tags=["a"], version=4),
        )

    async def report_status(self, document_id: UUID, update: IngestionStatusUpdate) -> None:
        self.reports.append(update.status)
        self.updates.append(update)
        if update.status in self._gone_on:
            raise DocumentGoneError(str(document_id))


def make_service(platform: FakePlatform) -> IngestionService:
    return IngestionService(platform, None, None, None, Settings())  # type: ignore[arg-type]


async def test_reports_processing_then_ready(monkeypatch: pytest.MonkeyPatch) -> None:
    platform = FakePlatform()
    service = make_service(platform)
    doc = uuid.uuid4()

    async def ingest(spec: Any) -> IngestionResult:
        return IngestionResult(doc, 3)

    monkeypatch.setattr(service, "_ingest", ingest)

    result = await service.process(doc)

    assert result is not None and result.chunk_count == 3
    assert platform.reports == ["PROCESSING", "READY"]
    # CF-24: READY mang version metadata của spec đã dùng (platform đồng bộ lại nếu đã cũ).
    assert platform.updates[-1].metadata_version == 4
    assert platform.updates[-1].to_wire()["metadataVersion"] == 4


async def test_document_deleted_during_indexing_cleans_up(monkeypatch: pytest.MonkeyPatch) -> None:
    platform = FakePlatform(gone_on={"READY"})
    service = make_service(platform)
    doc = uuid.uuid4()
    deleted: list[UUID] = []

    async def ingest(spec: Any) -> IngestionResult:
        return IngestionResult(doc, 5)

    async def delete_document(document_id: UUID) -> bool:
        deleted.append(document_id)
        return True

    monkeypatch.setattr(service, "_ingest", ingest)
    monkeypatch.setattr(service, "delete_document", delete_document)

    assert await service.process(doc) is None
    assert deleted == [doc]


async def test_expected_failure_is_reported_as_failed(monkeypatch: pytest.MonkeyPatch) -> None:
    platform = FakePlatform()
    service = make_service(platform)

    async def ingest(spec: Any) -> IngestionResult:
        raise IngestionError("Tài liệu không có nội dung")

    monkeypatch.setattr(service, "_ingest", ingest)

    assert await service.process(uuid.uuid4()) is None
    assert platform.reports == ["PROCESSING", "FAILED"]
