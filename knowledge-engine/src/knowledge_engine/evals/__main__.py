"""CLI: `uv run python -m knowledge_engine.evals {validate,run,sweep,compare}`. See README § Eval."""

import argparse
import asyncio
import sys
from collections.abc import Sequence
from datetime import UTC, datetime
from pathlib import Path

from knowledge_engine.config import Settings
from knowledge_engine.deps import Deps, build_deps
from knowledge_engine.evals.golden import GoldenSetError, LoadedGoldenSet, load_golden, validate_golden
from knowledge_engine.evals.judge import Judge
from knowledge_engine.evals.metrics import OVERALL, EvalResult
from knowledge_engine.evals.model_refs import ModelRefError, parse_model_ref
from knowledge_engine.evals.report import (
    DEFAULT_MAX_REGRESSION_PP,
    find_regressions,
    render_comparison,
    render_run,
    render_sweep,
)
from knowledge_engine.evals.runner import (
    EvalConfig,
    RetrievalProbe,
    eval_scope,
    index_corpus,
    probe_retrieval,
    run_eval,
    sweep_thresholds,
    threshold_range,
)
from knowledge_engine.logging import configure_logging
from knowledge_engine.schemas import AnswerMode, ProviderType

EVALS_DIR = Path("evals")
RESULTS_DIR = EVALS_DIR / "results"


def _golden_paths(values: Sequence[str]) -> list[Path]:
    if values:
        return [Path(v) for v in values]
    return sorted(EVALS_DIR.glob("*.yaml"))


def cmd_validate(args: argparse.Namespace) -> int:
    paths = _golden_paths(args.golden)
    if not paths:
        print(f"Không tìm thấy golden set nào trong {EVALS_DIR}/", file=sys.stderr)
        return 1
    failed = False
    for path in paths:
        try:
            golden = load_golden(path)
        except GoldenSetError as exc:
            print(f"✗ {exc}")
            failed = True
            continue
        report = validate_golden(golden)
        status = "✓" if report.ok else "✗"
        print(f"{status} {path} — {len(golden.data.cases)} câu, corpus {len(golden.corpus_files())} tệp")
        for error in report.errors:
            print(f"  lỗi: {error}")
        for warning in report.warnings:
            print(f"  cảnh báo: {warning}")
        failed = failed or not report.ok
    return 1 if failed else 0


def _config(args: argparse.Namespace) -> EvalConfig:
    chat = parse_model_ref(args.chat)
    embedding = parse_model_ref(args.embedding)
    dims = args.embedding_dims
    if dims is None:
        if embedding.provider.type is not ProviderType.MOCK:
            raise ModelRefError("--embedding-dims bắt buộc với embedding thật (vd. 1536 cho text-embedding-3-small)")
        dims = 256
    judge_ref = getattr(args, "judge", None)
    return EvalConfig(
        chat=chat,
        embedding=embedding,
        embedding_dimensions=dims,
        rerank=parse_model_ref(args.rerank) if args.rerank else None,
        judge=parse_model_ref(judge_ref) if judge_ref else None,
        top_k=args.top_k,
        candidate_k=args.candidate_k,
        score_threshold=getattr(args, "threshold", 0.3),
        neighbor_window=args.neighbor_window,
        answer_mode=AnswerMode(getattr(args, "mode", "STRICT")),
        chunk_size=args.chunk_size,
        chunk_overlap=args.chunk_overlap,
        max_tokens=getattr(args, "max_tokens", 2048),
        reasoning_effort=getattr(args, "reasoning_effort", None),
        concurrency=getattr(args, "concurrency", 4),
        only=frozenset(x.strip() for x in args.only.split(",") if x.strip()) if args.only else None,
        label=getattr(args, "label", "run"),
    )


def _load_checked(path: str) -> LoadedGoldenSet:
    golden = load_golden(Path(path))
    report = validate_golden(golden)
    if not report.ok:
        details = "\n  ".join(report.errors)
        raise GoldenSetError(f"Golden set không hợp lệ — chạy `validate` để xem chi tiết:\n  {details}")
    return golden


async def _prepare(args: argparse.Namespace, golden: LoadedGoldenSet, config: EvalConfig) -> Deps:
    deps = build_deps(Settings())
    scope = eval_scope(golden, config)
    print(f"Index corpus {golden.corpus_dir.name} (KB {scope.knowledge_base_id}) …")
    try:
        for item in await index_corpus(deps.ingestion, golden, config, scope, reindex=args.reindex):
            state = "không đổi, bỏ qua" if item.chunks is None else f"{item.chunks} chunk"
            print(f"  {item.filename}: {state}")
    except BaseException:
        await deps.aclose()
        raise
    return deps


async def _run(args: argparse.Namespace, golden: LoadedGoldenSet, config: EvalConfig) -> EvalResult:
    deps = await _prepare(args, golden, config)
    try:
        judge = None
        if config.judge:
            judge = Judge(
                deps.providers.chat(config.judge.provider),
                config.judge.model,
                send_temperature=config.judge.provider.type is not ProviderType.ANTHROPIC,
            )
        scope = eval_scope(golden, config)
        return await run_eval(golden, config, scope, deps.retriever, deps.providers.chat, judge, progress=print)
    finally:
        await deps.aclose()


def cmd_run(args: argparse.Namespace) -> int:
    golden = _load_checked(args.golden)
    config = _config(args)
    if config.judge and config.judge.describe() == config.chat.describe():
        print("⚠️  Judge trùng model sinh câu trả lời — kết quả correctness dễ thiên lệch.", file=sys.stderr)
    base = _load_result(args.baseline) if args.baseline else None
    result = asyncio.run(_run(args, golden, config))

    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    stem = f"{datetime.now(UTC):%Y%m%d-%H%M%S}-{golden.data.knowledge_base}-{config.label}"
    json_path = out_dir / f"{stem}.json"
    md_path = out_dir / f"{stem}.md"
    json_path.write_text(result.model_dump_json(indent=2), encoding="utf-8")
    md_path.write_text(render_run(result), encoding="utf-8")
    overall = result.group(OVERALL)
    print(f"\nKết quả: {json_path}\nBáo cáo: {md_path}")
    if overall:
        print(
            f"overall: hit@k={_pct(overall.hit_at_k)} MRR={_pct(overall.mrr)} "
            f"fallback_acc={_pct(overall.fallback_accuracy)} correctness={_pct(overall.correctness)} "
            f"errors={overall.errors}"
        )
    if base is not None:
        print("\n" + render_comparison(base, result, args.max_regression))
        if find_regressions(base, result, args.max_regression):
            return 2
    return 0


def _load_result(path: str) -> EvalResult:
    return EvalResult.model_validate_json(Path(path).read_text(encoding="utf-8"))


async def _probe(args: argparse.Namespace, golden: LoadedGoldenSet, config: EvalConfig) -> list[RetrievalProbe]:
    deps = await _prepare(args, golden, config)
    try:
        return await probe_retrieval(golden, config, eval_scope(golden, config), deps.retriever, deps.providers.chat)
    finally:
        await deps.aclose()


def cmd_sweep(args: argparse.Namespace) -> int:
    golden = _load_checked(args.golden)
    config = _config(args)
    probes = asyncio.run(_probe(args, golden, config))
    points = sweep_thresholds(probes, threshold_range(args.start, args.stop, args.step))
    description = ", ".join(f"{k}=`{v}`" for k, v in config.describe().items() if v is not None and k != "judge")
    print(render_sweep(points, description))
    return 0


def cmd_compare(args: argparse.Namespace) -> int:
    base, head = _load_result(args.base), _load_result(args.head)
    report = render_comparison(base, head, args.max_regression)
    if args.out:
        Path(args.out).write_text(report, encoding="utf-8")
    print(report)
    return 2 if find_regressions(base, head, args.max_regression) else 0


def _pct(value: float | None) -> str:
    return "—" if value is None else f"{value * 100:.1f}%"


def _add_pipeline_options(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--golden", default=str(EVALS_DIR / "quy-che-noi-bo.yaml"))
    parser.add_argument("--chat", default="mock:mock", help="preset:model, vd. openai:gpt-5.4-mini")
    parser.add_argument("--embedding", default="mock:mock-embedding", help="preset:model")
    parser.add_argument("--embedding-dims", type=int, default=None)
    parser.add_argument("--rerank", default=None, help="preset:model, vd. jina:jina-reranker-v2-base-multilingual")
    parser.add_argument("--top-k", type=int, default=6)
    parser.add_argument("--candidate-k", type=int, default=None)
    parser.add_argument("--neighbor-window", type=int, default=1)
    parser.add_argument("--chunk-size", type=int, default=500)
    parser.add_argument("--chunk-overlap", type=int, default=60)
    parser.add_argument("--only", default=None, help="danh sách id cách nhau dấu phẩy")
    parser.add_argument("--reindex", action="store_true", help="index lại corpus kể cả khi checksum không đổi")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="python -m knowledge_engine.evals", description="Đánh giá chất lượng RAG")
    parser.add_argument("--log-level", default="WARNING")
    sub = parser.add_subparsers(dest="command", required=True)

    validate = sub.add_parser("validate", help="kiểm tra golden set (offline)")
    validate.add_argument("golden", nargs="*", help="mặc định: evals/*.yaml")

    run = sub.add_parser("run", help="chạy eval (cần Postgres + Qdrant)")
    _add_pipeline_options(run)
    run.add_argument("--judge", default=None, help="preset:model cho LLM-judge (nên khác --chat)")
    run.add_argument("--threshold", type=float, default=0.3)
    run.add_argument("--mode", choices=[m.value for m in AnswerMode], default="STRICT")
    run.add_argument("--max-tokens", type=int, default=2048)
    run.add_argument("--reasoning-effort", default=None)
    run.add_argument("--concurrency", type=int, default=4)
    run.add_argument("--label", default="run")
    run.add_argument("--out", default=str(RESULTS_DIR))
    run.add_argument("--baseline", default=None, help="JSON lần chạy trước → so sánh + exit 2 nếu hồi quy")
    run.add_argument("--max-regression", type=float, default=DEFAULT_MAX_REGRESSION_PP)

    sweep = sub.add_parser("sweep", help="quét score_threshold (chỉ retrieval)")
    _add_pipeline_options(sweep)
    sweep.add_argument("--start", type=float, default=0.15)
    sweep.add_argument("--stop", type=float, default=0.5)
    sweep.add_argument("--step", type=float, default=0.05)

    compare = sub.add_parser("compare", help="so sánh 2 kết quả JSON; exit 2 nếu hồi quy")
    compare.add_argument("base")
    compare.add_argument("head")
    compare.add_argument("--max-regression", type=float, default=DEFAULT_MAX_REGRESSION_PP)
    compare.add_argument("--out", default=None)
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure:
            reconfigure(encoding="utf-8")  # console Windows mặc định cp1252
    args = build_parser().parse_args(argv)
    configure_logging(args.log_level)
    try:
        match args.command:
            case "validate":
                return cmd_validate(args)
            case "compare":
                return cmd_compare(args)
            case "run":
                return cmd_run(args)
            case "sweep":
                return cmd_sweep(args)
    except (GoldenSetError, ModelRefError, ValueError, OSError) as exc:
        print(f"Lỗi: {exc}", file=sys.stderr)
        return 1
    return 1


if __name__ == "__main__":
    sys.exit(main())
