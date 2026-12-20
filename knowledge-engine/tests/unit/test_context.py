from uuid import uuid4

from knowledge_engine.retrieval.context import (
    ChunkRow,
    RankedChunk,
    build_sources,
    decide_fallback,
    extract_citations,
    fill_passages,
    lexical_coverage,
    neighbor_ranges,
    render_context,
)

DOC = uuid4()


def row(ordinal: int, content: str, overlap: int = 0, doc=DOC) -> ChunkRow:  # type: ignore[no-untyped-def]
    return ChunkRow(uuid4(), doc, "quy-che.pdf", ordinal, content, "Tài liệu: quy-che", "Chương I", 1, 10, overlap)


def test_neighbor_ranges_merges_adjacent_hits_of_same_document() -> None:
    hits = [RankedChunk(row(5, "a"), 0.9), RankedChunk(row(7, "b"), 0.8), RankedChunk(row(20, "c"), 0.7)]
    passages = neighbor_ranges(hits, window=1)
    assert [(p.lo, p.hi) for p in passages] == [(4, 8), (19, 21)]
    assert passages[0].score == 0.9


def test_neighbor_ranges_keeps_documents_separate() -> None:
    hits = [RankedChunk(row(1, "a"), 0.9), RankedChunk(row(1, "b", doc=uuid4()), 0.8)]
    assert len(neighbor_ranges(hits, window=1)) == 2


def test_passage_content_strips_overlap_between_consecutive_chunks() -> None:
    first, second = row(0, "Câu một. Câu hai."), row(1, "Câu hai. Câu ba.", overlap=len("Câu hai.") + 1)
    passages = fill_passages(neighbor_ranges([RankedChunk(first, 1.0)], window=1), {DOC: [second, first]})
    assert passages[0].content == "Câu một. Câu hai.\nCâu ba."


def test_build_sources_numbers_and_respects_budget() -> None:
    passages = fill_passages(
        neighbor_ranges([RankedChunk(row(0, "x" * 35), 0.9), RankedChunk(row(10, "y" * 35), 0.5)], window=0),
        {},
    )
    sources, contents = build_sources(passages, token_budget=15)
    assert [s.index for s in sources] == [1]
    rendered = render_context(sources, contents)
    assert '<source id="1" document="quy-che.pdf" page="1" section="Chương I">' in rendered


def test_extract_citations_valid_unique_in_order() -> None:
    assert extract_citations("A [2]. B [1][2]. C [3, 1]. D [9].", source_count=3) == [2, 1, 3]


def test_lexical_coverage() -> None:
    assert lexical_coverage("Điều 11 công báo 1563", "… Điều 11 … Công báo số 1563 …") == 1.0
    assert lexical_coverage("lương tháng 13", "nghỉ phép năm") == 0.0


def test_decide_fallback_rules() -> None:
    kwargs = {"threshold": 0.3, "top_rerank": None, "top_dense": 0.5, "top_lexical_coverage": 0.0}
    assert decide_fallback(has_candidates=False, **kwargs) == "no_context"  # type: ignore[arg-type]
    assert decide_fallback(has_candidates=True, **kwargs) is None  # type: ignore[arg-type]
    assert (
        decide_fallback(has_candidates=True, threshold=0.3, top_rerank=None, top_dense=0.1, top_lexical_coverage=0.2)
        == "low_score"
    )
    # Khớp từ khoá chính xác cứu được câu hỏi định danh dù cosine thấp
    assert (
        decide_fallback(has_candidates=True, threshold=0.3, top_rerank=None, top_dense=0.1, top_lexical_coverage=0.8)
        is None
    )
    # Có reranker → chỉ xét điểm rerank
    assert (
        decide_fallback(has_candidates=True, threshold=0.3, top_rerank=0.1, top_dense=0.9, top_lexical_coverage=1.0)
        == "low_score"
    )
