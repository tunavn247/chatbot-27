"""CF-24: metadata tài liệu trên payload Qdrant + bộ lọc tài liệu khi truy vấn.

Bản gốc của metadata nằm ở platform-api (`documents`); engine giữ bản sao ở `indexed_documents` (Postgres — dựng lại
được Qdrant) và chép vào payload mỗi point để lọc ngay trong truy vấn dense/sparse:

| payload          | kiểu (payload index)       | giá trị                                               |
|------------------|----------------------------|-------------------------------------------------------|
| `doc_type`       | keyword                    | khoá lowercase của loại văn bản, `null` nếu không có  |
| `tags`           | keyword (mảng)             | tag đã chuẩn hoá, `[]` nếu không có                   |
| `effective_from` | integer `YYYYMMDD`         | `null` = không giới hạn                               |
| `effective_to`   | integer `YYYYMMDD`         | `null` = không giới hạn                               |

Bộ lọc: `tags` any-of ∧ `doc_type` any-of ∧ (`effective_from` rỗng ∨ ≤ ngày) ∧ (`effective_to` rỗng ∨ ≥ ngày). Bộ lọc
rỗng ⇒ **không thêm điều kiện nào** (truy vấn y hệt trước CF-24).
"""

import re
import unicodedata
from collections.abc import Iterable
from dataclasses import dataclass, field
from datetime import date
from typing import Any

from qdrant_client import models
from sqlalchemy import ColumnElement, and_, or_

from knowledge_engine.models import IndexedDocument
from knowledge_engine.schemas import DocumentFilter, DocumentMetadata

PAYLOAD_INTEGER_FIELDS = ("effective_from", "effective_to")
PAYLOAD_KEYWORD_FIELDS = ("doc_type", "tags")

_CONTROL = re.compile(r"[\x00-\x1f\x7f-\x9f]")


def normalize_label(value: str | None) -> str | None:
    """Khoá so khớp — cùng quy tắc với `DocumentLabels` của platform (NFC, gộp khoảng trắng, lowercase). Idempotent."""
    if value is None:
        return None
    text = " ".join(_CONTROL.sub(" ", unicodedata.normalize("NFC", value)).split())
    return text.lower() or None


def normalize_labels(values: Iterable[str]) -> list[str]:
    out: dict[str, None] = {}
    for value in values:
        key = normalize_label(value)
        if key:
            out.setdefault(key, None)
    return list(out)


def date_key(value: date | None) -> int | None:
    return None if value is None else value.year * 10_000 + value.month * 100 + value.day


@dataclass(slots=True, frozen=True)
class DocumentAttributes:
    """Metadata đã chuẩn hoá của một tài liệu — dạng lưu ở `indexed_documents` và payload Qdrant."""

    doc_type: str | None = None
    tags: tuple[str, ...] = field(default_factory=tuple)
    effective_from: date | None = None
    effective_to: date | None = None

    @classmethod
    def from_metadata(cls, metadata: DocumentMetadata) -> DocumentAttributes:
        return cls(
            doc_type=normalize_label(metadata.doc_type),
            tags=tuple(normalize_labels(metadata.tags)),
            effective_from=metadata.effective_from,
            effective_to=metadata.effective_to,
        )

    @classmethod
    def from_row(cls, row: Any) -> DocumentAttributes:
        """Từ hàng `indexed_documents` (hoặc tuple cột cùng tên)."""
        return cls(
            doc_type=row.doc_type,
            tags=tuple(row.tags or ()),
            effective_from=row.effective_from,
            effective_to=row.effective_to,
        )

    def payload(self) -> dict[str, Any]:
        """Luôn ghi đủ khoá (kể cả null) — `set_payload` khi sửa metadata ghi đè được giá trị cũ."""
        return {
            "doc_type": self.doc_type,
            "tags": list(self.tags),
            "effective_from": date_key(self.effective_from),
            "effective_to": date_key(self.effective_to),
        }


EMPTY_ATTRIBUTES = DocumentAttributes()


@dataclass(slots=True, frozen=True)
class ActiveFilter:
    """Bộ lọc đã chuẩn hoá; chỉ tồn tại khi có ít nhất một điều kiện."""

    tags: tuple[str, ...]
    doc_types: tuple[str, ...]
    effective_on: date | None

    def trace(self) -> dict[str, Any]:
        return {
            "tags": list(self.tags),
            "docTypes": list(self.doc_types),
            "effectiveOn": self.effective_on.isoformat() if self.effective_on else None,
        }


def active_filter(spec: DocumentFilter | None) -> ActiveFilter | None:
    if spec is None:
        return None
    tags = tuple(normalize_labels(spec.tags))
    doc_types = tuple(normalize_labels(spec.doc_types))
    if not tags and not doc_types and spec.effective_on is None:
        return None
    return ActiveFilter(tags, doc_types, spec.effective_on)


def _open_ended(key: str, bound: models.Range) -> models.Filter:
    """Không có ngày (null/thiếu khoá — point trước CF-24) = không giới hạn ở đầu đó."""
    return models.Filter(
        should=[
            models.IsEmptyCondition(is_empty=models.PayloadField(key=key)),
            models.FieldCondition(key=key, range=bound),
        ]
    )


def qdrant_conditions(flt: ActiveFilter | None) -> list[models.Condition]:
    """Điều kiện thêm vào `must` của filter phạm vi (workspace + kho)."""
    if flt is None:
        return []
    conditions: list[models.Condition] = []
    if flt.tags:
        conditions.append(models.FieldCondition(key="tags", match=models.MatchAny(any=list(flt.tags))))
    if flt.doc_types:
        conditions.append(models.FieldCondition(key="doc_type", match=models.MatchAny(any=list(flt.doc_types))))
    if flt.effective_on is not None:
        day = date_key(flt.effective_on)
        conditions.append(_open_ended("effective_from", models.Range(lte=day)))
        conditions.append(_open_ended("effective_to", models.Range(gte=day)))
    return conditions


def sql_conditions(flt: ActiveFilter | None) -> list[ColumnElement[bool]]:
    """Cùng bộ lọc trên `indexed_documents` — khi nạp chunk ứng viên và khi neighbor expansion."""
    if flt is None:
        return []
    conditions: list[ColumnElement[bool]] = []
    if flt.tags:
        conditions.append(IndexedDocument.tags.overlap(list(flt.tags)))
    if flt.doc_types:
        conditions.append(IndexedDocument.doc_type.in_(flt.doc_types))
    if flt.effective_on is not None:
        conditions.append(
            and_(
                or_(IndexedDocument.effective_from.is_(None), IndexedDocument.effective_from <= flt.effective_on),
                or_(IndexedDocument.effective_to.is_(None), IndexedDocument.effective_to >= flt.effective_on),
            )
        )
    return conditions
