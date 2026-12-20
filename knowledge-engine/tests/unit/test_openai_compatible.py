import json

import httpx
import pytest
import respx

from knowledge_engine.providers.base import ChatMessage, ChatParams, ProviderError, complete
from knowledge_engine.providers.openai_compatible import (
    OpenAICompatibleChat,
    OpenAICompatibleEmbedding,
    parse_sse_line,
)
from knowledge_engine.schemas import ProviderSpec, ProviderType

DEEPSEEK = ProviderSpec(type=ProviderType.OPENAI_COMPATIBLE, base_url="https://api.deepseek.com/v1", api_key="sk-x")
OPENAI = ProviderSpec(type=ProviderType.OPENAI_COMPATIBLE, base_url="https://api.openai.com/v1", api_key="sk-o")


def sse(*objects: object) -> bytes:
    lines = [f"data: {json.dumps(o)}\n\n" for o in objects] + ["data: [DONE]\n\n"]
    return "".join(lines).encode()


@respx.mock
async def test_stream_collects_tokens_usage_and_skips_reasoning() -> None:
    route = respx.post("https://api.deepseek.com/v1/chat/completions").mock(
        return_value=httpx.Response(
            200,
            content=sse(
                {"choices": [{"delta": {"reasoning_content": "thinking..."}}]},
                {"choices": [{"delta": {"content": "Xin "}}]},
                {"choices": [{"delta": {"content": "chào"}, "finish_reason": "stop"}]},
                {"choices": [], "usage": {"prompt_tokens": 12, "completion_tokens": 3}},
            ),
        )
    )
    async with httpx.AsyncClient() as http:
        chat = OpenAICompatibleChat(DEEPSEEK, http, max_retries=0)
        result = await complete(chat, "sys", [ChatMessage("user", "hi")], ChatParams(model="deepseek-chat"))
    assert result.text == "Xin chào"
    assert (result.usage.input_tokens, result.usage.output_tokens, result.finish_reason) == (12, 3, "stop")
    body = json.loads(route.calls[0].request.content)
    assert body["messages"][0] == {"role": "system", "content": "sys"}
    assert body["max_tokens"] == 2048
    assert "temperature" not in body
    assert route.calls[0].request.headers["Authorization"] == "Bearer sk-x"


@respx.mock
async def test_openai_uses_max_completion_tokens() -> None:
    route = respx.post("https://api.openai.com/v1/chat/completions").mock(
        return_value=httpx.Response(200, content=sse({"choices": [{"delta": {"content": "ok"}}]}))
    )
    async with httpx.AsyncClient() as http:
        chat = OpenAICompatibleChat(OPENAI, http, max_retries=0)
        params = ChatParams(model="m", temperature=0.1, max_tokens=99)
        await complete(chat, "", [ChatMessage("user", "hi")], params)
    body = json.loads(route.calls[0].request.content)
    assert body["max_completion_tokens"] == 99
    assert body["temperature"] == 0.1
    assert "max_tokens" not in body


@respx.mock
async def test_auth_error_is_not_retried() -> None:
    route = respx.post("https://api.deepseek.com/v1/chat/completions").mock(
        return_value=httpx.Response(401, json={"error": {"message": "bad key"}})
    )
    async with httpx.AsyncClient() as http:
        chat = OpenAICompatibleChat(DEEPSEEK, http, max_retries=2)
        with pytest.raises(ProviderError) as info:
            await complete(chat, "", [ChatMessage("user", "hi")], ChatParams(model="m"))
    assert info.value.code == "provider_auth"
    assert route.call_count == 1


@respx.mock
async def test_rate_limit_is_retried_before_first_token() -> None:
    route = respx.post("https://api.deepseek.com/v1/chat/completions").mock(
        side_effect=[
            httpx.Response(429, text="slow down"),
            httpx.Response(200, content=sse({"choices": [{"delta": {"content": "ok"}}]})),
        ]
    )
    async with httpx.AsyncClient() as http:
        chat = OpenAICompatibleChat(DEEPSEEK, http, max_retries=2)
        result = await complete(chat, "", [ChatMessage("user", "hi")], ChatParams(model="m"))
    assert result.text == "ok"
    assert route.call_count == 2


def test_parse_sse_line_error_payload_raises() -> None:
    with pytest.raises(ProviderError):
        parse_sse_line('data: {"error": {"message": "context too long"}}')
    assert parse_sse_line(": keep-alive") is None


@respx.mock
async def test_embeddings_batched_ordered_and_dimension_checked() -> None:
    def respond(request: httpx.Request) -> httpx.Response:
        inputs = json.loads(request.content)["input"]
        data = [{"index": i, "embedding": [float(len(t)), 0.0, 1.0]} for i, t in enumerate(inputs)]
        return httpx.Response(200, json={"data": list(reversed(data))})

    respx.post("https://api.openai.com/v1/embeddings").mock(side_effect=respond)
    async with httpx.AsyncClient() as http:
        emb = OpenAICompatibleEmbedding(OPENAI, http, model="text-embedding-3-small", dimensions=3, batch_size=2)
        vectors = await emb.embed(["a", "bb", "ccc"])
        assert [v[0] for v in vectors] == [1.0, 2.0, 3.0]
        wrong = OpenAICompatibleEmbedding(OPENAI, http, model="x", dimensions=1536)
        with pytest.raises(ProviderError) as info:
            await wrong.embed(["a"])
    assert info.value.code == "embedding_dimension_mismatch"


@respx.mock
async def test_list_models() -> None:
    respx.get("https://api.deepseek.com/v1/models").mock(
        return_value=httpx.Response(200, json={"data": [{"id": "deepseek-reasoner"}, {"id": "deepseek-chat"}]})
    )
    async with httpx.AsyncClient() as http:
        assert await OpenAICompatibleChat(DEEPSEEK, http).list_models() == ["deepseek-chat", "deepseek-reasoner"]
