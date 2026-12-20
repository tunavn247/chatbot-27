"""CF-13: provider dự phòng cho một lượt chat.

Provider chính lỗi (``ProviderError``) hoặc không trả chunk đầu tiên trong hạn → chuyển sang provider dự phòng của
trợ lý, **chỉ khi chưa token nào được gửi cho người dùng** (không thể "rút lại" câu trả lời đang stream). Mỗi lượt
chuyển tối đa một lần; dự phòng lỗi nữa thì lượt chat báo lỗi như bình thường.
"""

import asyncio
from collections.abc import AsyncIterator, Callable
from dataclasses import dataclass

from knowledge_engine.providers.base import ChatChunk, ChatMessage, ChatModel, ChatParams, ProviderError
from knowledge_engine.schemas import LlmSpec, ProviderSpec


def params_of(spec: LlmSpec) -> ChatParams:
    return ChatParams(
        model=spec.model,
        temperature=spec.temperature,
        max_tokens=spec.max_tokens,
        reasoning_effort=spec.reasoning_effort,
    )


class FirstChunkDeadline:
    """Bọc ``ChatModel``: không có chunk đầu tiên sau ``seconds`` giây → ``ProviderError`` (để chuyển dự phòng).

    Chỉ giới hạn thời gian *bắt đầu* phản hồi; phần còn lại của stream dùng timeout thường của provider.
    """

    def __init__(self, inner: ChatModel, seconds: float) -> None:
        self._inner = inner
        self._seconds = seconds

    async def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]:
        chunks = aiter(self._inner.stream(system, messages, params))
        try:
            async with asyncio.timeout(self._seconds):
                first = await anext(chunks)
        except StopAsyncIteration:
            return
        except TimeoutError as exc:
            aclose = getattr(chunks, "aclose", None)
            if aclose is not None:
                await aclose()
            raise ProviderError(
                "provider_unavailable", f"Provider không phản hồi sau {self._seconds:g} giây", retryable=True
            ) from exc
        yield first
        async for chunk in chunks:
            yield chunk

    async def list_models(self) -> list[str]:
        return await self._inner.list_models()


@dataclass(slots=True, frozen=True)
class LlmChoice:
    model: ChatModel
    params: ChatParams
    role: str  # "primary" | "backup"


class LlmRouter:
    """Model đang dùng cho lượt chat; ``switch`` chuyển sang dự phòng (dựng lười — cấu hình dự phòng hỏng không làm
    hỏng lượt chat khi provider chính vẫn chạy)."""

    def __init__(self, primary: LlmChoice, backup: Callable[[], LlmChoice] | None) -> None:
        self.current = primary
        self._backup = backup
        self.failed_code: str | None = None

    @property
    def can_switch(self) -> bool:
        return self._backup is not None and self.current.role == "primary"

    def switch(self, code: str) -> LlmChoice:
        if self._backup is None or not self.can_switch:
            raise RuntimeError("Không còn provider dự phòng")
        self.failed_code = code
        self.current = self._backup()
        return self.current


def build_router(
    primary: LlmSpec,
    backup: LlmSpec | None,
    chat_model_for: Callable[[ProviderSpec], ChatModel],
    first_chunk_timeout: float | None,
) -> LlmRouter:
    """Có dự phòng → provider chính bị giới hạn thời gian phản hồi đầu tiên.

    ``first_chunk_timeout``: giây; None/0 = không giới hạn.
    """

    model = chat_model_for(primary.provider)
    if backup is None:
        return LlmRouter(LlmChoice(model, params_of(primary), "primary"), None)
    if first_chunk_timeout:
        model = FirstChunkDeadline(model, first_chunk_timeout)
    return LlmRouter(
        LlmChoice(model, params_of(primary), "primary"),
        lambda: LlmChoice(chat_model_for(backup.provider), params_of(backup), "backup"),
    )
