"""Document parsers → structural blocks (heading / paragraph / table) with page numbers.

Registry by file extension; add a parser (Docling, OCR…) without touching the chunker or pipeline.
"""

import csv
import io
import re
from collections.abc import Callable, Iterable
from dataclasses import dataclass, field
from pathlib import PurePath
from typing import Literal

BlockKind = Literal["heading", "paragraph", "table"]
TABLE_ROWS_PER_BLOCK = 20


@dataclass(slots=True)
class Block:
    kind: BlockKind
    text: str
    level: int = 0
    page: int | None = None


@dataclass(slots=True)
class ParsedDocument:
    blocks: list[Block] = field(default_factory=list)
    title: str | None = None


class UnsupportedDocumentError(ValueError):
    pass


Parser = Callable[[bytes], ParsedDocument]
_PARSERS: dict[str, Parser] = {}


def register(*extensions: str) -> Callable[[Parser], Parser]:
    def decorator(fn: Parser) -> Parser:
        for ext in extensions:
            _PARSERS[ext] = fn
        return fn

    return decorator


def supported_extensions() -> list[str]:
    return sorted(_PARSERS)


def parse_document(filename: str, data: bytes) -> ParsedDocument:
    ext = PurePath(filename).suffix.lower().lstrip(".")
    parser = _PARSERS.get(ext)
    if parser is None:
        raise UnsupportedDocumentError(f"Chưa hỗ trợ định dạng '.{ext}'. Hỗ trợ: {', '.join(supported_extensions())}")
    parsed = parser(data)
    parsed.title = parsed.title or PurePath(filename).stem
    return parsed


# ----------------------------------------------------------------------------- helpers

# "Phần I", "Chương II", "Mục 1", "Điều 5." — cấu trúc văn bản pháp quy VN; "Part/Chapter/Section/Article" tiếng Anh.
_LEGAL_HEADING_RE = re.compile(
    r"^(?P<kind>phần|chương|mục|điều|part|chapter|section|article)\s+(?P<num>[0-9IVXLCDM]+[a-z]?)\b[.:]?",
    re.IGNORECASE,
)
_LEGAL_LEVELS = {"phần": 1, "part": 1, "chương": 2, "chapter": 2, "mục": 3, "section": 3, "điều": 4, "article": 4}
_MD_HEADING_RE = re.compile(r"^(#{1,6})\s+(.*)$")


def decode_text(data: bytes) -> str:
    for encoding in ("utf-8-sig", "utf-16"):
        try:
            text = data.decode(encoding)
            if encoding == "utf-16" and "\x00" in text:
                continue
            return text
        except UnicodeDecodeError:
            continue
    return data.decode("cp1258", errors="replace")


def legal_heading_level(line: str) -> int | None:
    match = _LEGAL_HEADING_RE.match(line.strip())
    if not match or len(line) > 200:
        return None
    return _LEGAL_LEVELS[match.group("kind").lower()]


def _clean(text: str) -> str:
    return re.sub(r"[ \t ]+", " ", text).strip()


def lines_to_blocks(lines: Iterable[str], page: int | None = None) -> list[Block]:
    """Group plain-text lines into paragraphs; detect legal-style headings."""

    blocks: list[Block] = []
    buffer: list[str] = []

    def flush() -> None:
        if buffer:
            text = _clean(" ".join(buffer))
            if text:
                blocks.append(Block("paragraph", text, page=page))
            buffer.clear()

    for raw in lines:
        line = _clean(raw)
        if not line:
            flush()
            continue
        level = legal_heading_level(line)
        if level is not None:
            flush()
            blocks.append(Block("heading", line, level=level, page=page))
        else:
            buffer.append(line)
    flush()
    return blocks


def rows_to_table_blocks(rows: list[list[str]], page: int | None = None) -> list[Block]:
    """Markdown tables of TABLE_ROWS_PER_BLOCK rows, header repeated in every block (self-contained chunks)."""

    rows = [[_clean(str(c)).replace("|", "\\|") for c in row] for row in rows if any(str(c).strip() for c in row)]
    if not rows:
        return []
    width = max(len(r) for r in rows)
    rows = [r + [""] * (width - len(r)) for r in rows]
    header, body = rows[0], rows[1:] or [[""] * width]
    head = f"| {' | '.join(header)} |\n|{'---|' * width}"
    blocks = []
    for start in range(0, len(body), TABLE_ROWS_PER_BLOCK):
        lines = [f"| {' | '.join(r)} |" for r in body[start : start + TABLE_ROWS_PER_BLOCK]]
        blocks.append(Block("table", head + "\n" + "\n".join(lines), page=page))
    return blocks


# ----------------------------------------------------------------------------- parsers


@register("txt", "text")
def parse_text(data: bytes) -> ParsedDocument:
    return ParsedDocument(lines_to_blocks(decode_text(data).splitlines()))


@register("md", "markdown")
def parse_markdown(data: bytes) -> ParsedDocument:
    blocks: list[Block] = []
    paragraph: list[str] = []
    table: list[list[str]] = []
    title: str | None = None

    def flush_paragraph() -> None:
        if paragraph:
            blocks.extend(lines_to_blocks(paragraph))
            paragraph.clear()

    def flush_table() -> None:
        if table:
            rows = [r for r in table if not all(re.fullmatch(r":?-{2,}:?", c.strip()) for c in r if c.strip())]
            blocks.extend(rows_to_table_blocks(rows))
            table.clear()

    for line in decode_text(data).splitlines():
        stripped = line.strip()
        if stripped.startswith("|") and stripped.endswith("|"):
            flush_paragraph()
            table.append([c.strip() for c in stripped.strip("|").split("|")])
            continue
        flush_table()
        if heading := _MD_HEADING_RE.match(stripped):
            flush_paragraph()
            text = _clean(heading.group(2))
            title = title or text
            blocks.append(Block("heading", text, level=len(heading.group(1))))
        else:
            paragraph.append(line)
            if not stripped:
                flush_paragraph()
    flush_table()
    flush_paragraph()
    return ParsedDocument(blocks, title)


@register("pdf")
def parse_pdf(data: bytes) -> ParsedDocument:
    from pypdf import PdfReader

    reader = PdfReader(io.BytesIO(data))
    if reader.is_encrypted:
        try:
            reader.decrypt("")
        except Exception as exc:
            raise UnsupportedDocumentError("PDF được bảo vệ bằng mật khẩu") from exc
    blocks: list[Block] = []
    for page_number, page in enumerate(reader.pages, start=1):
        text = page.extract_text() or ""
        blocks.extend(lines_to_blocks(text.splitlines(), page=page_number))
    title = None
    if reader.metadata and reader.metadata.title:
        title = str(reader.metadata.title).strip() or None
    return ParsedDocument(blocks, title)


@register("docx")
def parse_docx(data: bytes) -> ParsedDocument:
    import docx
    from docx.table import Table
    from docx.text.paragraph import Paragraph

    document = docx.Document(io.BytesIO(data))
    blocks: list[Block] = []
    title = (document.core_properties.title or "").strip() or None
    for element in document.element.body.iterchildren():
        tag = element.tag.rsplit("}", 1)[-1]
        if tag == "p":
            paragraph = Paragraph(element, document)
            text = _clean(paragraph.text)
            if not text:
                continue
            style = (paragraph.style.name if paragraph.style is not None else "") or ""
            if style.lower().startswith("heading") or style.lower() == "title":
                digits = "".join(ch for ch in style if ch.isdigit())
                blocks.append(Block("heading", text, level=int(digits) if digits else 1))
            elif (level := legal_heading_level(text)) is not None:
                blocks.append(Block("heading", text, level=level))
            else:
                blocks.append(Block("paragraph", text))
        elif tag == "tbl":
            table = Table(element, document)
            rows = [[cell.text for cell in row.cells] for row in table.rows]
            blocks.extend(rows_to_table_blocks(rows))
    return ParsedDocument(blocks, title)


@register("html", "htm")
def parse_html(data: bytes) -> ParsedDocument:
    from selectolax.lexbor import LexborHTMLParser, LexborNode

    tree = LexborHTMLParser(decode_text(data))
    for selector in ("script", "style", "noscript", "nav", "footer", "header", "aside", "form"):
        for node in tree.css(selector):
            node.decompose()

    def inside(node: LexborNode, tags: set[str]) -> bool:
        parent = node.parent
        while parent is not None:
            if parent.tag in tags:
                return True
            parent = parent.parent
        return False

    blocks: list[Block] = []
    title_node = tree.css_first("title")
    title = _clean(title_node.text()) if title_node else None
    for node in tree.css("h1, h2, h3, h4, h5, h6, p, li, pre, blockquote, table"):
        tag = node.tag
        if tag == "table":
            rows = [[_clean(c.text()) for c in tr.css("th, td")] for tr in node.css("tr")]
            blocks.extend(rows_to_table_blocks(rows))
            continue
        if inside(node, {"table"}) or (tag == "p" and inside(node, {"li", "blockquote"})):
            continue
        text = _clean(node.text(separator=" "))
        if not text:
            continue
        if tag and tag[0] == "h" and tag[1:].isdigit():
            blocks.append(Block("heading", text, level=int(tag[1:])))
        else:
            blocks.append(Block("paragraph", text))
    return ParsedDocument(blocks, title or None)


@register("csv", "tsv")
def parse_csv(data: bytes) -> ParsedDocument:
    text = decode_text(data)
    try:
        dialect: type[csv.Dialect] | csv.Dialect = csv.Sniffer().sniff(text[:4096], delimiters=",;\t|")
    except csv.Error:
        dialect = csv.excel
    rows = list(csv.reader(io.StringIO(text), dialect))
    return ParsedDocument(rows_to_table_blocks(rows))


@register("xlsx")
def parse_xlsx(data: bytes) -> ParsedDocument:
    from openpyxl import load_workbook  # type: ignore[import-untyped]

    workbook = load_workbook(io.BytesIO(data), read_only=True, data_only=True)
    blocks: list[Block] = []
    try:
        for sheet in workbook.worksheets:
            rows = [["" if v is None else str(v) for v in row] for row in sheet.iter_rows(values_only=True)]
            table_blocks = rows_to_table_blocks(rows)
            if table_blocks:
                blocks.append(Block("heading", f"Sheet: {sheet.title}", level=1))
                blocks.extend(table_blocks)
    finally:
        workbook.close()
    return ParsedDocument(blocks)
