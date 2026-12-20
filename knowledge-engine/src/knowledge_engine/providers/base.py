"""Provider-neutral interfaces. Business logic depends only on these, never on a vendor SDK."""

from collections.abc import AsyncIterator
from dataclasses import dataclass, field
from typing import Literal, Protocol

Role = Literal["user", "assistant"]


@dataclass(slots=True)
class ChatMessage:
    role: Role
    content: str


@dataclass(slots=True)
class ChatParams:
    model: str
    temperature: float | None = None
    max_tokens: int = 2048
    reasoning_effort: str | None = None


@dataclass(slots=True)
class Usage:
    input_tokens: int | None = None
    output_tokens: int | None = None


@dataclass(slots=True)
class ChatChunk:
    """A streamed piece of output. The final chunk usually carries `usage` and `finish_reason`."""

    delta: str = ""
    usage: Usage | None = None
    finish_reason: str | None = None


@dataclass(slots=True)
class ChatResult:
    text: str
    usage: Usage = field(default_factory=Usage)
    finish_reason: str | None = None


class ProviderError(Exception):
    """Normalised provider failure. `code` is part of the SSE `error` contract."""

    def __init__(self, code: str, message: str, *, retryable: bool = False, status: int | None = None) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.retryable = retryable
        self.status = status


def error_from_status(status: int, detail: str) -> ProviderError:
    detail = detail.strip()[:500] or f"HTTP {status}"
    if status in (401, 403):
        return ProviderError("provider_auth", f"Xác thực provider thất bại: {detail}", status=status)
    if status == 429:
        return ProviderError(
            "provider_rate_limit", f"Provider giới hạn tần suất: {detail}", retryable=True, status=status
        )
    if status >= 500:
        return ProviderError("provider_unavailable", f"Provider lỗi máy chủ: {detail}", retryable=True, status=status)
    return ProviderError("provider_bad_request", f"Provider từ chối yêu cầu: {detail}", status=status)


class ChatModel(Protocol):
    def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]: ...

    async def list_models(self) -> list[str]: ...


class EmbeddingModel(Protocol):
    async def embed(self, texts: list[str]) -> list[list[float]]: ...


class RerankModel(Protocol):
    async def rerank(self, query: str, documents: list[str], top_n: int) -> list[tuple[int, float]]:
        """Return (document index, relevance score in [0,1]) sorted by score desc."""
        ...


async def complete(model: ChatModel, system: str, messages: list[ChatMessage], params: ChatParams) -> ChatResult:
    """Collect a full (non-streaming) result from a streaming model."""

    parts: list[str] = []
    usage = Usage()
    finish: str | None = None
    async for chunk in model.stream(system, messages, params):
        if chunk.delta:
            parts.append(chunk.delta)
        if chunk.usage:
            usage = chunk.usage
        if chunk.finish_reason:
            finish = chunk.finish_reason
    return ChatResult(text="".join(parts), usage=usage, finish_reason=finish)
