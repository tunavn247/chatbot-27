"""indexed_documents: bản sao metadata tài liệu để lọc khi truy vấn (CF-24)

Bản gốc ở platform-api (`documents`). Engine chép vào payload Qdrant (`doc_type`, `tags`, `effective_from`,
`effective_to`); re-embed/rebuild đọc lại từ đây. Tài liệu có sẵn: không metadata (version 0) cho tới khi được sửa hoặc
ingest lại.

Revision ID: 0003
Revises: 0002
Create Date: 2026-12-06
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0003"
down_revision: str | None = "0002"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column("indexed_documents", sa.Column("doc_type", sa.Text(), nullable=True))
    op.add_column(
        "indexed_documents",
        sa.Column("tags", postgresql.ARRAY(sa.Text()), nullable=False, server_default="{}"),
    )
    op.add_column("indexed_documents", sa.Column("effective_from", sa.Date(), nullable=True))
    op.add_column("indexed_documents", sa.Column("effective_to", sa.Date(), nullable=True))
    op.add_column(
        "indexed_documents",
        sa.Column("metadata_version", sa.Integer(), nullable=False, server_default="0"),
    )


def downgrade() -> None:
    for column in ("metadata_version", "effective_to", "effective_from", "tags", "doc_type"):
        op.drop_column("indexed_documents", column)
