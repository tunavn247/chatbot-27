"""Build provider adapters from a `ProviderSpec`. The only place that knows concrete adapter classes."""

import httpx

from knowledge_engine.config import Settings
from knowledge_engine.providers.anthropic_chat import AnthropicChat
from knowledge_engine.providers.base import ChatModel, EmbeddingModel, ProviderError, RerankModel
from knowledge_engine.providers.mock import HashEmbedding, MockChat
from knowledge_engine.providers.openai_compatible import OpenAICompatibleChat, OpenAICompatibleEmbedding
from knowledge_engine.providers.rerank import HttpRerank
from knowledge_engine.schemas import EmbeddingSpec, ProviderSpec, ProviderType, RerankSpec


class ProviderFactory:
    def __init__(self, http: httpx.AsyncClient, settings: Settings) -> None:
        self._http = http
        self._settings = settings

    def chat(self, spec: ProviderSpec) -> ChatModel:
        match spec.type:
            case ProviderType.OPENAI_COMPATIBLE:
                return OpenAICompatibleChat(spec, self._http, self._settings.provider_max_retries)
            case ProviderType.ANTHROPIC:
                return AnthropicChat(spec, self._settings.provider_timeout_seconds, self._settings.provider_max_retries)
            case ProviderType.MOCK:
                return MockChat()

    def embedding(self, spec: EmbeddingSpec) -> EmbeddingModel:
        return self.embedding_probe(spec.provider, spec.model, spec.dimensions)

    def embedding_probe(self, provider: ProviderSpec, model: str, dimensions: int | None) -> EmbeddingModel:
        """`dimensions=None` skips the dimension check (used by "test connection" to discover it)."""
        match provider.type:
            case ProviderType.OPENAI_COMPATIBLE:
                return OpenAICompatibleEmbedding(
                    provider,
                    self._http,
                    model=model,
                    dimensions=dimensions,
                    batch_size=self._settings.embedding_batch_size,
                    max_retries=self._settings.provider_max_retries,
                )
            case ProviderType.MOCK:
                return HashEmbedding(dimensions or 256)
            case ProviderType.ANTHROPIC:
                raise ProviderError(
                    "provider_bad_request",
                    "Anthropic không cung cấp embedding API — hãy dùng provider khác cho knowledge base",
                )

    def rerank(self, spec: RerankSpec) -> RerankModel:
        if spec.provider.type is not ProviderType.OPENAI_COMPATIBLE:
            raise ProviderError(
                "provider_bad_request", "Reranker cần provider loại OPENAI_COMPATIBLE (giao thức /rerank)"
            )
        return HttpRerank(spec.provider, spec.model, self._http, self._settings.provider_max_retries)
