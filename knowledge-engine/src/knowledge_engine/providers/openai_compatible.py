"""Adapter for the OpenAI-compatible HTTP protocol.

Covers OpenAI, DeepSeek, Gemini (OpenAI endpoint), Groq, OpenRouter, Mistral, xAI, Qwen/DashScope, Together,
Fireworks, Azure OpenAI v1, Ollama, vLLM, LM Studio, LiteLLM proxy… — anything exposing
`/chat/completions`, `/embeddings`, `/models`.
"""

import asyncio
import json
from collections.abc import AsyncIterator
from typing import Any
from urllib.parse import urlparse

import httpx

from knowledge_engine.providers.base import (
    ChatChunk,
    ChatMessage,
    ChatParams,
    ProviderError,
    Usage,
    error_from_status,
)
from knowledge_engine.providers.retry import backoff_seconds, with_retries
from knowledge_engine.schemas import ProviderSpec

DEFAULT_BASE_URL = "https://api.openai.com/v1"


class _OpenAICompatibleBase:
    def __init__(self, spec: ProviderSpec, http: httpx.AsyncClient, max_retries: int = 2) -> None:
        self._spec = spec
        self._http = http
        self._max_retries = max_retries
        self._base_url = (spec.base_url or DEFAULT_BASE_URL).rstrip("/")
        self._host = urlparse(self._base_url).hostname or ""

    def _url(self, path: str) -> str:
        return f"{self._base_url}{path}"

    def _headers(self) -> dict[str, str]:
        headers = {"Content-Type": "application/json", **self._spec.extra_headers}
        if self._spec.api_key:
            if "azure" in self._host:
                headers["api-key"] = self._spec.api_key
            else:
                headers["Authorization"] = f"Bearer {self._spec.api_key}"
        return headers

    @property
    def _is_openai(self) -> bool:
        return self._host.endswith("openai.com") or "azure" in self._host

    async def _request_json(self, method: str, path: str, body: dict[str, Any] | None = None) -> Any:
        async def call() -> Any:
            try:
                response = await self._http.request(method, self._url(path), headers=self._headers(), json=body)
            except httpx.TimeoutException as exc:
                raise ProviderError("provider_unavailable", "Provider quá thời gian phản hồi", retryable=True) from exc
            except httpx.HTTPError as exc:
                raise ProviderError(
                    "provider_unavailable", f"Không kết nối được provider: {exc}", retryable=True
                ) from exc
            if response.status_code >= 400:
                raise error_from_status(response.status_code, response.text)
            return response.json()

        return await with_retries(call, self._max_retries)

    async def list_models(self) -> list[str]:
        payload = await self._request_json("GET", "/models")
        items = (payload.get("data") or payload.get("models") or []) if isinstance(payload, dict) else payload or []
        ids = {str(item.get("id") or item.get("name")) for item in items if isinstance(item, dict)}
        return sorted(i for i in ids if i and i != "None")


class OpenAICompatibleChat(_OpenAICompatibleBase):
    def _payload(self, system: str, messages: list[ChatMessage], params: ChatParams) -> dict[str, Any]:
        wire_messages: list[dict[str, str]] = []
        if system:
            wire_messages.append({"role": "system", "content": system})
        wire_messages.extend({"role": m.role, "content": m.content} for m in messages)
        payload: dict[str, Any] = {
            "model": params.model,
            "messages": wire_messages,
            "stream": True,
            "stream_options": {"include_usage": True},
        }
        # OpenAI đã thay max_tokens bằng max_completion_tokens; đa số provider tương thích vẫn dùng max_tokens.
        payload["max_completion_tokens" if self._is_openai else "max_tokens"] = params.max_tokens
        if params.temperature is not None:
            payload["temperature"] = params.temperature
        if params.reasoning_effort:
            payload["reasoning_effort"] = params.reasoning_effort
        return payload

    async def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]:
        payload = self._payload(system, messages, params)
        attempt = 0
        while True:
            emitted = False
            try:
                async for chunk in self._stream_once(payload):
                    emitted = True
                    yield chunk
                return
            except ProviderError as exc:
                # Chỉ retry khi chưa phát token nào — tránh lặp nội dung phía client.
                if emitted or not exc.retryable or attempt >= self._max_retries:
                    raise
                await asyncio.sleep(backoff_seconds(attempt))
                attempt += 1

    async def _stream_once(self, payload: dict[str, Any]) -> AsyncIterator[ChatChunk]:
        try:
            async with self._http.stream(
                "POST", self._url("/chat/completions"), headers=self._headers(), json=payload
            ) as response:
                if response.status_code >= 400:
                    body = (await response.aread()).decode("utf-8", errors="replace")
                    raise error_from_status(response.status_code, body)
                async for line in response.aiter_lines():
                    chunk = parse_sse_line(line)
                    if chunk is _DONE:
                        return
                    if chunk is not None:
                        yield chunk
        except httpx.TimeoutException as exc:
            raise ProviderError("provider_unavailable", "Provider quá thời gian phản hồi", retryable=True) from exc
        except httpx.HTTPError as exc:
            raise ProviderError("provider_unavailable", f"Mất kết nối provider: {exc}", retryable=True) from exc


_DONE = ChatChunk(finish_reason="__done__")


def parse_sse_line(line: str) -> ChatChunk | None:
    """Parse one SSE line of an OpenAI-style chat completion stream."""

    line = line.strip()
    if not line.startswith("data:"):
        return None
    data = line[5:].strip()
    if not data:
        return None
    if data == "[DONE]":
        return _DONE
    try:
        obj = json.loads(data)
    except json.JSONDecodeError:
        return None
    if isinstance(obj, dict) and obj.get("error"):
        err = obj["error"]
        message = err.get("message", str(err)) if isinstance(err, dict) else str(err)
        raise ProviderError("provider_bad_request", f"Provider báo lỗi giữa stream: {message}")

    delta_text = ""
    finish: str | None = None
    choices = obj.get("choices") or []
    if choices:
        choice = choices[0]
        delta = choice.get("delta") or {}
        # Bỏ qua reasoning_content (DeepSeek reasoner…) — chỉ stream nội dung trả lời.
        delta_text = delta.get("content") or ""
        finish = choice.get("finish_reason")
    usage: Usage | None = None
    if raw_usage := obj.get("usage"):
        usage = Usage(raw_usage.get("prompt_tokens"), raw_usage.get("completion_tokens"))
    if not delta_text and usage is None and finish is None:
        return None
    return ChatChunk(delta=delta_text, usage=usage, finish_reason=finish)


class OpenAICompatibleEmbedding(_OpenAICompatibleBase):
    def __init__(
        self,
        spec: ProviderSpec,
        http: httpx.AsyncClient,
        model: str,
        dimensions: int | None,
        batch_size: int = 64,
        max_retries: int = 2,
    ) -> None:
        super().__init__(spec, http, max_retries)
        self._model = model
        self._dimensions = dimensions
        self._batch_size = batch_size

    async def embed(self, texts: list[str]) -> list[list[float]]:
        vectors: list[list[float]] = []
        for start in range(0, len(texts), self._batch_size):
            vectors.extend(await self._embed_batch(texts[start : start + self._batch_size]))
        return vectors

    async def _embed_batch(self, batch: list[str]) -> list[list[float]]:
        body: dict[str, Any] = {"model": self._model, "input": batch, "encoding_format": "float"}
        # Tham số `dimensions` chỉ an toàn với dòng text-embedding-3 của OpenAI (rút gọn vector).
        if self._dimensions and self._is_openai and self._model.startswith("text-embedding-3"):
            body["dimensions"] = self._dimensions
        payload = await self._request_json("POST", "/embeddings", body)
        items = sorted(payload.get("data", []), key=lambda d: d.get("index", 0))
        vectors = [list(map(float, item["embedding"])) for item in items]
        if len(vectors) != len(batch):
            raise ProviderError("provider_bad_request", "Provider trả về số embedding không khớp số đầu vào")
        for vec in vectors:
            if self._dimensions is not None and len(vec) != self._dimensions:
                raise ProviderError(
                    "embedding_dimension_mismatch",
                    f"Model '{self._model}' trả vector {len(vec)} chiều, KB cấu hình {self._dimensions} chiều",
                )
        return vectors
