"""chunks.injection_status: kết quả quét prompt injection lúc ingest (CF-41)

Chunk có sẵn trước migration mang `unscanned` cho tới khi tài liệu được ingest lại.

Revision ID: 0002
Revises: 0001
Create Date: 2026-12-05
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0002"
down_revision: str | None = "0001"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column(
        "chunks",
        sa.Column("injection_status", sa.String(16), nullable=False, server_default="unscanned"),
    )
    op.create_check_constraint(
        "ck_chunks_injection_status",
        "chunks",
        "injection_status IN ('clean', 'injection_risk', 'blocked', 'unscanned')",
    )


def downgrade() -> None:
    op.drop_constraint("ck_chunks_injection_status", "chunks", type_="check")
    op.drop_column("chunks", "injection_status")
