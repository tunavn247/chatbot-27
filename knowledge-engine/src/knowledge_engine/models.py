"""ORM models for the `knowledge` database (owned by knowledge-engine, migrated with Alembic)."""

import uuid
from datetime import date, datetime
from typing import Any

from sqlalchemy import CheckConstraint, Date, DateTime, ForeignKey, Index, Integer, String, Text, func
from sqlalchemy.dialects.postgresql import ARRAY, JSONB
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


class Base(DeclarativeBase):
    pass


class IndexedDocument(Base):
    __tablename__ = "indexed_documents"

    document_id: Mapped[uuid.UUID] = mapped_column(primary_key=True)
    workspace_id: Mapped[uuid.UUID] = mapped_column(index=True)
    knowledge_base_id: Mapped[uuid.UUID] = mapped_column(index=True)
    filename: Mapped[str] = mapped_column(String(512))
    collection_name: Mapped[str] = mapped_column(String(255))
    checksum: Mapped[str] = mapped_column(String(128))
    chunk_count: Mapped[int] = mapped_column(Integer, default=0)
    # CF-24: bản sao metadata (bản gốc ở platform-api) — chép vào payload Qdrant để lọc; rebuild/re-embed đọc từ đây.
    doc_type: Mapped[str | None] = mapped_column(Text)
    """Khoá lowercase của loại văn bản."""
    tags: Mapped[list[str]] = mapped_column(ARRAY(Text), default=list, server_default="{}")
    effective_from: Mapped[date | None] = mapped_column(Date)
    effective_to: Mapped[date | None] = mapped_column(Date)
    metadata_version: Mapped[int] = mapped_column(Integer, default=0, server_default="0")
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class Chunk(Base):
    __tablename__ = "chunks"
    __table_args__ = (
        Index("ux_chunks_document_ordinal", "document_id", "ordinal", unique=True),
        Index("ix_chunks_workspace_kb", "workspace_id", "knowledge_base_id"),
        CheckConstraint(
            "injection_status IN ('clean', 'injection_risk', 'blocked', 'unscanned')",
            name="ck_chunks_injection_status",
        ),
    )

    id: Mapped[uuid.UUID] = mapped_column(primary_key=True)
    document_id: Mapped[uuid.UUID] = mapped_column(ForeignKey("indexed_documents.document_id", ondelete="CASCADE"))
    workspace_id: Mapped[uuid.UUID]
    knowledge_base_id: Mapped[uuid.UUID]
    ordinal: Mapped[int] = mapped_column(Integer)
    content: Mapped[str] = mapped_column(Text)
    context_header: Mapped[str] = mapped_column(Text)
    heading_path: Mapped[str | None] = mapped_column(Text)
    page: Mapped[int | None] = mapped_column(Integer)
    token_count: Mapped[int] = mapped_column(Integer)
    overlap_chars: Mapped[int] = mapped_column(Integer, default=0)
    # CF-41: kết quả quét prompt injection (ingestion/injection.py). `blocked` không bao giờ được index/retrieve.
    # Điểm + id luật khớp nằm ở metadata["injection"].
    injection_status: Mapped[str] = mapped_column(String(16), default="unscanned", server_default="unscanned")
    metadata_: Mapped[dict[str, Any]] = mapped_column("metadata", JSONB, default=dict)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
