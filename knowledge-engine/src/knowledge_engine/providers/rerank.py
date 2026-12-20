"""Rerank adapter for the de-facto `/rerank` protocol (Cohere v2, Jina, Voyage, TEI-compatible gateways).

Request: {model, query, documents: [str], top_n}
Response: {results|data: [{index, relevance_score}]}
"""

from typing import Any

import httpx

from knowledge_engine.providers.base import ProviderError, error_from_status
from knowledge_engine.providers.retry import with_retries
from knowledge_engine.schemas import ProviderSpec


class HttpRerank:
    def __init__(self, spec: ProviderSpec, model: str, http: httpx.AsyncClient, max_retries: int = 2) -> None:
        if not spec.base_url:
            raise ProviderError("provider_bad_request", "Reranker cần base URL (vd: https://api.cohere.com/v2)")
        self._spec = spec
        self._model = model
        self._http = http
        self._url = spec.base_url.rstrip("/") + "/rerank"
        self._max_retries = max_retries

    async def rerank(self, query: str, documents: list[str], top_n: int) -> list[tuple[int, float]]:
        if not documents:
            return []
        headers = {"Content-Type": "application/json", **self._spec.extra_headers}
        if self._spec.api_key:
            headers["Authorization"] = f"Bearer {self._spec.api_key}"
        body = {"model": self._model, "query": query, "documents": documents, "top_n": min(top_n, len(documents))}

        async def call() -> Any:
            try:
                response = await self._http.post(self._url, headers=headers, json=body)
            except httpx.HTTPError as exc:
                raise ProviderError(
                    "provider_unavailable", f"Không kết nối được reranker: {exc}", retryable=True
                ) from exc
            if response.status_code >= 400:
                raise error_from_status(response.status_code, response.text)
            return response.json()

        payload = await with_retries(call, self._max_retries)
        items = payload.get("results") or payload.get("data") or []
        scored = [(int(item["index"]), float(item["relevance_score"])) for item in items]
        return sorted(scored, key=lambda pair: pair[1], reverse=True)
