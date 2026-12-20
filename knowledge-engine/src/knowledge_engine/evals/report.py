"""Markdown reports: one run, run-vs-run comparison (regression gate), threshold sweep."""

from dataclasses import dataclass

from knowledge_engine.evals.metrics import METRICS, OVERALL, CaseResult, EvalResult, GroupSummary
from knowledge_engine.evals.runner import SweepPoint, best_threshold

DEFAULT_MAX_REGRESSION_PP = 2.0
_MAX_FAILURES_LISTED = 40


def _fmt(value: float | None, ratio: bool) -> str:
    if value is None:
        return "—"
    return f"{value * 100:.1f}" if ratio else f"{value:.0f}"


def _row(cells: list[str]) -> str:
    return "| " + " | ".join(cells) + " |"


def _summary_table(summary: list[GroupSummary]) -> list[str]:
    header = ["Nhóm", "n", *(label for _, label, _, _ in METRICS), "lỗi"]
    lines = [_row(header), _row(["---"] * len(header))]
    for g in summary:
        name = f"**{g.group}**" if g.group == OVERALL else g.group
        cells = [_fmt(getattr(g, key), ratio) for key, _, _, ratio in METRICS]
        lines.append(_row([name, str(g.cases), *cells, str(g.errors)]))
    return lines


def _failure_reasons(case: CaseResult) -> list[str]:
    s, run = case.score, case.run
    reasons: list[str] = []
    if run.status == "ERROR":
        reasons.append(f"lỗi: {run.error}")
    if not s.fallback_correct and run.status != "ERROR":
        reasons.append(f"fallback sai (status={run.status}, lý do={run.fallback_reason})")
    if s.hit is False:
        reasons.append("không tìm thấy snippet trong top-k")
    if s.correctness is not None and s.correctness < 1:
        reasons.append(f"correctness={s.correctness:g}" + (f" — {s.judge_reason}" if s.judge_reason else ""))
    if s.citation_precision is not None and s.citation_precision < 1:
        reasons.append(f"citation precision={s.citation_precision:.2f}")
    return reasons


def _cell(text: str, limit: int = 160) -> str:
    flat = " ".join(text.split()).replace("|", "\\|")
    return flat if len(flat) <= limit else flat[: limit - 1] + "…"


def render_run(result: EvalResult) -> str:
    lines = [
        f"# Eval `{result.knowledge_base}` — {result.label}",
        "",
        f"- Golden set: `{result.golden}` · bắt đầu: {result.started_at}",
        "- Cấu hình: " + ", ".join(f"{k}=`{v}`" for k, v in result.config.items() if v is not None),
        "- Tỷ lệ hiển thị theo %; k = topK. hit@k/MRR chỉ tính câu có `expected_snippets`;"
        " correctness/faithfulness chỉ có khi bật `--judge`.",
        "",
        "## Tổng hợp",
        "",
        *_summary_table(result.summary),
        "",
    ]
    failures = [(c, r) for c in result.cases if (r := _failure_reasons(c))]
    lines += ["## Câu cần xem lại", ""]
    if not failures:
        lines.append("Không có. 🎉")
    else:
        lines += [_row(["Case", "Nhóm", "Câu hỏi", "Vấn đề", "Trả lời"]), _row(["---"] * 5)]
        for case, reasons in failures[:_MAX_FAILURES_LISTED]:
            lines.append(
                _row([case.id, case.group, _cell(case.question, 80), _cell("; ".join(reasons)), _cell(case.run.answer)])
            )
        if len(failures) > _MAX_FAILURES_LISTED:
            lines.append(f"\n… và {len(failures) - _MAX_FAILURES_LISTED} câu khác (xem file JSON).")
    return "\n".join(lines) + "\n"


@dataclass(slots=True, frozen=True)
class Regression:
    group: str
    metric: str
    base: float
    head: float

    @property
    def drop_pp(self) -> float:
        return (self.base - self.head) * 100


def find_regressions(
    base: EvalResult, head: EvalResult, max_regression_pp: float = DEFAULT_MAX_REGRESSION_PP
) -> list[Regression]:
    """Quality metrics (ratios, higher is better) that dropped more than `max_regression_pp` points in any group."""

    found: list[Regression] = []
    for head_group in head.summary:
        base_group = base.group(head_group.group)
        if base_group is None:
            continue
        for key, label, higher_is_better, ratio in METRICS:
            if not (ratio and higher_is_better):
                continue
            before, after = getattr(base_group, key), getattr(head_group, key)
            if before is None or after is None:
                continue
            if (before - after) * 100 > max_regression_pp + 1e-9:
                found.append(Regression(head_group.group, label, before, after))
    return found


def _delta(before: float | None, after: float | None, ratio: bool) -> str:
    if before is None or after is None:
        return f"{_fmt(before, ratio)} → {_fmt(after, ratio)}"
    diff = (after - before) * (100 if ratio else 1)
    unit = "pp" if ratio else ""
    return f"{_fmt(after, ratio)} ({diff:+.1f}{unit})"


def render_comparison(base: EvalResult, head: EvalResult, max_regression_pp: float = DEFAULT_MAX_REGRESSION_PP) -> str:
    regressions = find_regressions(base, head, max_regression_pp)
    lines = [
        f"# So sánh eval: `{base.label}` → `{head.label}`",
        "",
        f"- Base: {base.started_at} · Head: {head.started_at} · golden: `{head.golden}`",
    ]
    changed = {k: (base.config.get(k), v) for k, v in head.config.items() if base.config.get(k) != v}
    if changed:
        lines.append("- Cấu hình thay đổi: " + ", ".join(f"{k}: `{a}` → `{b}`" for k, (a, b) in changed.items()))
    if base.golden != head.golden or len(base.cases) != len(head.cases):
        lines.append("- ⚠️ Hai lần chạy khác golden set / số câu — so sánh chỉ mang tính tham khảo.")
    lines.append("")
    header = ["Nhóm", *(label for _, label, _, _ in METRICS)]
    lines += [_row(header), _row(["---"] * len(header))]
    for head_group in head.summary:
        base_group = base.group(head_group.group)
        cells = [
            _delta(getattr(base_group, key) if base_group else None, getattr(head_group, key), ratio)
            for key, _, _, ratio in METRICS
        ]
        name = f"**{head_group.group}**" if head_group.group == OVERALL else head_group.group
        lines.append(_row([name, *cells]))
    lines.append("")
    if regressions:
        lines.append(f"## ❌ Hồi quy quá {max_regression_pp:g} điểm %")
        lines.append("")
        lines += [
            f"- `{r.group}` · {r.metric}: {r.base * 100:.1f} → {r.head * 100:.1f} (−{r.drop_pp:.1f}pp)"
            for r in regressions
        ]
    else:
        lines.append(f"## ✅ Không nhóm nào hồi quy quá {max_regression_pp:g} điểm %")

    base_cases = {c.id: c for c in base.cases}
    flipped = [
        (c.id, base_cases[c.id], c)
        for c in head.cases
        if c.id in base_cases and _passed(base_cases[c.id]) != _passed(c)
    ]
    if flipped:
        lines += ["", "## Câu đổi kết quả", ""]
        lines += [f"- {cid}: {'đạt → trượt' if _passed(b) else 'trượt → đạt'}" for cid, b, _ in flipped]
    return "\n".join(lines) + "\n"


def _passed(case: CaseResult) -> bool:
    return not _failure_reasons(case)


def render_sweep(points: list[SweepPoint], description: str) -> str:
    best = best_threshold(points)
    lines = [
        "# Quét score_threshold",
        "",
        f"- {description}",
        "- `unanswerable caught`: tỷ lệ câu không trả lời được bị chặn đúng; `answerable hit`: câu có đáp án"
        " vẫn lấy được snippet đúng và không bị chặn nhầm; `balanced` = trung bình hai giá trị.",
        "",
        _row(["threshold", "unanswerable caught", "answerable hit", "false fallback", "balanced"]),
        _row(["---"] * 5),
    ]
    for p in points:
        mark = " ⭐" if best is not None and p.threshold == best.threshold else ""
        lines.append(
            _row(
                [
                    f"{p.threshold:.2f}{mark}",
                    _fmt(p.unanswerable_fallback_rate, True),
                    _fmt(p.answerable_hit_rate, True),
                    _fmt(p.false_fallback_rate, True),
                    _fmt(p.balanced, True),
                ]
            )
        )
    if best is not None:
        lines += ["", f"Đề xuất `scoreThreshold = {best.threshold:.2f}` (balanced {_fmt(best.balanced, True)}%)."]
    return "\n".join(lines) + "\n"
