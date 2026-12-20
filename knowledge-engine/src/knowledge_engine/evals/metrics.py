"""Per-case scoring and per-group aggregation. Pure functions — no I/O, no providers."""

import math
from collections.abc import Callable, Iterable

from pydantic import BaseModel, Field

from knowledge_engine.evals.golden import GoldenCase, normalize


class RetrievedPassage(BaseModel):
    index: int
    document_name: str
    content: str
    score: float


class CaseRun(BaseModel):
    """What the chat pipeline produced for one golden case."""

    status: str  # COMPLETED | FALLBACK | ERROR
    answer: str = ""
    rewritten_query: str | None = None
    passages: list[RetrievedPassage] = Field(default_factory=list)
    citations: list[int] = Field(default_factory=list)
    fallback_reason: str | None = None
    retrieval_debug: dict[str, object] = Field(default_factory=dict)
    latency_ms: int | None = None
    ttft_ms: int | None = None
    input_tokens: int | None = None
    output_tokens: int | None = None
    error: str | None = None


class CaseScore(BaseModel):
    hit: bool | None = None
    doc_hit: bool | None = None
    reciprocal_rank: float | None = None
    snippet_recall: float | None = None
    fallback_correct: bool
    citation_precision: float | None = None
    correctness: float | None = None
    faithfulness: float | None = None
    judge_reason: str | None = None


class CaseResult(BaseModel):
    id: str
    group: str
    question: str
    expected_answer: str | None = None
    run: CaseRun
    score: CaseScore


class GroupSummary(BaseModel):
    group: str
    cases: int
    hit_at_k: float | None = None
    doc_hit_at_k: float | None = None
    mrr: float | None = None
    snippet_recall: float | None = None
    fallback_accuracy: float | None = None
    citation_precision: float | None = None
    correctness: float | None = None
    faithfulness: float | None = None
    latency_p95_ms: float | None = None
    ttft_p95_ms: float | None = None
    avg_tokens: float | None = None
    errors: int = 0


# (field, label, higher_is_better, is_ratio) — thứ tự cột trong báo cáo.
METRICS: list[tuple[str, str, bool, bool]] = [
    ("hit_at_k", "hit@k", True, True),
    ("doc_hit_at_k", "doc_hit@k", True, True),
    ("mrr", "MRR", True, True),
    ("snippet_recall", "snippet recall", True, True),
    ("fallback_accuracy", "fallback acc", True, True),
    ("citation_precision", "citation prec", True, True),
    ("correctness", "correctness", True, True),
    ("faithfulness", "faithfulness", True, True),
    ("latency_p95_ms", "latency p95 (ms)", False, False),
    ("ttft_p95_ms", "TTFT p95 (ms)", False, False),
    ("avg_tokens", "tokens/câu", False, False),
]
OVERALL = "overall"


def _contains_any(text: str, needles: list[str]) -> bool:
    haystack = normalize(text)
    return any(n in haystack for n in needles)


def score_retrieval(case: GoldenCase, run: CaseRun, k: int) -> CaseScore:
    """Retrieval + behaviour metrics. Judge fields are filled later by `judge.py`."""

    fallback_correct = run.status != "ERROR" and case.expect_fallback == (run.status == "FALLBACK")
    score = CaseScore(fallback_correct=fallback_correct)
    if not case.needs_retrieval or not case.expected_snippets:
        return score

    snippets = [normalize(s) for s in case.expected_snippets]
    top = run.passages[:k]
    rank = next((i for i, p in enumerate(top, start=1) if _contains_any(p.content, snippets)), None)
    joined = normalize("\n".join(p.content for p in top))
    score.hit = rank is not None
    score.reciprocal_rank = 1.0 / rank if rank else 0.0
    score.snippet_recall = sum(1 for s in snippets if s in joined) / len(snippets)
    expected_docs = set(case.expected_documents)
    score.doc_hit = any(p.document_name in expected_docs for p in top) if expected_docs else None

    if run.status == "COMPLETED" and run.citations:
        by_index = {p.index: p for p in run.passages}
        cited = [by_index[c] for c in run.citations if c in by_index]
        if cited:
            correct = sum(1 for p in cited if _contains_any(p.content, snippets))
            score.citation_precision = correct / len(cited)
    return score


def percentile(values: Iterable[float], q: float) -> float | None:
    """Nearest-rank percentile (q in 0..100)."""

    ordered = sorted(values)
    if not ordered:
        return None
    rank = max(1, math.ceil(q / 100 * len(ordered)))
    return float(ordered[rank - 1])


def _mean(values: Iterable[float | bool | None]) -> float | None:
    present = [float(v) for v in values if v is not None]
    return sum(present) / len(present) if present else None


def _summarise(group: str, results: list[CaseResult]) -> GroupSummary:
    def scores(get: Callable[[CaseScore], float | bool | None]) -> float | None:
        return _mean(get(r.score) for r in results)

    tokens = [
        (r.run.input_tokens or 0) + (r.run.output_tokens or 0)
        for r in results
        if r.run.input_tokens is not None or r.run.output_tokens is not None
    ]
    return GroupSummary(
        group=group,
        cases=len(results),
        hit_at_k=scores(lambda s: s.hit),
        doc_hit_at_k=scores(lambda s: s.doc_hit),
        mrr=scores(lambda s: s.reciprocal_rank),
        snippet_recall=scores(lambda s: s.snippet_recall),
        fallback_accuracy=scores(lambda s: s.fallback_correct),
        citation_precision=scores(lambda s: s.citation_precision),
        correctness=scores(lambda s: s.correctness),
        faithfulness=scores(lambda s: s.faithfulness),
        latency_p95_ms=percentile((r.run.latency_ms for r in results if r.run.latency_ms is not None), 95),
        ttft_p95_ms=percentile((r.run.ttft_ms for r in results if r.run.ttft_ms is not None), 95),
        avg_tokens=_mean(tokens) if tokens else None,
        errors=sum(1 for r in results if r.run.status == "ERROR"),
    )


def aggregate(results: list[CaseResult]) -> list[GroupSummary]:
    """One summary per group (in first-seen order) followed by the overall summary."""

    groups: dict[str, list[CaseResult]] = {}
    for result in results:
        groups.setdefault(result.group, []).append(result)
    return [*(_summarise(g, rs) for g, rs in groups.items()), _summarise(OVERALL, results)]


class EvalResult(BaseModel):
    """One eval run, serialised to `evals/results/*.json` and compared across runs."""

    golden: str
    knowledge_base: str
    label: str
    started_at: str
    config: dict[str, object]
    summary: list[GroupSummary]
    cases: list[CaseResult]

    def group(self, name: str) -> GroupSummary | None:
        return next((g for g in self.summary if g.group == name), None)
