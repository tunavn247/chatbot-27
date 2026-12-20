import itertools

from knowledge_engine.ingestion.chunker import chunk_document, context_header
from knowledge_engine.ingestion.parsers import Block, ParsedDocument
from knowledge_engine.retrieval.context import estimate_tokens


def doc(*blocks: Block) -> ParsedDocument:
    return ParsedDocument(list(blocks), "Quy chế")


def test_heading_path_and_no_chunk_crosses_headings() -> None:
    chunks = chunk_document(
        doc(
            Block("heading", "Chương I", level=2),
            Block("heading", "Điều 1", level=4),
            Block("paragraph", "Nội dung điều một.", page=1),
            Block("heading", "Điều 2", level=4),
            Block("paragraph", "Nội dung điều hai.", page=2),
            Block("heading", "Chương II", level=2),
            Block("paragraph", "Mở đầu chương hai.", page=3),
        )
    )
    assert [(c.heading_path, c.content, c.page) for c in chunks] == [
        ("Chương I › Điều 1", "Nội dung điều một.", 1),
        ("Chương I › Điều 2", "Nội dung điều hai.", 2),
        ("Chương II", "Mở đầu chương hai.", 3),
    ]
    assert [c.ordinal for c in chunks] == [0, 1, 2]


def test_long_text_is_split_within_size_and_overlaps() -> None:
    sentences = [f"Câu số {i} nói về quy định thứ {i} của công ty." for i in range(120)]
    chunks = chunk_document(doc(Block("paragraph", " ".join(sentences))), chunk_size=100, chunk_overlap=20)
    assert len(chunks) > 3
    assert all(c.token_count <= 100 + 25 for c in chunks)
    for previous, current in itertools.pairwise(chunks):
        assert current.overlap_chars > 0
        overlap = current.content[: current.overlap_chars].strip()
        assert previous.content.endswith(overlap)
    # Ghép lại bỏ overlap phải khôi phục đủ nội dung, không lặp
    rebuilt = chunks[0].content + "".join(" " + c.content[c.overlap_chars :].strip() for c in chunks[1:])
    assert rebuilt.split() == " ".join(sentences).split()


def test_tables_never_overlap_and_keep_header() -> None:
    header = "| Bậc | Lương |\n|---|---|"
    rows = "\n".join(f"| {i} | {i * 1000} |" for i in range(200))
    chunks = chunk_document(doc(Block("table", f"{header}\n{rows}")), chunk_size=120, chunk_overlap=30)
    assert len(chunks) > 2
    assert all(c.content.startswith(header) and c.overlap_chars == 0 for c in chunks)
    assert all(estimate_tokens(c.content) <= 160 for c in chunks)


def test_empty_document_gives_no_chunks() -> None:
    assert chunk_document(doc()) == []


def test_context_header() -> None:
    assert context_header("Luật BHXH", "Chương II › Điều 5") == "Tài liệu: Luật BHXH\nMục: Chương II › Điều 5"
    assert context_header("Luật BHXH", None) == "Tài liệu: Luật BHXH"
