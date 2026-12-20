"""Pure functions: neighbor expansion, source numbering, context rendering, citation parsing, fallback gate."""

import math
import re
from dataclasses import dataclass, field
from html import escape
from uuid import UUID

from knowledge_engine.retrieval.sparse import tokenize
from knowledge_engine.schemas import Source

SNIPPET_CHARS = 280
LEXICAL_COVERAGE_MIN = 0.5
_CITATION_RE = re.compile(r"\[(\d+(?:\s*,\s*\d+)*)\]")


def estimate_tokens(text: str) -> int:
    """Cheap, provider-neutral token estimate (~3.5 chars/token for mixed Vietnamese/English)."""
    return max(1, math.ceil(len(text) / 3.5))


@dataclass(slots=True)
class ChunkRow:
    id: UUID
    document_id: UUID
    document_name: str
    ordinal: int
    content: str
    context_header: str
    heading_path: str | None
    page: int | None
    token_count: int
    overlap_chars: int = 0

    @property
    def search_text(self) -> str:
        return f"{self.context_header}\n\n{self.content}"


@dataclass(slots=True)
class RankedChunk:
    chunk: ChunkRow
    score: float


@dataclass(slots=True)
class Passage:
    anchor: ChunkRow
    score: float
    lo: int
    hi: int
    chunks: list[ChunkRow] = field(default_factory=list)

    @property
    def content(self) -> str:
        parts: list[str] = []
        previous: int | None = None
        for chunk in self.chunks:
            # Chunk liền sau bắt đầu bằng phần overlap của chunk trước → bỏ để không lặp câu.
            text = chunk.content[chunk.overlap_chars :] if previous == chunk.ordinal - 1 else chunk.content
            parts.append(text.strip())
            previous = chunk.ordinal
        return "\n".join(p for p in parts if p)

    @property
    def tokens(self) -> int:
        return sum(c.token_count for c in self.chunks)


def neighbor_ranges(hits: list[RankedChunk], window: int) -> list[Passage]:
    """Group hits into passages: ordinal ranges [o-w, o+w] per document, merging overlapping/adjacent ranges."""

    passages: list[Passage] = []
    for hit in hits:
        lo, hi = max(0, hit.chunk.ordinal - window), hit.chunk.ordinal + window
        for passage in passages:
            same_doc = passage.anchor.document_id == hit.chunk.document_id
            if same_doc and lo <= passage.hi + 1 and hi >= passage.lo - 1:
                passage.lo, passage.hi = min(passage.lo, lo), max(passage.hi, hi)
                passage.score = max(passage.score, hit.score)
                break
        else:
            passages.append(Passage(anchor=hit.chunk, score=hit.score, lo=lo, hi=hi))
    return passages


def fill_passages(passages: list[Passage], rows_by_document: dict[UUID, list[ChunkRow]]) -> list[Passage]:
    for passage in passages:
        rows = rows_by_document.get(passage.anchor.document_id, [])
        chunks = sorted((r for r in rows if passage.lo <= r.ordinal <= passage.hi), key=lambda r: r.ordinal)
        passage.chunks = chunks or [passage.anchor]
    return passages


def build_sources(passages: list[Passage], token_budget: int) -> tuple[list[Source], list[str]]:
    """Number passages [1..n] in relevance order until the token budget is used. Returns (sources, contents)."""

    sources: list[Source] = []
    contents: list[str] = []
    used = 0
    for passage in passages:
        content = passage.content
        if sources and used + passage.tokens > token_budget:
            break
        used += passage.tokens
        anchor = passage.anchor
        sources.append(
            Source(
                index=len(sources) + 1,
                chunk_id=anchor.id,
                document_id=anchor.document_id,
                document_name=anchor.document_name,
                page=anchor.page,
                heading=anchor.heading_path,
                snippet=anchor.content[:SNIPPET_CHARS],
                score=round(passage.score, 4),
            )
        )
        contents.append(content)
    return sources, contents


def render_context(sources: list[Source], contents: list[str]) -> str:
    if not sources:
        return ""
    blocks = []
    for source, content in zip(sources, contents, strict=True):
        attrs = [f'id="{source.index}"', f'document="{escape(source.document_name)}"']
        if source.page is not None:
            attrs.append(f'page="{source.page}"')
        if source.heading:
            attrs.append(f'section="{escape(source.heading)}"')
        blocks.append(f"<source {' '.join(attrs)}>\n{content}\n</source>")
    return "<sources>\n" + "\n".join(blocks) + "\n</sources>"


def extract_citations(answer: str, source_count: int) -> list[int]:
    """Valid citation indices in order of first appearance. Supports [1], [1][2] and [1, 2]."""

    seen: list[int] = []
    for match in _CITATION_RE.finditer(answer):
        for raw in match.group(1).split(","):
            n = int(raw.strip())
            if 1 <= n <= source_count and n not in seen:
                seen.append(n)
    return seen


def lexical_coverage(query: str, text: str) -> float:
    """Share of distinct meaningful query tokens present in text (exact-keyword evidence)."""

    q_tokens = {t for t in tokenize(query) if len(t) > 1}
    if not q_tokens:
        return 0.0
    return len(q_tokens & set(tokenize(text))) / len(q_tokens)


def decide_fallback(
    *,
    has_candidates: bool,
    threshold: float,
    top_rerank: float | None,
    top_dense: float | None,
    top_lexical_coverage: float,
) -> str | None:
    """Return a fallback reason when context is not trustworthy, else None.

    Compares rerank or cosine scores — never RRF scores (different scale).
    """

    if not has_candidates:
        return "no_context"
    if top_rerank is not None:
        return None if top_rerank >= threshold else "low_score"
    if top_dense is not None and top_dense >= threshold:
        return None
    if top_lexical_coverage >= LEXICAL_COVERAGE_MIN:
        return None
    return "low_score"
