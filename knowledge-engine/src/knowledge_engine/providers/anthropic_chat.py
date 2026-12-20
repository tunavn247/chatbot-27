"""Claude adapter using the official `anthropic` SDK (Messages API, streaming).

Notes (current Claude API):
- `temperature`/`top_p`/`top_k` are rejected → never sent; depth is controlled with `output_config.effort`.
- Newer models always think; thinking blocks are not streamed to users (`text_stream` yields text only).
- Server-side refusal fallback is enabled for models that support it; a final `refusal` stop reason is
  surfaced as `finish_reason="refusal"` so the pipeline can answer with the assistant's fallback message.
"""

from collections.abc import AsyncIterator
from typing import Any

import anthropic

from knowledge_engine.providers.base import ChatChunk, ChatMessage, ChatParams, ProviderError, Usage, error_from_status
from knowledge_engine.schemas import ProviderSpec

REFUSAL_FALLBACK_BETA = "server-side-fallback-2026-07-01"
REFUSAL_FALLBACK_MODELS = frozenset(
    {"claude-fable-5-2", "claude-fable-5-1", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5"}
)
EFFORT_LEVELS = frozenset({"low", "medium", "high", "xhigh", "max"})


def _normalise_base_url(base_url: str | None) -> str | None:
    if not base_url:
        return None
    url = base_url.rstrip("/")
    return url.removesuffix("/v1")


def map_anthropic_error(exc: Exception) -> ProviderError:
    """Map SDK exceptions (most specific first) to the provider-neutral error contract."""

    if isinstance(exc, anthropic.APIStatusError):
        message = getattr(exc, "message", str(exc))
        return error_from_status(exc.status_code, message)
    if isinstance(exc, anthropic.APITimeoutError):
        return ProviderError("provider_unavailable", "Claude quá thời gian phản hồi", retryable=True)
    if isinstance(exc, anthropic.APIConnectionError):
        return ProviderError("provider_unavailable", f"Không kết nối được Claude: {exc}", retryable=True)
    return ProviderError("provider_error", f"Lỗi Claude: {exc}")


class AnthropicChat:
    def __init__(self, spec: ProviderSpec, timeout_seconds: float = 120.0, max_retries: int = 2) -> None:
        if not spec.api_key:
            raise ProviderError("provider_auth", "Thiếu API key cho Anthropic")
        self._client = anthropic.AsyncAnthropic(
            api_key=spec.api_key,
            base_url=_normalise_base_url(spec.base_url),
            default_headers=spec.extra_headers or None,
            timeout=timeout_seconds,
            max_retries=max_retries,  # SDK tự retry 429/5xx/kết nối
        )

    async def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]:
        kwargs: dict[str, Any] = {
            "model": params.model,
            "max_tokens": params.max_tokens,
            "messages": [{"role": m.role, "content": m.content} for m in messages],
        }
        if system:
            kwargs["system"] = system
        if params.reasoning_effort and params.reasoning_effort in EFFORT_LEVELS:
            kwargs["output_config"] = {"effort": params.reasoning_effort}

        try:
            if params.model in REFUSAL_FALLBACK_MODELS:
                manager: Any = self._client.beta.messages.stream(
                    **kwargs, betas=[REFUSAL_FALLBACK_BETA], fallbacks="default"
                )
            else:
                manager = self._client.messages.stream(**kwargs)
            async with manager as stream:
                async for text in stream.text_stream:
                    if text:
                        yield ChatChunk(delta=text)
                final = await stream.get_final_message()
        except anthropic.AnthropicError as exc:
            raise map_anthropic_error(exc) from exc

        usage = Usage(final.usage.input_tokens, final.usage.output_tokens)
        yield ChatChunk(usage=usage, finish_reason=str(final.stop_reason) if final.stop_reason else None)

    async def list_models(self) -> list[str]:
        try:
            return sorted([model.id async for model in self._client.models.list()])
        except anthropic.AnthropicError as exc:
            raise map_anthropic_error(exc) from exc
