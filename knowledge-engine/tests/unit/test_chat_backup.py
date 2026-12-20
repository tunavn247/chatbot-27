"""CF-13: provider dự phòng của trợ lý."""

import asyncio
from collections.abc import AsyncIterator
from typing import Any
from uuid import uuid4

import pytest

from knowledge_engine.chat.backup import FirstChunkDeadline
from knowledge_engine.chat.pipeline import run_chat
from knowledge_engine.providers.base import ChatChunk, ChatMessage, ChatModel, ChatParams, ProviderError
from knowledge_engine.providers.mock import MockChat
from knowledge_engine.retrieval.retriever import RetrievalResult
from knowledge_engine.schemas import (
    AssistantSpec,
    ChatRequest,
    EmbeddingSpec,
    HistoryMessage,
    KnowledgeBaseRef,
    LlmSpec,
    ProviderSpec,
    ProviderType,
    Source,
)

PRIMARY = ProviderSpec(type=ProviderType.OPENAI_COMPATIBLE, base_url="https://primary.example/v1")
BACKUP = ProviderSpec(type=ProviderType.MOCK)
CONTEXT = '<sources>\n<source id="1" document="quy-che.pdf">Thời gian thử việc tối đa là 60 ngày.</source>\n</sources>'


class Failing:
    """Provider chính hỏng: lỗi ngay, treo, hoặc lỗi sau khi đã stream một token."""

    def __init__(self, mode: str) -> None:
        self.mode = mode
        self.calls = 0

    async def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]:
        self.calls += 1
        if self.mode == "hang":
            await asyncio.sleep(30)
        if self.mode == "after_token":
            yield ChatChunk(delta="Thời gian ")
        raise ProviderError("provider_unavailable", "Provider lỗi máy chủ: 503", retryable=True)

    async def list_models(self) -> list[str]:
        return []


class Factory:
    def __init__(self, primary: ChatModel, backup: ChatModel | None = None) -> None:
        self.primary = primary
        self.backup = backup or MockChat()
        self.requested: list[ProviderType] = []

    def __call__(self, spec: ProviderSpec) -> ChatModel:
        self.requested.append(spec.type)
        return self.primary if spec.type is ProviderType.OPENAI_COMPATIBLE else self.backup


class Retriever:
    async def retrieve(self, request: ChatRequest, query: str) -> RetrievalResult:
        source = Source(
            index=1, chunk_id=uuid4(), document_id=uuid4(), document_name="quy-che.pdf", snippet="…", score=0.8
        )
        return RetrievalResult([source], CONTEXT)


def request(query: str = "Thời gian thử việc?", *, backup: bool = True, history: bool = False) -> ChatRequest:
    turns = (
        [HistoryMessage(role="user", content="Chào"), HistoryMessage(role="assistant", content="Chào bạn")]
        if history
        else []
    )
    return ChatRequest(
        run_id=uuid4(),
        workspace_id=uuid4(),
        query=query,
        history=turns,
        assistant=AssistantSpec(name="HR bot", fallback_message="Không có trong tài liệu."),
        llm=LlmSpec(provider=PRIMARY, model="gpt-primary"),
        backup_llm=LlmSpec(provider=BACKUP, model="mock-backup") if backup else None,
        knowledge_bases=[
            KnowledgeBaseRef(id=uuid4(), embedding=EmbeddingSpec(provider=BACKUP, model="m", dimensions=8))
        ],
    )


async def collect(events: AsyncIterator[tuple[str, dict[str, Any]]]) -> list[tuple[str, dict[str, Any]]]:
    return [event async for event in events]


def steps(done: dict[str, Any], name: str) -> list[dict[str, Any]]:
    return [s for s in done["trace"]["steps"] if s["name"] == name]


async def test_primary_error_before_first_token_switches_to_backup() -> None:
    factory = Factory(Failing("error"))
    events = await collect(run_chat(request(), Retriever(), factory))

    names = [n for n, _ in events]
    assert "error" not in names
    done = events[-1][1]
    assert done["status"] == "COMPLETED"
    assert "60 ngày" in done["answer"]
    assert (done["usage"]["model"], done["usage"]["provider"]) == ("mock-backup", "backup")
    (failover,) = steps(done, "failover")
    assert (failover["code"], failover["fromModel"], failover["toModel"]) == (
        "provider_unavailable",
        "gpt-primary",
        "mock-backup",
    )
    (generate,) = steps(done, "generate")
    assert (generate["provider"], generate["model"]) == ("backup", "mock-backup")


async def test_slow_primary_is_abandoned_after_first_chunk_deadline() -> None:
    primary = Failing("hang")
    events = await collect(run_chat(request(), Retriever(), Factory(primary), backup_first_chunk_timeout=0.05))

    done = events[-1][1]
    assert done["status"] == "COMPLETED"
    assert done["usage"]["model"] == "mock-backup"
    assert steps(done, "failover")[0]["code"] == "provider_unavailable"
    assert done["latencyMs"] < 5000  # không chờ hết timeout thường của provider


async def test_no_switch_once_tokens_reached_the_user() -> None:
    events = await collect(run_chat(request(), Retriever(), Factory(Failing("after_token"))))

    names = [n for n, _ in events]
    assert names[-1] == "error"
    assert ("token", {"delta": "Thời gian "}) in events
    assert not steps(events[-1][1], "failover")


async def test_without_backup_errors_are_reported_as_before() -> None:
    factory = Factory(Failing("error"))
    events = await collect(run_chat(request(backup=False), Retriever(), factory))

    assert events[-1][0] == "error"
    assert events[-1][1]["code"] == "provider_unavailable"
    assert factory.requested == [ProviderType.OPENAI_COMPATIBLE]


async def test_backup_failing_too_reports_the_error_once() -> None:
    factory = Factory(Failing("error"), backup=Failing("error"))
    events = await collect(run_chat(request(), Retriever(), factory))

    assert events[-1][0] == "error"
    assert factory.primary.calls == 1  # type: ignore[attr-defined]
    assert factory.backup.calls == 1  # type: ignore[attr-defined]
    assert len(steps(events[-1][1], "failover")) == 1


async def test_rewrite_failure_switches_once_for_the_whole_run() -> None:
    primary = Failing("error")
    events = await collect(run_chat(request("Còn ngày phép?", history=True), Retriever(), Factory(primary)))

    done = events[-1][1]
    assert done["status"] == "COMPLETED"
    assert primary.calls == 1  # rewrite thất bại → mọi bước sau dùng dự phòng, không gọi lại provider chính
    assert len(steps(done, "failover")) == 1
    assert steps(done, "generate")[0]["provider"] == "backup"


async def test_smalltalk_also_uses_the_backup() -> None:
    events = await collect(run_chat(request("Xin chào"), Retriever(), Factory(Failing("error"))))

    done = events[-1][1]
    assert done["status"] == "COMPLETED"
    assert done["intent"] == "smalltalk"
    assert done["usage"]["model"] == "mock-backup"


async def test_backup_is_built_lazily() -> None:
    factory = Factory(MockChat())
    await collect(run_chat(request(), Retriever(), factory))

    assert factory.requested == [ProviderType.OPENAI_COMPATIBLE]


async def test_first_chunk_deadline_passes_healthy_streams_through() -> None:
    model = FirstChunkDeadline(MockChat(), 1.0)
    chunks = [c async for c in model.stream("s", [ChatMessage("user", "Xin chào")], ChatParams(model="m"))]
    assert "".join(c.delta for c in chunks if c.delta)


async def test_first_chunk_deadline_raises_provider_error() -> None:
    model = FirstChunkDeadline(Failing("hang"), 0.01)
    with pytest.raises(ProviderError) as caught:
        _ = [c async for c in model.stream("s", [ChatMessage("user", "x")], ChatParams(model="m"))]
    assert caught.value.code == "provider_unavailable"
    assert "không phản hồi" in caught.value.message
