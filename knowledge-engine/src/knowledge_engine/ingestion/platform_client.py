"""Client for platform-api internal endpoints (`/internal/v1/**`, X-Service-Token)."""

from uuid import UUID

import httpx

from knowledge_engine.schemas import (
    DocumentMetadataSpec,
    EmbeddingState,
    IngestionSpec,
    IngestionStatusUpdate,
    ReembedCompletion,
    ReembedFailure,
    ReembedProgress,
    ReembedSpec,
)


class DocumentGoneError(Exception):
    """Document was deleted on the platform side after the job was queued."""


class KnowledgeBaseBusyError(Exception):
    """CF-23: knowledge base đang nhúng lại (409 `reembed_in_progress`) — job ingest là bản sao trễ, bỏ qua."""


class KnowledgeBaseGoneError(Exception):
    """CF-23: knowledge base đã bị xoá phía platform."""


class ReembedStaleError(Exception):
    """CF-23: lần nhúng lại đã bị huỷ/thay thế/kết thúc (409 `reembed_not_running`) — dừng, không ghi thêm."""


class PlatformClient:
    def __init__(self, base_url: str, service_token: str, http: httpx.AsyncClient) -> None:
        self._base = base_url.rstrip("/") + "/internal/v1"
        self._headers = {"X-Service-Token": service_token}
        self._http = http

    async def get_ingestion_spec(self, document_id: UUID) -> IngestionSpec:
        response = await self._http.get(f"{self._base}/documents/{document_id}/ingestion-spec", headers=self._headers)
        if response.status_code == 404:
            raise DocumentGoneError(str(document_id))
        if response.status_code == 409:
            raise KnowledgeBaseBusyError(str(document_id))
        response.raise_for_status()
        return IngestionSpec.model_validate(response.json())

    async def get_document_metadata(self, document_id: UUID) -> DocumentMetadataSpec | None:
        """CF-24: metadata mới nhất của tài liệu; `None` nếu tài liệu đã bị xoá."""
        response = await self._http.get(f"{self._base}/documents/{document_id}/metadata", headers=self._headers)
        if response.status_code == 404:
            return None
        response.raise_for_status()
        return DocumentMetadataSpec.model_validate(response.json())

    async def get_content(self, document_id: UUID, max_bytes: int) -> bytes:
        url = f"{self._base}/documents/{document_id}/content"
        async with self._http.stream("GET", url, headers=self._headers) as response:
            if response.status_code == 404:
                raise DocumentGoneError(str(document_id))
            response.raise_for_status()
            data = bytearray()
            async for part in response.aiter_bytes():
                data.extend(part)
                if len(data) > max_bytes:
                    raise ValueError(f"Tài liệu vượt quá giới hạn {max_bytes // (1024 * 1024)} MB")
            return bytes(data)

    async def report_status(self, document_id: UUID, update: IngestionStatusUpdate) -> None:
        response = await self._http.post(
            f"{self._base}/documents/{document_id}/ingestion-status",
            headers=self._headers,
            json=update.to_wire(),
        )
        if response.status_code == 404:
            raise DocumentGoneError(str(document_id))
        if response.status_code == 409:
            raise KnowledgeBaseBusyError(str(document_id))
        response.raise_for_status()

    # ------------------------------------------------------------------ CF-23: nhúng lại kho

    def _reembed_url(self, knowledge_base_id: UUID, reembed_id: UUID) -> str:
        return f"{self._base}/knowledge-bases/{knowledge_base_id}/reembeds/{reembed_id}"

    @staticmethod
    def _check_reembed(response: httpx.Response, knowledge_base_id: UUID) -> None:
        if response.status_code == 404:
            raise KnowledgeBaseGoneError(str(knowledge_base_id))
        if response.status_code == 409:
            raise ReembedStaleError(str(knowledge_base_id))
        response.raise_for_status()

    async def get_reembed_spec(self, knowledge_base_id: UUID, reembed_id: UUID) -> ReembedSpec:
        response = await self._http.get(self._reembed_url(knowledge_base_id, reembed_id), headers=self._headers)
        self._check_reembed(response, knowledge_base_id)
        return ReembedSpec.model_validate(response.json())

    async def report_reembed_progress(
        self, knowledge_base_id: UUID, reembed_id: UUID, progress: ReembedProgress
    ) -> None:
        response = await self._http.post(
            f"{self._reembed_url(knowledge_base_id, reembed_id)}/progress",
            headers=self._headers,
            json=progress.to_wire(),
        )
        self._check_reembed(response, knowledge_base_id)

    async def complete_reembed(self, knowledge_base_id: UUID, reembed_id: UUID, result: ReembedCompletion) -> None:
        response = await self._http.post(
            f"{self._reembed_url(knowledge_base_id, reembed_id)}/complete",
            headers=self._headers,
            json=result.to_wire(),
        )
        self._check_reembed(response, knowledge_base_id)

    async def fail_reembed(self, knowledge_base_id: UUID, reembed_id: UUID, failure: ReembedFailure) -> None:
        response = await self._http.post(
            f"{self._reembed_url(knowledge_base_id, reembed_id)}/failure",
            headers=self._headers,
            json=failure.to_wire(),
        )
        self._check_reembed(response, knowledge_base_id)

    async def get_embedding_state(self, knowledge_base_id: UUID) -> EmbeddingState | None:
        """Không gian embedding hiện tại của kho; `None` nếu kho đã bị xoá."""
        response = await self._http.get(
            f"{self._base}/knowledge-bases/{knowledge_base_id}/embedding", headers=self._headers
        )
        if response.status_code == 404:
            return None
        response.raise_for_status()
        return EmbeddingState.model_validate(response.json())
