"""Eval runner: index the golden corpus, run every case through the real chat pipeline, score, (judge).

Uses the production code paths (`IngestionService.index_bytes`, `HybridRetriever`, `run_chat`) against a dedicated
eval workspace, so results reflect what users get — only platform-api is bypassed.
"""

import asyncio
import hashlib
import time
import uuid
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from uuid import UUID

from pydantic import BaseModel

from knowledge_engine.chat.pipeline import ChatModelFactory, normalise_history, run_chat
from knowledge_engine.chat.rewrite import rewrite_query
from knowledge_engine.evals.golden import GoldenCase, LoadedGoldenSet, normalize
from knowledge_engine.evals.judge import Judge
from knowledge_engine.evals.metrics import CaseResult, CaseRun, EvalResult, RetrievedPassage, aggregate, score_retrieval
from knowledge_engine.evals.model_refs import ModelRef
from knowledge_engine.ingestion.pipeline import IngestionService
from knowledge_engine.retrieval.context import decide_fallback
from knowledge_engine.retrieval.retriever import RetrievalResult, Retriever
from knowledge_engine.schemas import (
    AnswerMode,
    AssistantSpec,
    ChatRequest,
    EmbeddingSpec,
    HistoryMessage,
    IngestionSpec,
    KnowledgeBaseRef,
    LlmSpec,
    RerankSpec,
    RetrievalSpec,
)

# Namespace cố định → id workspace/KB/tài liệu eval ổn định giữa các lần chạy (cho phép bỏ qua index lại).
EVAL_NAMESPACE = UUID("6f1c7a52-0d3e-5b8e-9a41-2c7d9e0b5f13")
FALLBACK_MESSAGE = "Xin lỗi, tài liệu hiện có chưa đề cập đến nội dung này."
Progress = Callable[[str], None]


@dataclass(slots=True)
class EvalConfig:
    chat: ModelRef
    embedding: ModelRef
    embedding_dimensions: int
    rerank: ModelRef | None = None
    judge: ModelRef | None = None
    top_k: int = 6
    candidate_k: int | None = None  # None → như platform-api: min(100, max(30, top_k * 5))
    score_threshold: float = 0.3
    neighbor_window: int = 1
    answer_mode: AnswerMode = AnswerMode.STRICT
    chunk_size: int = 500
    chunk_overlap: int = 60
    max_tokens: int = 2048
    reasoning_effort: str | None = None
    concurrency: int = 4
    only: frozenset[str] | None = None
    label: str = "run"

    @property
    def effective_candidate_k(self) -> int:
        return self.candidate_k or min(100, max(30, self.top_k * 5))

    def retrieval_spec(self, threshold: float | None = None) -> RetrievalSpec:
        rerank = RerankSpec(provider=self.rerank.provider, model=self.rerank.model) if self.rerank else None
        return RetrievalSpec(
            top_k=self.top_k,
            candidate_k=self.effective_candidate_k,
            score_threshold=self.score_threshold if threshold is None else threshold,
            neighbor_window=self.neighbor_window,
            rerank=rerank,
        )

    def embedding_spec(self) -> EmbeddingSpec:
        return EmbeddingSpec(
            provider=self.embedding.provider, model=self.embedding.model, dimensions=self.embedding_dimensions
        )

    def describe(self) -> dict[str, object]:
        """Config for the report — model names only, never keys or URLs."""

        return {
            "chat": self.chat.describe(),
            "embedding": f"{self.embedding.describe()}@{self.embedding_dimensions}",
            "rerank": self.rerank.describe() if self.rerank else None,
            "judge": self.judge.describe() if self.judge else None,
            "topK": self.top_k,
            "candidateK": self.effective_candidate_k,
            "scoreThreshold": self.score_threshold,
            "neighborWindow": self.neighbor_window,
            "answerMode": self.answer_mode.value,
            "chunkSize": self.chunk_size,
            "chunkOverlap": self.chunk_overlap,
            "maxTokens": self.max_tokens,
            "reasoningEffort": self.reasoning_effort,
        }


@dataclass(slots=True, frozen=True)
class EvalScope:
    workspace_id: UUID
    knowledge_base_id: UUID


def eval_scope(golden: LoadedGoldenSet, config: EvalConfig) -> EvalScope:
    """KB id depends on everything that changes the index, so different configs never overwrite each other."""

    workspace = uuid.uuid5(EVAL_NAMESPACE, "workspace")
    key = (
        f"kb/{golden.data.knowledge_base}/{config.embedding.describe()}/{config.embedding_dimensions}"
        f"/{config.chunk_size}/{config.chunk_overlap}"
    )
    return EvalScope(workspace, uuid.uuid5(EVAL_NAMESPACE, key))


def document_id(scope: EvalScope, filename: str) -> UUID:
    return uuid.uuid5(EVAL_NAMESPACE, f"{scope.knowledge_base_id}/{filename}")


@dataclass(slots=True)
class IndexedFile:
    filename: str
    chunks: int | None  # None = bỏ qua vì checksum không đổi


async def index_corpus(
    ingestion: IngestionService,
    golden: LoadedGoldenSet,
    config: EvalConfig,
    scope: EvalScope,
    *,
    reindex: bool = False,
) -> list[IndexedFile]:
    files: list[IndexedFile] = []
    for path in golden.corpus_files():
        data = path.read_bytes()
        checksum = hashlib.sha256(data).hexdigest()
        doc_id = document_id(scope, path.name)
        if not reindex and await ingestion.indexed_checksum(doc_id) == checksum:
            files.append(IndexedFile(path.name, None))
            continue
        spec = IngestionSpec(
            document_id=doc_id,
            workspace_id=scope.workspace_id,
            knowledge_base_id=scope.knowledge_base_id,
            filename=path.name,
            sha256=checksum,
            chunk_size=config.chunk_size,
            chunk_overlap=config.chunk_overlap,
            embedding=config.embedding_spec(),
        )
        result = await ingestion.index_bytes(spec, data)
        files.append(IndexedFile(path.name, result.chunk_count))
    return files


class RecordingRetriever:
    """Wraps a retriever to keep the last result (full passage contents) for scoring. One instance per case."""

    def __init__(self, inner: Retriever) -> None:
        self._inner = inner
        self.last: RetrievalResult | None = None

    async def retrieve(self, request: ChatRequest, query: str) -> RetrievalResult:
        self.last = await self._inner.retrieve(request, query)
        return self.last


def build_request(case: GoldenCase, config: EvalConfig, scope: EvalScope, retrieval: RetrievalSpec) -> ChatRequest:
    return ChatRequest(
        run_id=uuid.uuid4(),
        workspace_id=scope.workspace_id,
        query=case.question,
        history=[HistoryMessage(role=t.role, content=t.content) for t in case.history],
        assistant=AssistantSpec(name="Eval", answer_mode=config.answer_mode, fallback_message=FALLBACK_MESSAGE),
        llm=LlmSpec(
            provider=config.chat.provider,
            model=config.chat.model,
            max_tokens=config.max_tokens,
            reasoning_effort=config.reasoning_effort,
        ),
        knowledge_bases=[KnowledgeBaseRef(id=scope.knowledge_base_id, embedding=config.embedding_spec())],
        retrieval=retrieval,
    )


def passages_of(result: RetrievalResult | None) -> list[RetrievedPassage]:
    if result is None:
        return []
    contents = result.contents if len(result.contents) == len(result.sources) else [s.snippet for s in result.sources]
    return [
        RetrievedPassage(index=s.index, document_name=s.document_name, content=c, score=s.score)
        for s, c in zip(result.sources, contents, strict=True)
    ]


def _int(value: object) -> int | None:
    return value if isinstance(value, int) else None


async def run_case(request: ChatRequest, retriever: Retriever, chat_model_for: ChatModelFactory) -> CaseRun:
    recorder = RecordingRetriever(retriever)
    started = time.perf_counter()
    ttft: int | None = None
    rewritten: str | None = None
    done: dict[str, object] | None = None
    error: str | None = None
    try:
        async for name, data in run_chat(request, recorder, chat_model_for):
            if name == "token" and ttft is None:
                ttft = int((time.perf_counter() - started) * 1000)
            elif name == "rewrite":
                rewritten = str(data.get("query", ""))
            elif name == "done":
                done = data
            elif name == "error":
                error = f"{data.get('code')}: {data.get('message')}"
    except Exception as exc:  # eval không được dừng vì một câu lỗi
        error = f"{type(exc).__name__}: {exc}"

    elapsed = int((time.perf_counter() - started) * 1000)
    passages = passages_of(recorder.last)
    debug = dict(recorder.last.debug) if recorder.last else {}
    if done is None:
        return CaseRun(
            status="ERROR",
            error=error or "stream ended without done",
            rewritten_query=rewritten,
            passages=passages,
            retrieval_debug=debug,
            latency_ms=elapsed,
            ttft_ms=ttft,
        )
    usage = done.get("usage")
    usage = usage if isinstance(usage, dict) else {}
    citations = done.get("citations")
    reason = done.get("fallbackReason")
    return CaseRun(
        status=str(done.get("status", "ERROR")),
        answer=str(done.get("answer", "")),
        rewritten_query=rewritten,
        passages=passages,
        citations=[c for c in citations if isinstance(c, int)] if isinstance(citations, list) else [],
        fallback_reason=str(reason) if reason else None,
        retrieval_debug=debug,
        latency_ms=_int(done.get("latencyMs")) or elapsed,
        ttft_ms=ttft,
        input_tokens=_int(usage.get("inputTokens")),
        output_tokens=_int(usage.get("outputTokens")),
    )


def selected_cases(golden: LoadedGoldenSet, config: EvalConfig) -> list[GoldenCase]:
    cases = golden.data.cases
    if config.only:
        unknown = config.only - {c.id for c in cases}
        if unknown:
            raise ValueError(f"Không có case: {', '.join(sorted(unknown))}")
        cases = [c for c in cases if c.id in config.only]
    return cases


async def run_eval(
    golden: LoadedGoldenSet,
    config: EvalConfig,
    scope: EvalScope,
    retriever: Retriever,
    chat_model_for: ChatModelFactory,
    judge: Judge | None = None,
    progress: Progress | None = None,
) -> EvalResult:
    started_at = datetime.now(UTC).isoformat(timespec="seconds")
    cases = selected_cases(golden, config)
    retrieval = config.retrieval_spec()
    semaphore = asyncio.Semaphore(max(1, config.concurrency))
    results: list[CaseResult | None] = [None] * len(cases)

    async def one(i: int, case: GoldenCase) -> None:
        async with semaphore:
            run = await run_case(build_request(case, config, scope, retrieval), retriever, chat_model_for)
            score = score_retrieval(case, run, config.top_k)
            if judge is not None:
                verdict = await judge.evaluate(case, run)
                if verdict is not None:
                    score.correctness = verdict.correctness
                    score.faithfulness = verdict.faithfulness
                    score.judge_reason = verdict.reason
        results[i] = CaseResult(
            id=case.id,
            group=case.group,
            question=case.question,
            expected_answer=case.expected_answer,
            run=run,
            score=score,
        )
        if progress:
            progress(f"{case.id:<7} {run.status:<9} hit={_flag(score.hit)} fallback_ok={_flag(score.fallback_correct)}")

    async with asyncio.TaskGroup() as group:
        for i, case in enumerate(cases):
            group.create_task(one(i, case))

    done = [r for r in results if r is not None]
    return EvalResult(
        golden=golden.path.name,
        knowledge_base=golden.data.knowledge_base,
        label=config.label,
        started_at=started_at,
        config=config.describe(),
        summary=aggregate(done),
        cases=done,
    )


def _flag(value: bool | None) -> str:
    return "-" if value is None else ("✓" if value else "✗")


# ------------------------------------------------------------------ sweep score_threshold (CF-35)


class RetrievalProbe(BaseModel):
    """Threshold-independent retrieval outcome of one case (retrieved with threshold 0)."""

    id: str
    group: str
    expect_fallback: bool
    hit: bool | None
    candidates: int
    top_dense: float | None
    top_rerank: float | None
    lexical_coverage: float


class SweepPoint(BaseModel):
    threshold: float
    unanswerable_fallback_rate: float | None
    answerable_hit_rate: float | None
    false_fallback_rate: float | None
    balanced: float | None


def _float(value: object) -> float | None:
    return float(value) if isinstance(value, int | float) else None


async def probe_retrieval(
    golden: LoadedGoldenSet,
    config: EvalConfig,
    scope: EvalScope,
    retriever: Retriever,
    chat_model_for: ChatModelFactory,
) -> list[RetrievalProbe]:
    """One retrieval per case at threshold 0; the fallback gate is then replayed offline for every threshold."""

    retrieval = config.retrieval_spec(threshold=0.0)
    llm = chat_model_for(config.chat.provider)
    probes: list[RetrievalProbe] = []
    for case in selected_cases(golden, config):
        if case.group == "smalltalk":
            continue
        request = build_request(case, config, scope, retrieval)
        query, _ = await rewrite_query(llm, config.chat.model, normalise_history(request.history), case.question)
        result = await retriever.retrieve(request, query)
        hit: bool | None = None
        if case.expected_snippets:
            needles = [normalize(s) for s in case.expected_snippets]
            hit = any(any(n in normalize(p.content) for n in needles) for p in passages_of(result)[: config.top_k])
        candidates = result.debug.get("candidates")
        probes.append(
            RetrievalProbe(
                id=case.id,
                group=case.group,
                expect_fallback=case.expect_fallback,
                hit=hit,
                candidates=candidates if isinstance(candidates, int) else 0,
                top_dense=_float(result.debug.get("topDense")),
                top_rerank=_float(result.debug.get("topRerank")),
                lexical_coverage=_float(result.debug.get("lexicalCoverage")) or 0.0,
            )
        )
    return probes


def sweep_thresholds(probes: list[RetrievalProbe], thresholds: list[float]) -> list[SweepPoint]:
    points: list[SweepPoint] = []
    for threshold in thresholds:
        caught: list[bool] = []
        hits: list[bool] = []
        false_fallbacks: list[bool] = []
        for probe in probes:
            falls_back = (
                decide_fallback(
                    has_candidates=probe.candidates > 0,
                    threshold=threshold,
                    top_rerank=probe.top_rerank,
                    top_dense=probe.top_dense if probe.candidates > 0 else None,
                    top_lexical_coverage=probe.lexical_coverage,
                )
                is not None
            )
            if probe.expect_fallback:
                caught.append(falls_back)
            elif probe.hit is not None:
                hits.append(probe.hit and not falls_back)
                false_fallbacks.append(falls_back)
        caught_rate = _rate(caught)
        hit_rate = _rate(hits)
        balanced = (caught_rate + hit_rate) / 2 if caught_rate is not None and hit_rate is not None else None
        points.append(
            SweepPoint(
                threshold=round(threshold, 4),
                unanswerable_fallback_rate=caught_rate,
                answerable_hit_rate=hit_rate,
                false_fallback_rate=_rate(false_fallbacks),
                balanced=balanced,
            )
        )
    return points


def best_threshold(points: list[SweepPoint]) -> SweepPoint | None:
    scored = [p for p in points if p.balanced is not None]
    # Cân bằng cao nhất; hoà thì ưu tiên hit cao hơn rồi ngưỡng thấp hơn (ít từ chối nhầm).
    return max(scored, key=lambda p: (p.balanced or 0.0, p.answerable_hit_rate or 0.0, -p.threshold), default=None)


def _rate(values: list[bool]) -> float | None:
    return sum(values) / len(values) if values else None


def threshold_range(start: float, stop: float, step: float) -> list[float]:
    if step <= 0 or stop < start:
        raise ValueError("Khoảng quét không hợp lệ")
    count = round((stop - start) / step) + 1
    return [round(start + i * step, 4) for i in range(count)]
