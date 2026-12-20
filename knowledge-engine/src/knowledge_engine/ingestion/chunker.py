"""Structure-aware chunking.

- Never crosses a heading boundary; each chunk carries its heading path (for citations & contextual embedding).
- Packs paragraphs up to `chunk_size` (estimated tokens); long paragraphs split by sentence, then by words.
- Overlap: tail sentences of the previous chunk (paragraph text only, never tables) up to `chunk_overlap` tokens.
"""

import re
from dataclasses import dataclass

from knowledge_engine.ingestion.parsers import Block, ParsedDocument
from knowledge_engine.retrieval.context import estimate_tokens

_SENTENCE_RE = re.compile(r"(?<=[.!?…;:])\s+(?=\S)")
HEADING_SEPARATOR = " › "


@dataclass(slots=True)
class ChunkDraft:
    ordinal: int
    content: str
    heading_path: str | None
    page: int | None
    token_count: int
    overlap_chars: int = 0


@dataclass(slots=True)
class _Unit:
    text: str
    tokens: int
    page: int | None
    is_table: bool


def _split_long_text(text: str, max_tokens: int) -> list[str]:
    pieces: list[str] = []
    for sentence in _SENTENCE_RE.split(text):
        if estimate_tokens(sentence) <= max_tokens:
            pieces.append(sentence)
            continue
        words = sentence.split()
        current: list[str] = []
        for word in words:
            current.append(word)
            if estimate_tokens(" ".join(current)) >= max_tokens:
                pieces.append(" ".join(current))
                current = []
        if current:
            pieces.append(" ".join(current))
    return pieces


def _units(block: Block, chunk_size: int) -> list[_Unit]:
    is_table = block.kind == "table"
    if estimate_tokens(block.text) <= chunk_size:
        return [_Unit(block.text, estimate_tokens(block.text), block.page, is_table)]
    if is_table:
        lines = block.text.split("\n")
        header, rows = lines[:2], lines[2:]
        units, current = [], []
        for row in rows:
            current.append(row)
            text = "\n".join(header + current)
            if estimate_tokens(text) >= chunk_size:
                units.append(_Unit(text, estimate_tokens(text), block.page, True))
                current = []
        if current:
            text = "\n".join(header + current)
            units.append(_Unit(text, estimate_tokens(text), block.page, True))
        return units
    return [_Unit(p, estimate_tokens(p), block.page, False) for p in _split_long_text(block.text, chunk_size)]


def _overlap_tail(units: list[_Unit], overlap_tokens: int) -> list[_Unit]:
    if overlap_tokens <= 0 or not units or units[-1].is_table:
        return []
    sentences = _SENTENCE_RE.split(units[-1].text)
    tail: list[str] = []
    for sentence in reversed(sentences):
        if estimate_tokens(" ".join([sentence, *tail])) > overlap_tokens:
            break
        tail.insert(0, sentence)
    if not tail or (len(tail) == len(sentences) and len(units) == 1):
        return []
    text = " ".join(tail)
    return [_Unit(text, estimate_tokens(text), units[-1].page, False)]


def chunk_document(parsed: ParsedDocument, chunk_size: int = 500, chunk_overlap: int = 60) -> list[ChunkDraft]:
    chunks: list[ChunkDraft] = []
    headings: list[tuple[int, str]] = []
    current: list[_Unit] = []
    overlap_units: list[_Unit] = []

    def heading_path() -> str | None:
        return HEADING_SEPARATOR.join(text for _, text in headings) or None

    def flush(carry_overlap: bool) -> None:
        nonlocal current, overlap_units
        if not current or all(u in overlap_units for u in current):
            current, overlap_units = [], []  # chỉ còn phần overlap → không tạo chunk trùng lặp
            return
        content = "\n".join(u.text for u in current).strip()
        overlap_chars = len("\n".join(u.text for u in overlap_units)) + 1 if overlap_units else 0
        chunks.append(
            ChunkDraft(
                ordinal=len(chunks),
                content=content,
                heading_path=heading_path(),
                page=next((u.page for u in current if u.page is not None), None),
                token_count=estimate_tokens(content),
                overlap_chars=min(overlap_chars, len(content)),
            )
        )
        overlap_units = _overlap_tail(current, chunk_overlap) if carry_overlap else []
        current = list(overlap_units)

    for block in parsed.blocks:
        if block.kind == "heading":
            flush(carry_overlap=False)
            level = max(block.level, 1)
            headings = [(lvl, text) for lvl, text in headings if lvl < level]
            headings.append((level, block.text))
            continue
        for unit in _units(block, chunk_size):
            used = sum(u.tokens for u in current)
            has_new_content = any(u not in overlap_units for u in current)
            if has_new_content and used + unit.tokens > chunk_size:
                flush(carry_overlap=True)
            current.append(unit)
    flush(carry_overlap=False)
    return chunks


def context_header(title: str, heading_path: str | None) -> str:
    """Prepended to the chunk when embedding (contextual chunking): document identity + section."""
    header = f"Tài liệu: {title}"
    return f"{header}\nMục: {heading_path}" if heading_path else header
