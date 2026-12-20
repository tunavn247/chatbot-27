"""Chat run orchestration. Emits (event, data) pairs; see SSE contract in chatbot-docs/architecture/07-api-contracts.md.

intent → rewrite → hybrid retrieval → fallback gate → generate with citations → citation check → done
CF-13: provider chính lỗi/không phản hồi trước token đầu tiên → chuyển sang provider dự phòng (chat/backup.py).
"""

import time
from collections.abc import AsyncIterator, Callable
from dataclasses import dataclass, field
from typing import Any

from knowledge_engine.chat.backup import LlmRouter, build_router
from knowledge_engine.chat.intent import is_smalltalk
from knowledge_engine.chat.prompts import build_smalltalk_prompt, build_system_prompt, build_user_message
from knowledge_engine.chat.rewrite import rewrite_query
from knowledge_engine.chat.trace import RunTrace
from knowledge_engine.logging import get_logger
from knowledge_engine.providers.base import ChatMessage, ChatModel, ChatParams, ProviderError, Usage
from knowledge_engine.retrieval.context import extract_citations
from knowledge_engine.retrieval.retriever import Retriever
from knowledge_engine.schemas import AnswerMode, ChatRequest, HistoryMessage, ProviderSpec

Event = tuple[str, dict[str, Any]]
ChatModelFactory = Callable[[ProviderSpec], ChatModel]

log = get_logger(__name__)
_MAX_HISTORY_MESSAGES = 10
_MAX_HISTORY_CHARS = 2000


def normalise_history(history: list[HistoryMessage]) -> list[ChatMessage]:
    """Keep recent turns, merge consecutive same-role messages, start with a user turn (provider requirement)."""

    merged: list[ChatMessage] = []
    for item in history[-_MAX_HISTORY_MESSAGES:]:
        content = item.content.strip()[:_MAX_HISTORY_CHARS]
        if not content:
            continue
        if merged and merged[-1].role == item.role:
            merged[-1] = ChatMessage(item.role, f"{merged[-1].content}\n\n{content}")
        else:
            merged.append(ChatMessage(item.role, content))
    while merged and merged[0].role != "user":
        merged.pop(0)
    while merged and merged[-1].role != "assistant":
        merged.pop()  # lượt user cuối không có câu trả lời (lỗi trước đó) → bỏ để luân phiên đúng
    return merged


@dataclass(slots=True)
class _Generation:
    parts: list[str] = field(default_factory=list)
    usage: Usage = field(default_factory=Usage)
    finish_reason: str | None = None
    first_token_at: float | None = None

    @property
    def text(self) -> str:
        return "".join(self.parts).strip()


async def _stream(
    llm: ChatModel, system: str, messages: list[ChatMessage], params: ChatParams, out: _Generation
) -> AsyncIterator[Event]:
    async for chunk in llm.stream(system, messages, params):
        if chunk.delta:
            if out.first_token_at is None:
                out.first_token_at = time.perf_counter()
            out.parts.append(chunk.delta)
            yield "token", {"delta": chunk.delta}
        if chunk.usage:
            out.usage = chunk.usage
        if chunk.finish_reason:
            out.finish_reason = chunk.finish_reason


def _add(a: Usage, b: Usage) -> Usage:
    def plus(x: int | None, y: int | None) -> int | None:
        return None if x is None and y is None else (x or 0) + (y or 0)

    return Usage(plus(a.input_tokens, b.input_tokens), plus(a.output_tokens, b.output_tokens))


async def run_chat(
    request: ChatRequest,
    retriever: Retriever,
    chat_model_for: ChatModelFactory,
    *,
    backup_first_chunk_timeout: float | None = None,
) -> AsyncIterator[Event]:
    started = time.perf_counter()
    assistant = request.assistant
    usage = Usage()
    trace = RunTrace()
    router: LlmRouter | None = None

    def model_name() -> str:
        return router.current.params.model if router else request.llm.model

    def switch_to_backup(exc: ProviderError) -> None:
        assert router is not None
        failed_model = router.current.params.model
        log.warning(
            "chat.backup_provider", code=exc.code, error=exc.message, run_id=str(request.run_id), model=failed_model
        )
        step = trace.clock()
        backup = router.switch(exc.code)
        trace.add("failover", step, code=exc.code, fromModel=failed_model, toModel=backup.params.model)

    async def generate(system: str, messages: list[ChatMessage], gen: _Generation) -> AsyncIterator[Event]:
        assert router is not None
        while True:
            try:
                async for event in _stream(router.current.model, system, messages, router.current.params, gen):
                    yield event
                return
            except ProviderError as exc:
                if gen.parts or not router.can_switch:
                    raise  # đã stream token cho người dùng / không còn dự phòng
                switch_to_backup(exc)
                gen.usage, gen.finish_reason, gen.first_token_at = Usage(), None, None

    def generation_step(started: float, gen: _Generation, kind: str) -> None:
        ttft = None if gen.first_token_at is None else int((gen.first_token_at - started) * 1000)
        trace.add(
            "generate",
            started,
            kind=kind,
            model=model_name(),
            provider=router.current.role if router else "primary",
            ttftMs=ttft,
            finishReason=gen.finish_reason,
            inputTokens=gen.usage.input_tokens,
            outputTokens=gen.usage.output_tokens,
            answerChars=len(gen.text),
        )

    def done(status: str, answer: str, **extra: Any) -> Event:
        return "done", {
            "status": status,
            "answer": answer,
            "citations": extra.pop("citations", []),
            "usage": {
                "model": model_name(),
                "provider": router.current.role if router else "primary",
                "inputTokens": usage.input_tokens,
                "outputTokens": usage.output_tokens,
            },
            "latencyMs": int((time.perf_counter() - started) * 1000),
            **extra,
            "trace": trace.to_wire(),
        }

    yield "run_started", {"runId": str(request.run_id)}
    try:
        router = build_router(request.llm, request.backup_llm, chat_model_for, backup_first_chunk_timeout)
        history = normalise_history(request.history)

        smalltalk = is_smalltalk(request.query)
        trace.add("intent", started, intent="smalltalk" if smalltalk else "question", historyTurns=len(history))
        if smalltalk:
            gen = _Generation()
            messages = [*history, ChatMessage("user", request.query)]
            step = trace.clock()
            async for event in generate(build_smalltalk_prompt(assistant), messages, gen):
                yield event
            generation_step(step, gen, "smalltalk")
            usage = gen.usage
            yield done("COMPLETED", gen.text, intent="smalltalk", grounded=False)
            return

        step = trace.clock()
        try:
            query, rewrite_usage = await rewrite_query(
                router.current.model,
                router.current.params.model,
                history,
                request.query,
                raise_errors=router.can_switch,
            )
        except ProviderError as exc:
            switch_to_backup(exc)
            query, rewrite_usage = await rewrite_query(
                router.current.model, router.current.params.model, history, request.query
            )
        usage = _add(usage, rewrite_usage)
        trace.add(
            "rewrite",
            step,
            skipped=not history,
            changed=query != request.query,
            query=query,
            inputTokens=rewrite_usage.input_tokens,
            outputTokens=rewrite_usage.output_tokens,
        )
        if query != request.query:
            yield "rewrite", {"query": query}

        step = trace.clock()
        result = await retriever.retrieve(request, query)
        trace.add(
            "retrieve",
            step,
            sources=len(result.sources),
            fallbackReason=result.fallback_reason,
            topK=request.retrieval.top_k,
            candidateK=request.retrieval.candidate_k,
            **result.debug,
        )
        yield "sources", {"sources": [s.to_wire() for s in result.sources]}

        if result.fallback_reason and assistant.answer_mode is AnswerMode.STRICT:
            yield "token", {"delta": assistant.fallback_message}
            yield done("FALLBACK", assistant.fallback_message, fallbackReason=result.fallback_reason, grounded=False)
            return

        has_context = bool(result.sources)
        system = build_system_prompt(assistant, has_context=has_context)
        messages = [*history, ChatMessage("user", build_user_message(request.query, result.context))]
        gen = _Generation()
        step = trace.clock()
        async for event in generate(system, messages, gen):
            yield event
        generation_step(step, gen, "grounded" if has_context else "ungrounded")
        usage = _add(usage, gen.usage)

        if gen.finish_reason == "refusal" or not gen.text:
            reason = "refusal" if gen.finish_reason == "refusal" else "empty_answer"
            yield done("FALLBACK", assistant.fallback_message, fallbackReason=reason, grounded=False)
            return

        citations = extract_citations(gen.text, len(result.sources))
        yield done(
            "COMPLETED",
            gen.text,
            citations=citations,
            grounded=bool(citations),
            truncated=gen.finish_reason in ("length", "max_tokens"),
            fallbackReason=result.fallback_reason,
        )
    except ProviderError as exc:
        log.warning("chat.provider_error", code=exc.code, error=exc.message, run_id=str(request.run_id))
        trace.add("error", started, code=exc.code)
        yield "error", {"code": exc.code, "message": exc.message, "trace": trace.to_wire()}
