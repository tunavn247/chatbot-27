import io

import docx
import pytest
from openpyxl import Workbook

from knowledge_engine.ingestion.parsers import UnsupportedDocumentError, parse_document


def kinds(parsed):  # type: ignore[no-untyped-def]
    return [(b.kind, b.text) for b in parsed.blocks]


def test_text_detects_legal_headings_and_paragraphs() -> None:
    data = "CHƯƠNG I\nQUY ĐỊNH CHUNG\n\nĐiều 1. Phạm vi\nVăn bản này quy định\nvề nhân sự.\n".encode()
    parsed = parse_document("quy-che.txt", data)
    assert parsed.title == "quy-che"
    assert kinds(parsed) == [
        ("heading", "CHƯƠNG I"),
        ("paragraph", "QUY ĐỊNH CHUNG"),
        ("heading", "Điều 1. Phạm vi"),
        ("paragraph", "Văn bản này quy định về nhân sự."),
    ]


def test_markdown_headings_tables() -> None:
    data = "# Sổ tay\n\nGiới thiệu.\n\n## Lương\n| Bậc | Mức |\n|---|---|\n| 1 | 10 |\n".encode()
    parsed = parse_document("handbook.md", data)
    assert parsed.title == "Sổ tay"
    blocks = parsed.blocks
    assert (blocks[0].kind, blocks[0].level) == ("heading", 1)
    assert blocks[2].text == "Lương" and blocks[2].level == 2
    assert blocks[3].kind == "table" and "| 1 | 10 |" in blocks[3].text and "---|---" in blocks[3].text


def test_csv_table_blocks_repeat_header() -> None:
    rows = "ten;tuoi\n" + "\n".join(f"nv{i};{20 + i}" for i in range(45))
    parsed = parse_document("nhan-vien.csv", rows.encode())
    assert len(parsed.blocks) == 3
    assert all(b.text.startswith("| ten | tuoi |") for b in parsed.blocks)


def test_docx_headings_paragraphs_tables_in_order() -> None:
    document = docx.Document()
    document.add_heading("Chính sách nghỉ phép", level=1)
    document.add_paragraph("Nhân viên có 12 ngày phép.")
    table = document.add_table(rows=2, cols=2)
    table.cell(0, 0).text, table.cell(0, 1).text = "Thâm niên", "Ngày phép"
    table.cell(1, 0).text, table.cell(1, 1).text = "5 năm", "13"
    buffer = io.BytesIO()
    document.save(buffer)
    parsed = parse_document("phep.docx", buffer.getvalue())
    assert [b.kind for b in parsed.blocks] == ["heading", "paragraph", "table"]
    assert "| 5 năm | 13 |" in parsed.blocks[2].text


def test_xlsx_sheet_heading_and_rows() -> None:
    workbook = Workbook()
    sheet = workbook.active
    sheet.title = "Bảng giá"
    sheet.append(["Sản phẩm", "Giá"])
    sheet.append(["A", 100])
    buffer = io.BytesIO()
    workbook.save(buffer)
    parsed = parse_document("gia.xlsx", buffer.getvalue())
    assert kinds(parsed)[0] == ("heading", "Sheet: Bảng giá")
    assert "| A | 100 |" in parsed.blocks[1].text


def test_html_strips_chrome_and_keeps_structure() -> None:
    html = """<html><head><title>FAQ</title><script>x()</script></head><body><nav>menu</nav>
    <h1>Câu hỏi</h1><p>Giờ làm việc từ 8h.</p><ul><li>Thứ 2 – Thứ 6</li></ul>
    <table><tr><th>Ca</th><th>Giờ</th></tr><tr><td><p>Sáng</p></td><td>8h</td></tr></table></body></html>"""
    parsed = parse_document("faq.html", html.encode())
    assert parsed.title == "FAQ"
    assert kinds(parsed)[:3] == [
        ("heading", "Câu hỏi"),
        ("paragraph", "Giờ làm việc từ 8h."),
        ("paragraph", "Thứ 2 – Thứ 6"),
    ]
    assert parsed.blocks[3].kind == "table" and "| Sáng | 8h |" in parsed.blocks[3].text
    assert all("menu" not in b.text and "x()" not in b.text for b in parsed.blocks)


def test_pdf_pages_and_text() -> None:
    parsed = parse_document("mini.pdf", _minimal_pdf("Dieu 5. Thoi gian thu viec"))
    assert parsed.blocks and parsed.blocks[0].page == 1
    assert "Thoi gian thu viec" in " ".join(b.text for b in parsed.blocks)


def test_unsupported_extension() -> None:
    with pytest.raises(UnsupportedDocumentError):
        parse_document("image.png", b"\x89PNG")


def _minimal_pdf(text: str) -> bytes:
    """Build a valid one-page PDF with a Helvetica text line (correct xref offsets)."""
    stream = f"BT /F1 12 Tf 72 720 Td ({text}) Tj ET".encode()
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
        b"/Resources << /Font << /F1 5 0 R >> >> >>",
        b"<< /Length " + str(len(stream)).encode() + b" >>\nstream\n" + stream + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ]
    out = bytearray(b"%PDF-1.4\n")
    offsets = []
    for number, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += f"{number} 0 obj\n".encode() + body + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n".encode()
    out += b"".join(f"{o:010d} 00000 n \n".encode() for o in offsets)
    out += f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    return bytes(out)
