"""Offline tests for the eval toolkit (golden validation, metrics, judge parsing, reports, runner with fakes)."""

from collections.abc import AsyncIterator
from pathlib import Path
from uuid import uuid4

import pytest

from knowledge_engine.evals.__main__ import main
from knowledge_engine.evals.golden import GoldenCase, load_golden, normalize, validate_golden
from knowledge_engine.evals.judge import Judge, build_judge_message, parse_verdict
from knowledge_engine.evals.metrics import (
    OVERALL,
    CaseResult,
    CaseRun,
    CaseScore,
    EvalResult,
    RetrievedPassage,
    aggregate,
    percentile,
    score_retrieval,
)
from knowledge_engine.evals.model_refs import ModelRefError, parse_model_ref
from knowledge_engine.evals.report import find_regressions, render_comparison, render_run, render_sweep
from knowledge_engine.evals.runner import (
    EvalConfig,
    RetrievalProbe,
    best_threshold,
    build_request,
    eval_scope,
    run_case,
    run_eval,
    sweep_thresholds,
    threshold_range,
)
from knowledge_engine.providers.base import ChatChunk, ChatMessage, ChatParams, ProviderError
from knowledge_engine.providers.mock import MockChat
from knowledge_engine.retrieval.context import render_context
from knowledge_engine.retrieval.retriever import RetrievalResult
from knowledge_engine.schemas import ChatRequest, ProviderType, Source

EVALS_DIR = Path(__file__).resolve().parents[2] / "evals"


# ------------------------------------------------------------------ golden


def test_shipped_golden_set_is_valid() -> None:
    golden = load_golden(EVALS_DIR / "quy-che-noi-bo.yaml")
    report = validate_golden(golden)
    assert report.errors == []
    assert report.warnings == []
    assert len(golden.data.cases) >= 50


def write_golden(tmp_path: Path, cases_yaml: str) -> Path:
    corpus = tmp_path / "corpus"
    corpus.mkdir()
    (corpus / "a.md").write_text("# A\n\nThời gian thử việc không quá 60\n  ngày đối với kỹ sư.\n", encoding="utf-8")
    path = tmp_path / "set.yaml"
    path.write_text(f"knowledge_base: test-kb\ncorpus: corpus\ncases:\n{cases_yaml}", encoding="utf-8")
    return path


def test_validator_reports_broken_cases(tmp_path: Path) -> None:
    path = write_golden(
        tmp_path,
        """
  - id: X-1
    group: fact_lookup
    question: "q"
    expected_answer: "a"
    expected_documents: [a.md]
    expected_snippets: ["KHÔNG QUÁ 60 ngày"]
  - id: X-1
    group: fact_lookup
    question: "q"
    expected_answer: "a"
    expected_documents: [missing.md]
    expected_snippets: ["không có trong tài liệu"]
  - id: U-1
    group: unanswerable
    question: "q"
    expected_snippets: ["x"]
  - id: H-1
    group: follow_up
    question: "q"
    expected_answer: "a"
    expected_documents: [a.md]
    expected_snippets: ["kỹ sư"]
""",
    )
    report = validate_golden(load_golden(path), min_cases=1)
    joined = "\n".join(report.errors)
    assert "[X-1] id trùng lặp" in joined
    assert "missing.md" in joined
    assert "không có trong tài liệu" in joined
    assert "[U-1] nhóm unanswerable phải có expect_fallback" in joined
    assert "[H-1] nhóm follow_up cần history" in joined
    # Snippet đầu khớp dù khác hoa/thường và bị xuống dòng trong tài liệu.
    assert "KHÔNG QUÁ 60" not in joined
    assert report.warnings  # phân bổ nhóm lệch xa mục tiêu


def test_load_golden_rejects_unknown_fields(tmp_path: Path) -> None:
    path = write_golden(tmp_path, '  - {id: A, group: fact_lookup, question: "q", typo_field: 1}\n')
    with pytest.raises(Exception, match="typo_field"):
        load_golden(path)


def test_normalize_collapses_case_and_whitespace() -> None:
    assert normalize("Không  QUÁ\n  60 ngày") == "không quá 60 ngày"


# ------------------------------------------------------------------ metrics


def case(**overrides: object) -> GoldenCase:
    data: dict[str, object] = {
        "id": "F-1",
        "group": "fact_lookup",
        "question": "Thử việc bao lâu?",
        "expected_answer": "60 ngày",
        "expected_documents": ["quy-che.md"],
        "expected_snippets": ["không quá 60 ngày"],
    }
    data.update(overrides)
    return GoldenCase.model_validate(data)


def passage(index: int, content: str, doc: str = "quy-che.md") -> RetrievedPassage:
    return RetrievedPassage(index=index, document_name=doc, content=content, score=0.5)


def test_score_retrieval_rank_recall_and_citations() -> None:
    run = CaseRun(
        status="COMPLETED",
        passages=[passage(1, "Giờ làm việc 08:30", "khac.md"), passage(2, "Thử việc KHÔNG QUÁ 60\nngày.")],
        citations=[1, 2],
    )
    score = score_retrieval(case(), run, k=6)
    assert score.hit is True
    assert score.reciprocal_rank == 0.5
    assert score.snippet_recall == 1.0
    assert score.doc_hit is True
    assert score.citation_precision == 0.5
    assert score.fallback_correct is True


def test_score_retrieval_respects_k_and_partial_recall() -> None:
    run = CaseRun(status="COMPLETED", passages=[passage(1, "khác", "khac.md"), passage(2, "không quá 60 ngày")])
    score = score_retrieval(case(expected_snippets=["không quá 60 ngày", "30 ngày"]), run, k=1)
    assert score.hit is False
    assert score.reciprocal_rank == 0.0
    assert score.snippet_recall == 0.0
    assert score.doc_hit is False
    assert score.citation_precision is None


def test_fallback_correctness_by_group() -> None:
    unanswerable = case(group="unanswerable", expect_fallback=True, expected_snippets=[], expected_documents=[])
    assert score_retrieval(unanswerable, CaseRun(status="FALLBACK"), 6).fallback_correct is True
    assert score_retrieval(unanswerable, CaseRun(status="COMPLETED"), 6).fallback_correct is False
    assert score_retrieval(unanswerable, CaseRun(status="ERROR"), 6).fallback_correct is False
    assert score_retrieval(case(), CaseRun(status="FALLBACK"), 6).fallback_correct is False
    assert score_retrieval(unanswerable, CaseRun(status="FALLBACK"), 6).hit is None


def result(id_: str, group: str, score: CaseScore, latency: int = 100, tokens: int = 10) -> CaseResult:
    run = CaseRun(status="COMPLETED", latency_ms=latency, input_tokens=tokens, output_tokens=0)
    return CaseResult(id=id_, group=group, question="q", run=run, score=score)


def test_aggregate_per_group_and_overall() -> None:
    results = [
        result("a", "fact_lookup", CaseScore(hit=True, reciprocal_rank=1.0, fallback_correct=True), latency=100),
        result("b", "fact_lookup", CaseScore(hit=False, reciprocal_rank=0.0, fallback_correct=True), latency=300),
        result("c", "unanswerable", CaseScore(fallback_correct=False), latency=200),
    ]
    summary = {g.group: g for g in aggregate(results)}
    assert list(summary) == ["fact_lookup", "unanswerable", OVERALL]
    assert summary["fact_lookup"].hit_at_k == 0.5
    assert summary["unanswerable"].hit_at_k is None
    assert summary[OVERALL].fallback_accuracy == pytest.approx(2 / 3)
    assert summary[OVERALL].latency_p95_ms == 300
    assert summary[OVERALL].avg_tokens == 10


def test_percentile_nearest_rank() -> None:
    assert percentile([], 95) is None
    assert percentile([5, 1, 3], 50) == 3
    assert percentile(range(1, 101), 95) == 95


# ------------------------------------------------------------------ judge


@pytest.mark.parametrize(
    ("text", "expected"),
    [
        ('{"correctness": 1, "faithfulness": 0.9, "reason": "ok"}', (1.0, 0.9)),
        ('Kết quả:\n```json\n{"correctness": 0.4, "faithfulness": 1.7}\n```', (0.5, 1.0)),
        ('{"correctness": "0", "faithfulness": -1}', (0.0, 0.0)),
    ],
)
def test_parse_verdict_tolerant(text: str, expected: tuple[float, float]) -> None:
    verdict = parse_verdict(text)
    assert verdict is not None
    assert (verdict.correctness, verdict.faithfulness) == expected


@pytest.mark.parametrize("text", ["không có json", '{"faithfulness": 1}', "{not json}", '{"correctness": "NaN"}'])
def test_parse_verdict_rejects_garbage(text: str) -> None:
    assert parse_verdict(text) is None


class ScriptedChat:
    def __init__(self, reply: str | Exception) -> None:
        self.reply = reply
        self.calls: list[tuple[str, list[ChatMessage], ChatParams]] = []

    async def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]:
        self.calls.append((system, messages, params))
        if isinstance(self.reply, Exception):
            raise self.reply
        yield ChatChunk(delta=self.reply, finish_reason="stop")

    async def list_models(self) -> list[str]:
        return []


async def test_judge_calls_model_with_cited_sources_only() -> None:
    llm = ScriptedChat('{"correctness": 1, "faithfulness": 1, "reason": "đúng"}')
    run = CaseRun(
        status="COMPLETED",
        answer="60 ngày [2]",
        passages=[passage(1, "NGUỒN-KHÔNG-TRÍCH"), passage(2, "không quá 60 ngày")],
        citations=[2],
    )
    verdict = await Judge(llm, "judge-model").evaluate(case(), run)
    assert verdict is not None and verdict.correctness == 1.0
    _, messages, params = llm.calls[0]
    assert "không quá 60 ngày" in messages[0].content
    assert "NGUỒN-KHÔNG-TRÍCH" not in messages[0].content
    assert params.temperature == 0.0


async def test_judge_shortcuts_and_failures() -> None:
    llm = ScriptedChat(ProviderError("provider_unavailable", "down"))
    judge = Judge(llm, "m", send_temperature=False)
    fallback = await judge.evaluate(case(), CaseRun(status="FALLBACK"))
    assert fallback is not None and fallback.correctness == 0.0 and fallback.faithfulness is None
    assert await judge.evaluate(case(expected_answer=None), CaseRun(status="COMPLETED")) is None
    assert await judge.evaluate(case(), CaseRun(status="COMPLETED", answer="x")) is None  # provider lỗi
    assert llm.calls[0][2].temperature is None


def test_build_judge_message_without_citations() -> None:
    assert "không trích dẫn nguồn nào" in build_judge_message(case(), CaseRun(status="COMPLETED", answer="60"))


# ------------------------------------------------------------------ model refs


def test_parse_model_ref_presets() -> None:
    ref = parse_model_ref("openai:gpt-5.4-mini", {"OPENAI_API_KEY": "sk-test"})
    assert ref.provider.type is ProviderType.OPENAI_COMPATIBLE
    assert ref.provider.api_key == "sk-test"
    assert ref.describe() == "openai:gpt-5.4-mini"
    assert "sk-test" not in repr(ref)

    ollama = parse_model_ref("ollama:qwen3:8b", {"OLLAMA_BASE_URL": "http://gpu:11434/v1"})
    assert ollama.model == "qwen3:8b"
    assert ollama.provider.base_url == "http://gpu:11434/v1"
    assert ollama.provider.api_key is None

    assert parse_model_ref("mock:mock", {}).provider.type is ProviderType.MOCK


@pytest.mark.parametrize(
    ("value", "message"),
    [
        ("gpt-5", "preset:model"),
        ("openai:", "preset:model"),
        ("nope:model", "không hỗ trợ"),
        ("anthropic:claude-opus-5-5", "ANTHROPIC_API_KEY"),
        ("custom:my-model", "CUSTOM_BASE_URL"),
    ],
)
def test_parse_model_ref_errors(value: str, message: str) -> None:
    with pytest.raises(ModelRefError, match=message):
        parse_model_ref(value, {})


# ------------------------------------------------------------------ runner (fake retriever + MockChat)


class FakeRetriever:
    def __init__(self, passages: dict[str, str]) -> None:
        self.passages = passages  # document name → content
        self.queries: list[str] = []

    async def retrieve(self, request: ChatRequest, query: str) -> RetrievalResult:
        self.queries.append(query)
        if "phở" in query:
            return RetrievalResult([], "", "low_score", {"candidates": 3, "topDense": 0.1})
        sources = [
            Source(
                index=i,
                chunk_id=uuid4(),
                document_id=uuid4(),
                document_name=name,
                snippet=content[:20],
                score=0.8,
            )
            for i, (name, content) in enumerate(self.passages.items(), start=1)
        ]
        contents = list(self.passages.values())
        return RetrievalResult(sources, render_context(sources, contents), None, {"candidates": 3}, contents)


def mock_config(**overrides: object) -> EvalConfig:
    mock = parse_model_ref("mock:mock", {})
    config = EvalConfig(chat=mock, embedding=parse_model_ref("mock:mock-embedding", {}), embedding_dimensions=256)
    for key, value in overrides.items():
        setattr(config, key, value)
    return config


def golden_set():  # type: ignore[no-untyped-def]
    return load_golden(EVALS_DIR / "quy-che-noi-bo.yaml")


async def test_run_case_records_passages_citations_and_timing() -> None:
    golden = golden_set()
    config = mock_config()
    scope = eval_scope(golden, config)
    target = next(c for c in golden.data.cases if c.id == "F-001")
    retriever = FakeRetriever(
        {"quy-che-nhan-su.md": "Thời gian thử việc không quá 60 ngày đối với vị trí kỹ sư phần mềm."}
    )
    request = build_request(target, config, scope, config.retrieval_spec())
    run = await run_case(request, retriever, lambda _: MockChat())
    assert run.status == "COMPLETED"
    assert run.citations == [1]
    assert run.passages[0].content.startswith("Thời gian thử việc")
    assert run.ttft_ms is not None and run.latency_ms is not None
    assert run.output_tokens and run.output_tokens > 0
    score = score_retrieval(target, run, config.top_k)
    assert (score.hit, score.reciprocal_rank, score.citation_precision) == (True, 1.0, 1.0)


async def test_run_case_turns_exceptions_into_error_status() -> None:
    class Exploding:
        async def retrieve(self, request: ChatRequest, query: str) -> RetrievalResult:
            raise RuntimeError("qdrant down")

    golden = golden_set()
    config = mock_config()
    request = build_request(golden.data.cases[0], config, eval_scope(golden, config), config.retrieval_spec())
    run = await run_case(request, Exploding(), lambda _: MockChat())
    assert run.status == "ERROR"
    assert run.error is not None and "qdrant down" in run.error


async def test_run_eval_end_to_end_with_fakes(tmp_path: Path) -> None:
    golden = golden_set()
    config = mock_config(only=frozenset({"F-001", "U-008", "S-001", "H-001"}), concurrency=2, label="unit")
    retriever = FakeRetriever(
        {
            "quy-che-nhan-su.md": "Thời gian thử việc không quá 60 ngày đối với vị trí kỹ sư phần mềm. "
            "Thời gian thử việc không quá 30 ngày đối với các vị trí còn lại."
        }
    )
    lines: list[str] = []
    outcome = await run_eval(
        golden, config, eval_scope(golden, config), retriever, lambda _: MockChat(), None, lines.append
    )

    assert [c.id for c in outcome.cases] == [c.id for c in golden.data.cases if c.id in config.only]  # giữ thứ tự
    by_id = {c.id: c for c in outcome.cases}
    assert by_id["U-008"].run.status == "FALLBACK" and by_id["U-008"].score.fallback_correct
    assert by_id["S-001"].run.passages == []
    assert by_id["H-001"].score.hit is True
    assert len(lines) == 4
    assert outcome.group(OVERALL) is not None
    assert outcome.config["chat"] == "mock:mock"

    report = render_run(outcome)
    assert "# Eval `quy-che-noi-bo` — unit" in report
    assert "| **overall** |" in report

    # JSON round-trip + CLI compare (không hồi quy với chính nó)
    path = tmp_path / "r.json"
    path.write_text(outcome.model_dump_json(), encoding="utf-8")
    assert EvalResult.model_validate_json(path.read_text(encoding="utf-8")) == outcome
    assert main(["compare", str(path), str(path)]) == 0


def test_eval_scope_is_deterministic_and_config_dependent() -> None:
    golden = golden_set()
    a, b = eval_scope(golden, mock_config()), eval_scope(golden, mock_config())
    assert a == b
    assert eval_scope(golden, mock_config(chunk_size=800)).knowledge_base_id != a.knowledge_base_id
    assert mock_config().effective_candidate_k == 30
    assert mock_config(top_k=10).effective_candidate_k == 50


# ------------------------------------------------------------------ reports / sweep


def summary_result(label: str, hit: float, fallback: float) -> EvalResult:
    cases = [
        result("a", "fact_lookup", CaseScore(hit=hit >= 1, fallback_correct=True)),
        result("b", "fact_lookup", CaseScore(hit=hit >= 0.5, fallback_correct=True)),
        result("u", "unanswerable", CaseScore(fallback_correct=fallback >= 1)),
    ]
    return EvalResult(
        golden="g.yaml",
        knowledge_base="kb",
        label=label,
        started_at="2026-12-05T00:00:00+00:00",
        config={"topK": 6 if label == "base" else 8},
        summary=aggregate(cases),
        cases=cases,
    )


def test_find_regressions_flags_drops_over_threshold(tmp_path: Path) -> None:
    base, head = summary_result("base", 1.0, 1.0), summary_result("head", 0.5, 1.0)
    regressions = find_regressions(base, head)
    assert {(r.group, r.metric) for r in regressions} == {("fact_lookup", "hit@k"), (OVERALL, "hit@k")}
    assert find_regressions(head, base) == []  # cải thiện không phải hồi quy

    report = render_comparison(base, head)
    assert "Hồi quy quá 2 điểm" in report
    assert "topK: `6` → `8`" in report
    assert "a: đạt → trượt" in report

    base_path, head_path = tmp_path / "base.json", tmp_path / "head.json"
    base_path.write_text(base.model_dump_json(), encoding="utf-8")
    head_path.write_text(head.model_dump_json(), encoding="utf-8")
    assert main(["compare", str(base_path), str(head_path)]) == 2


def test_sweep_picks_balanced_threshold() -> None:
    probes = [
        RetrievalProbe(id="f1", group="fact_lookup", expect_fallback=False, hit=True, candidates=5,
                       top_dense=0.45, top_rerank=None, lexical_coverage=0.2),
        RetrievalProbe(id="f2", group="fact_lookup", expect_fallback=False, hit=True, candidates=5,
                       top_dense=0.32, top_rerank=None, lexical_coverage=0.2),
        RetrievalProbe(id="u1", group="unanswerable", expect_fallback=True, hit=None, candidates=5,
                       top_dense=0.28, top_rerank=None, lexical_coverage=0.1),
        RetrievalProbe(id="u2", group="unanswerable", expect_fallback=True, hit=None, candidates=0,
                       top_dense=0.0, top_rerank=None, lexical_coverage=0.0),
    ]  # fmt: skip
    points = sweep_thresholds(probes, threshold_range(0.15, 0.5, 0.05))
    assert [p.threshold for p in points][:3] == [0.15, 0.2, 0.25]
    at = {p.threshold: p for p in points}
    assert at[0.25].unanswerable_fallback_rate == 0.5 and at[0.25].answerable_hit_rate == 1.0
    assert at[0.3].unanswerable_fallback_rate == 1.0 and at[0.3].answerable_hit_rate == 1.0
    assert at[0.4].false_fallback_rate == 0.5
    best = best_threshold(points)
    assert best is not None and best.threshold == 0.3
    assert "Đề xuất `scoreThreshold = 0.30`" in render_sweep(points, "test")


def test_threshold_range_validation() -> None:
    assert threshold_range(0.1, 0.2, 0.05) == [0.1, 0.15, 0.2]
    with pytest.raises(ValueError):
        threshold_range(0.5, 0.1, 0.05)


def test_cli_validate_shipped_sets(capsys: pytest.CaptureFixture[str]) -> None:
    assert main(["validate", str(EVALS_DIR / "quy-che-noi-bo.yaml")]) == 0
    assert "50 câu" in capsys.readouterr().out
