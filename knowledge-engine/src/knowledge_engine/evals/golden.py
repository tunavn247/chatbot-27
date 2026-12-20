"""Golden-set format (YAML) and its validator."""

import unicodedata
from dataclasses import dataclass, field
from pathlib import Path
from typing import Literal

import yaml
from pydantic import BaseModel, ConfigDict, Field, ValidationError

from knowledge_engine.ingestion.parsers import parse_document

Group = Literal[
    "fact_lookup",
    "definition",
    "numeric",
    "multi_hop",
    "comparison",
    "follow_up",
    "unanswerable",
    "smalltalk",
]

# Phân bổ mục tiêu (quality/rag-evaluation.md). Các nhóm gần nghĩa gộp lại khi so tỷ lệ.
TARGET_SHARES: dict[str, tuple[tuple[str, ...], float]] = {
    "tra cứu sự kiện": (("fact_lookup", "definition"), 0.40),
    "số liệu/bảng": (("numeric",), 0.15),
    "đa bước/so sánh": (("multi_hop", "comparison"), 0.15),
    "hội thoại nối tiếp": (("follow_up",), 0.10),
    "không trả lời được": (("unanswerable",), 0.15),
    "smalltalk": (("smalltalk",), 0.05),
}
MIN_CASES = 50
SHARE_TOLERANCE = 0.05
NO_RETRIEVAL_GROUPS = frozenset({"unanswerable", "smalltalk"})


def normalize(text: str) -> str:
    """NFC + lowercase + collapsed whitespace: makes snippet matching robust to line wrapping and casing."""

    return " ".join(unicodedata.normalize("NFC", text).lower().split())


class GoldenTurn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role: Literal["user", "assistant"]
    content: str = Field(min_length=1)


class GoldenCase(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: str = Field(min_length=1)
    group: Group
    question: str = Field(min_length=1, max_length=8000)
    history: list[GoldenTurn] = Field(default_factory=list)
    expected_answer: str | None = None
    expected_documents: list[str] = Field(default_factory=list)
    expected_snippets: list[str] = Field(default_factory=list)
    expect_fallback: bool = False

    @property
    def needs_retrieval(self) -> bool:
        return self.group not in NO_RETRIEVAL_GROUPS


class GoldenSet(BaseModel):
    model_config = ConfigDict(extra="forbid")

    knowledge_base: str = Field(min_length=1, pattern=r"^[a-z0-9][a-z0-9-]*$")
    corpus: str = Field(min_length=1)
    language: str = "vi"
    cases: list[GoldenCase] = Field(min_length=1)


@dataclass(slots=True)
class LoadedGoldenSet:
    path: Path
    data: GoldenSet

    @property
    def corpus_dir(self) -> Path:
        return (self.path.parent / self.data.corpus).resolve()

    def corpus_files(self) -> list[Path]:
        if not self.corpus_dir.is_dir():
            return []
        return sorted(p for p in self.corpus_dir.iterdir() if p.is_file() and not p.name.startswith("."))


class GoldenSetError(Exception):
    pass


def load_golden(path: Path) -> LoadedGoldenSet:
    try:
        raw = yaml.safe_load(path.read_text(encoding="utf-8"))
    except (OSError, yaml.YAMLError) as exc:
        raise GoldenSetError(f"{path}: không đọc được YAML: {exc}") from exc
    try:
        return LoadedGoldenSet(path, GoldenSet.model_validate(raw))
    except ValidationError as exc:
        raise GoldenSetError(f"{path}: sai định dạng golden set:\n{exc}") from exc


@dataclass(slots=True)
class ValidationReport:
    errors: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        return not self.errors


def _read_corpus_text(path: Path) -> str:
    """Text as the ingestion parsers see it — a snippet must survive parsing to be retrievable at all."""

    parsed = parse_document(path.name, path.read_bytes())
    return "\n".join(block.text for block in parsed.blocks)


def validate_golden(golden: LoadedGoldenSet, *, min_cases: int = MIN_CASES) -> ValidationReport:
    report = ValidationReport()
    cases = golden.data.cases
    corpus = {p.name: p for p in golden.corpus_files()}
    if not corpus:
        report.errors.append(f"Corpus trống hoặc không tồn tại: {golden.corpus_dir}")

    texts: dict[str, str] = {}
    for name, path in corpus.items():
        try:
            texts[name] = normalize(_read_corpus_text(path))
        except Exception as exc:
            report.errors.append(f"Không đọc được tài liệu corpus {name}: {exc}")

    if len(cases) < min_cases:
        report.errors.append(f"Cần ít nhất {min_cases} câu, hiện có {len(cases)}")

    seen: set[str] = set()
    for case in cases:
        where = f"[{case.id}]"
        if case.id in seen:
            report.errors.append(f"{where} id trùng lặp")
        seen.add(case.id)

        if case.group == "unanswerable":
            if not case.expect_fallback:
                report.errors.append(f"{where} nhóm unanswerable phải có expect_fallback: true")
            if case.expected_snippets or case.expected_documents:
                report.errors.append(f"{where} câu không trả lời được không được có expected_snippets/documents")
            continue
        if case.expect_fallback:
            report.errors.append(f"{where} expect_fallback chỉ dùng cho nhóm unanswerable")
        if case.group == "follow_up" and not case.history:
            report.errors.append(f"{where} nhóm follow_up cần history")
        if case.history and case.history[-1].role != "assistant":
            report.errors.append(f"{where} history phải kết thúc bằng lượt assistant")
        if not case.needs_retrieval:
            continue

        if not case.expected_answer:
            report.errors.append(f"{where} thiếu expected_answer")
        if not case.expected_snippets:
            report.errors.append(f"{where} thiếu expected_snippets (dùng để chấm hit@k)")
        if not case.expected_documents:
            report.errors.append(f"{where} thiếu expected_documents")
        for doc in case.expected_documents:
            if doc not in corpus:
                report.errors.append(f"{where} tài liệu không có trong corpus: {doc}")
        searchable = [texts[d] for d in case.expected_documents if d in texts]
        for snippet in case.expected_snippets:
            needle = normalize(snippet)
            if not any(needle in text for text in searchable):
                report.errors.append(f"{where} snippet không có nguyên văn trong expected_documents: {snippet!r}")

    total = len(cases)
    for label, (groups, target) in TARGET_SHARES.items():
        share = sum(1 for c in cases if c.group in groups) / total
        if abs(share - target) > SHARE_TOLERANCE:
            report.warnings.append(f"Tỷ lệ nhóm {label}: {share:.0%} (mục tiêu {target:.0%} ± {SHARE_TOLERANCE:.0%})")
    return report
