import math

import anthropic
import httpx
import pytest

from knowledge_engine.chat.prompts import build_rewrite_message, build_user_message
from knowledge_engine.ingestion.consumer import stream_entries
from knowledge_engine.providers.anthropic_chat import AnthropicChat, _normalise_base_url, map_anthropic_error
from knowledge_engine.providers.base import ChatMessage, ChatParams, ProviderError, complete
from knowledge_engine.providers.mock import HashEmbedding, MockChat
from knowledge_engine.schemas import ProviderSpec, ProviderType


def dot(u: list[float], v: list[float]) -> float:
    return sum(x * y for x, y in zip(u, v, strict=True))


async def test_hash_embedding_is_normalised_and_lexically_similar() -> None:
    emb = HashEmbedding(256)
    a, b, c = await emb.embed(["thời gian thử việc", "thời gian thử việc tối đa", "bảo hiểm xã hội"])
    assert math.isclose(sum(x * x for x in a), 1.0, rel_tol=1e-6)
    assert dot(a, b) > dot(a, c)


async def test_mock_chat_extracts_and_cites_best_sentence() -> None:
    context = (
        "<sources>\n"
        '<source id="1" document="a">Nghỉ phép năm là 12 ngày.</source>\n'
        '<source id="2" document="b">Thời gian thử việc tối đa 60 ngày.</source>\n'
        "</sources>"
    )
    prompt = build_user_message("Thời gian thử việc bao lâu?", context)
    result = await complete(MockChat(), "", [ChatMessage("user", prompt)], ChatParams(model="mock"))
    assert "60 ngày" in result.text
    assert "[2]" in result.text


async def test_mock_chat_rewrite_echoes_question() -> None:
    prompt = build_rewrite_message("Người dùng: hỏi A", "còn B thì sao?")
    result = await complete(MockChat(), "", [ChatMessage("user", prompt)], ChatParams(model="mock"))
    assert result.text.strip() == "còn B thì sao?"


def test_anthropic_requires_key_and_normalises_base_url() -> None:
    with pytest.raises(ProviderError):
        AnthropicChat(ProviderSpec(type=ProviderType.ANTHROPIC))
    assert _normalise_base_url("https://api.anthropic.com/v1/") == "https://api.anthropic.com"
    assert _normalise_base_url(None) is None


def test_anthropic_error_mapping() -> None:
    request = httpx.Request("POST", "https://api.anthropic.com/v1/messages")
    rate = anthropic.RateLimitError("slow", response=httpx.Response(429, request=request), body=None)
    assert map_anthropic_error(rate).code == "provider_rate_limit"
    auth = anthropic.AuthenticationError("bad", response=httpx.Response(401, request=request), body=None)
    assert map_anthropic_error(auth).code == "provider_auth"
    assert map_anthropic_error(anthropic.APIConnectionError(request=request)).retryable


def test_stream_entries_handles_resp2_and_resp3() -> None:
    resp2 = [["ingestion:jobs", [["1-0", {"documentId": "a"}], ["2-0", None]]]]
    resp3 = {"ingestion:jobs": [["1-0", {"documentId": "a"}]]}
    assert stream_entries(resp2) == [("1-0", {"documentId": "a"})]
    assert stream_entries(resp3) == [("1-0", {"documentId": "a"})]
    assert stream_entries(None) == []
