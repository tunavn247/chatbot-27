from collections.abc import AsyncIterator
from typing import Any
from uuid import uuid4

from knowledge_engine.chat.intent import is_smalltalk
from knowledge_engine.chat.pipeline import normalise_history, run_chat
from knowledge_engine.providers.base import ChatChunk, ChatMessage, ChatParams, ProviderError, Usage
from knowledge_engine.providers.mock import MockChat
from knowledge_engine.retrieval.retriever import RetrievalResult
from knowledge_engine.schemas import (
    AnswerMode,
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

MOCK = ProviderSpec(type=ProviderType.MOCK)
CONTEXT = '<sources>\n<source id="1" document="quy-che.pdf">Thời gian thử việc tối đa là 60 ngày.</source>\n</sources>'


def make_request(query: str, *, mode: AnswerMode = AnswerMode.STRICT, history: list[HistoryMessage] | None = None):  # type: ignore[no-untyped-def]
    return ChatRequest(
        run_id=uuid4(),
        workspace_id=uuid4(),
        query=query,
        history=history or [],
        assistant=AssistantSpec(name="HR bot", answer_mode=mode, fallback_message="Không có trong tài liệu."),
        llm=LlmSpec(provider=MOCK, model="mock"),
        knowledge_bases=[KnowledgeBaseRef(id=uuid4(), embedding=EmbeddingSpec(provider=MOCK, model="m", dimensions=8))],
    )


class FakeRetriever:
    def __init__(self, result: RetrievalResult) -> None:
        self.result = result
        self.queries: list[str] = []

    async def retrieve(self, request: ChatRequest, query: str) -> RetrievalResult:
        self.queries.append(query)
        return self.result


def found() -> RetrievalResult:
    source = Source(index=1, chunk_id=uuid4(), document_id=uuid4(), document_name="quy-che.pdf", snippet="…", score=0.8)
    return RetrievalResult([source], CONTEXT)


async def collect(events: AsyncIterator[tuple[str, dict[str, Any]]]) -> list[tuple[str, dict[str, Any]]]:
    return [event async for event in events]


async def test_grounded_answer_event_order_and_citations() -> None:
    events = await collect(run_chat(make_request("Thời gian thử việc?"), FakeRetriever(found()), lambda _: MockChat()))
    names = [name for name, _ in events]
    assert names[0] == "run_started"
    assert names[1] == "sources"
    assert "token" in names
    assert names[-1] == "done"
    done = events[-1][1]
    assert done["status"] == "COMPLETED"
    assert done["citations"] == [1]
    assert done["grounded"] is True
    assert "60 ngày" in done["answer"]
    assert done["usage"]["model"] == "mock"
    assert done["usage"]["provider"] == "primary"


async def test_strict_fallback_skips_generation() -> None:
    retriever = FakeRetriever(RetrievalResult([], "", "low_score"))
    events = await collect(run_chat(make_request("Phụ cấp gửi xe?"), retriever, lambda _: MockChat()))
    done = events[-1][1]
    assert (done["status"], done["fallbackReason"], done["answer"]) == (
        "FALLBACK",
        "low_score",
        "Không có trong tài liệu.",
    )
    assert [n for n, _ in events].count("token") == 1


async def test_balanced_mode_answers_without_context() -> None:
    retriever = FakeRetriever(RetrievalResult([], "", "no_context"))
    request = make_request("Phụ cấp gửi xe?", mode=AnswerMode.BALANCED)
    done = (await collect(run_chat(request, retriever, lambda _: MockChat())))[-1][1]
    assert done["status"] == "COMPLETED"
    assert done["fallbackReason"] == "no_context"
    assert done["grounded"] is False


async def test_smalltalk_short_circuits_retrieval() -> None:
    retriever = FakeRetriever(found())
    events = await collect(run_chat(make_request("Xin chào!"), retriever, lambda _: MockChat()))
    assert retriever.queries == []
    assert events[-1][1]["intent"] == "smalltalk"


async def test_history_triggers_rewrite_event() -> None:
    history = [
        HistoryMessage(role="user", content="Thử việc bao lâu?"),
        HistoryMessage(role="assistant", content="60 ngày"),
    ]
    retriever = FakeRetriever(found())
    events = await collect(
        run_chat(make_request("còn lương thử việc?", history=history), retriever, lambda _: MockChat())
    )
    assert ("rewrite", {"query": "còn lương thử việc?"}) not in events  # Mock trả lại đúng câu hỏi → không phát rewrite
    assert retriever.queries == ["còn lương thử việc?"]


class RefusingChat:
    async def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]:
        yield ChatChunk(delta="Một phần")
        yield ChatChunk(usage=Usage(5, 2), finish_reason="refusal")

    async def list_models(self) -> list[str]:
        return []


async def test_refusal_replaces_answer_with_fallback() -> None:
    done = (await collect(run_chat(make_request("câu hỏi"), FakeRetriever(found()), lambda _: RefusingChat())))[-1][1]
    assert (done["status"], done["fallbackReason"], done["answer"]) == (
        "FALLBACK",
        "refusal",
        "Không có trong tài liệu.",
    )


class BrokenChat:
    async def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]:
        raise ProviderError("provider_auth", "bad key")
        yield ChatChunk()  # pragma: no cover

    async def list_models(self) -> list[str]:
        return []


async def test_provider_error_becomes_error_event() -> None:
    events = await collect(run_chat(make_request("câu hỏi"), FakeRetriever(found()), lambda _: BrokenChat()))
    name, payload = events[-1]
    assert name == "error"
    assert (payload["code"], payload["message"]) == ("provider_auth", "bad key")
    assert [s["name"] for s in payload["trace"]["steps"]] == ["intent", "rewrite", "retrieve", "error"]


async def test_done_carries_step_trace() -> None:
    retrieval = found()
    retrieval.debug = {"topDense": 0.71, "topCandidates": [{"rank": 1, "selected": True}]}
    done = (await collect(run_chat(make_request("câu hỏi"), FakeRetriever(retrieval), lambda _: MockChat())))[-1][1]
    trace = done["trace"]
    assert trace["version"] == 1
    steps = {s["name"]: s for s in trace["steps"]}
    assert list(steps) == ["intent", "rewrite", "retrieve", "generate"]
    assert steps["intent"]["intent"] == "question"
    assert steps["rewrite"]["skipped"] is True
    assert steps["retrieve"]["sources"] == 1
    assert steps["retrieve"]["topDense"] == 0.71
    assert steps["retrieve"]["topCandidates"][0]["selected"] is True
    assert steps["generate"]["kind"] == "grounded"
    assert steps["generate"]["ttftMs"] is not None
    assert all(isinstance(s["ms"], int) for s in trace["steps"])


async def test_smalltalk_trace_skips_retrieval() -> None:
    done = (await collect(run_chat(make_request("xin chào"), FakeRetriever(found()), lambda _: MockChat())))[-1][1]
    assert [s["name"] for s in done["trace"]["steps"]] == ["intent", "generate"]


def test_normalise_history_alternates_and_ends_with_assistant() -> None:
    history = [
        HistoryMessage(role="assistant", content="chào"),
        HistoryMessage(role="user", content="a"),
        HistoryMessage(role="user", content="b"),
        HistoryMessage(role="assistant", content="c"),
        HistoryMessage(role="user", content="d (lỗi, chưa có trả lời)"),
    ]
    assert [(m.role, m.content) for m in normalise_history(history)] == [("user", "a\n\nb"), ("assistant", "c")]


def test_smalltalk_detection() -> None:
    assert is_smalltalk("Xin chào!")
    assert is_smalltalk("cảm ơn bạn nhé")
    assert not is_smalltalk("Chào hỏi khách hàng được quy định thế nào?")
    assert not is_smalltalk("cảm ơn, vậy điều 5 nói gì về lương thử việc?")
