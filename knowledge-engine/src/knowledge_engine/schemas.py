"""Wire contracts (camelCase JSON) shared with platform-api.

Source of truth: chatbot-docs/architecture/07-api-contracts.md — keep in sync.
"""

from datetime import date
from enum import StrEnum
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel


class CamelModel(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, extra="ignore")

    def to_wire(self) -> dict[str, object]:
        return self.model_dump(by_alias=True, mode="json")


class ProviderType(StrEnum):
    OPENAI_COMPATIBLE = "OPENAI_COMPATIBLE"
    ANTHROPIC = "ANTHROPIC"
    MOCK = "MOCK"


class ProviderSpec(CamelModel):
    type: ProviderType
    base_url: str | None = None
    api_key: str | None = Field(default=None, repr=False)
    extra_headers: dict[str, str] = Field(default_factory=dict)


class EmbeddingSpec(CamelModel):
    provider: ProviderSpec
    model: str = Field(min_length=1)
    dimensions: int = Field(gt=0, le=16384)


class LlmSpec(CamelModel):
    provider: ProviderSpec
    model: str = Field(min_length=1)
    temperature: float | None = Field(default=None, ge=0, le=2)
    max_tokens: int = Field(default=2048, gt=0, le=128_000)
    reasoning_effort: str | None = None


class RerankSpec(CamelModel):
    provider: ProviderSpec
    model: str = Field(min_length=1)


class AnswerMode(StrEnum):
    STRICT = "STRICT"
    BALANCED = "BALANCED"


class AssistantSpec(CamelModel):
    name: str = "Trợ lý"
    system_prompt: str = ""
    answer_mode: AnswerMode = AnswerMode.STRICT
    fallback_message: str = "Xin lỗi, tài liệu hiện có chưa đề cập đến nội dung này."


class HistoryMessage(CamelModel):
    role: Literal["user", "assistant"]
    content: str


class KnowledgeBaseRef(CamelModel):
    id: UUID
    embedding: EmbeddingSpec


class DocumentFilter(CamelModel):
    """CF-24: `tags`, `doc_types` any-of (AND giữa hai nhóm); `effective_on`: chỉ tài liệu còn hiệu lực vào ngày này
    (platform tính theo UTC; tài liệu không có ngày = luôn hiệu lực)."""

    tags: list[str] = Field(default_factory=list, max_length=50)
    doc_types: list[str] = Field(default_factory=list, max_length=50)
    effective_on: date | None = None


class DocumentMetadata(CamelModel):
    """CF-24: metadata tài liệu (bản gốc ở platform-api). `version` tăng mỗi lần sửa; 0 = chưa từng đặt."""

    doc_type: str | None = None
    tags: list[str] = Field(default_factory=list)
    effective_from: date | None = None
    effective_to: date | None = None
    version: int = Field(default=0, ge=0)


class DocumentMetadataSpec(DocumentMetadata):
    """CF-24: `GET /internal/v1/documents/{id}/metadata` — bản mới nhất cho job `document_metadata`."""

    document_id: UUID
    workspace_id: UUID
    knowledge_base_id: UUID


class RetrievalSpec(CamelModel):
    top_k: int = Field(default=6, ge=1, le=20)
    candidate_k: int = Field(default=30, ge=5, le=100)
    score_threshold: float = Field(default=0.3, ge=0, le=1)
    neighbor_window: int = Field(default=1, ge=0, le=3)
    rerank: RerankSpec | None = None
    # CF-24: lọc tài liệu khi truy xuất — None (hoặc rỗng) = không lọc, truy vấn y hệt trước.
    document_filter: DocumentFilter | None = None


class ChatRequest(CamelModel):
    run_id: UUID
    workspace_id: UUID
    query: str = Field(min_length=1, max_length=8000)
    history: list[HistoryMessage] = Field(default_factory=list)
    assistant: AssistantSpec
    llm: LlmSpec
    knowledge_bases: list[KnowledgeBaseRef] = Field(default_factory=list)
    retrieval: RetrievalSpec = Field(default_factory=RetrievalSpec)
    # CF-13: provider dự phòng — dùng khi `llm` lỗi/không phản hồi trước khi có token đầu tiên
    backup_llm: LlmSpec | None = None


class Source(CamelModel):
    index: int
    chunk_id: UUID
    document_id: UUID
    document_name: str
    page: int | None = None
    heading: str | None = None
    snippet: str
    score: float


class IngestionSpec(CamelModel):
    document_id: UUID
    workspace_id: UUID
    knowledge_base_id: UUID
    filename: str
    content_type: str | None = None
    sha256: str
    chunk_size: int = Field(default=500, ge=100, le=4000)
    chunk_overlap: int = Field(default=60, ge=0, le=1000)
    embedding: EmbeddingSpec
    # CF-24: platform cũ không gửi ⇒ rỗng, version 0.
    metadata: DocumentMetadata = Field(default_factory=DocumentMetadata)


class IngestionStatusUpdate(CamelModel):
    status: Literal["PROCESSING", "READY", "FAILED"]
    chunk_count: int | None = None
    error: str | None = None
    # CF-24: kèm READY — version metadata của spec đã dùng; platform đồng bộ lại nếu đã cũ.
    metadata_version: int | None = None


class ReembedSpec(CamelModel):
    """CF-23: một lần nhúng lại kho. `source` = embedding đang phục vụ (collection cũ), `target` = đích."""

    reembed_id: UUID
    knowledge_base_id: UUID
    workspace_id: UUID
    source: EmbeddingSpec
    target: EmbeddingSpec


class ReembedProgress(CamelModel):
    """CF-23: số tài liệu đã nhúng lại / tổng."""

    done: int = Field(ge=0)
    total: int = Field(ge=0)


class ReembedCompletion(CamelModel):
    """CF-23: báo hoàn tất → platform-api hoán đổi embedding của kho trong một transaction."""

    documents: int = Field(ge=0)
    chunks: int = Field(ge=0)


class ReembedFailure(CamelModel):
    error: str


class EmbeddingState(CamelModel):
    """CF-23: không gian embedding hiện tại của kho (không có secret) — dùng khi dọn point."""

    knowledge_base_id: UUID
    workspace_id: UUID
    model: str
    dimensions: int


class ProviderTestRequest(CamelModel):
    provider: ProviderSpec
    kind: Literal["chat", "embedding"]
    model: str = Field(min_length=1)
    dimensions: int | None = None


class ProviderTestResponse(CamelModel):
    ok: bool
    latency_ms: int
    message: str


class ProviderModelsRequest(CamelModel):
    provider: ProviderSpec


class ProviderModelsResponse(CamelModel):
    models: list[str]


class TitleRequest(CamelModel):
    """CF-18: đặt tiêu đề hội thoại từ lượt hỏi–đáp đầu tiên (dùng LLM chat của trợ lý)."""

    llm: LlmSpec
    question: str = Field(min_length=1, max_length=8000)
    answer: str = Field(default="", max_length=20_000)


class TitleResponse(CamelModel):
    title: str | None


class ChunkView(CamelModel):
    """CF-28: chunk đã lưu của một tài liệu (xem trước để debug ingest)."""

    ordinal: int
    content: str
    context_header: str
    heading_path: str | None
    page: int | None
    token_count: int
    overlap_chars: int
    # CF-41 (tuỳ chọn, client cũ bỏ qua): clean | injection_risk | blocked | unscanned + id luật đã khớp.
    injection_status: str = "unscanned"
    injection_rules: list[str] = Field(default_factory=list)


class ChunkPage(CamelModel):
    total: int
    chunks: list[ChunkView]
    blocked_count: int = 0
    """CF-41: số chunk `blocked` của cả tài liệu (không index, không vào ngữ cảnh)."""
