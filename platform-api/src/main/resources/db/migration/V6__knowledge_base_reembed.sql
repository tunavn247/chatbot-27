-- CF-23 (FR-25): đổi model embedding của knowledge base → nhúng lại toàn bộ vào collection của không gian embedding
-- mới rồi mới chuyển (zero-downtime). Trong lúc chạy KB vẫn phục vụ bằng embedding hiện tại; pending_* là đích.
-- reembed_id: mã của lần chạy hiện tại — engine gửi kèm mọi callback, lệch mã (đã huỷ/chạy lại) ⇒ 409.
ALTER TABLE knowledge_bases
    ADD COLUMN pending_embedding_connection_id UUID REFERENCES provider_connections (id) ON DELETE RESTRICT,
    ADD COLUMN pending_embedding_model         TEXT,
    ADD COLUMN pending_embedding_dimensions    INT CHECK (pending_embedding_dimensions > 0),
    ADD COLUMN reembed_id                      UUID,
    ADD COLUMN reembed_status                  TEXT CHECK (reembed_status IN ('RUNNING', 'FAILED')),
    ADD COLUMN reembed_done                    INT  NOT NULL DEFAULT 0 CHECK (reembed_done >= 0),
    ADD COLUMN reembed_total                   INT  NOT NULL DEFAULT 0 CHECK (reembed_total >= 0),
    ADD COLUMN reembed_error                   TEXT,
    ADD COLUMN reembed_started_at              TIMESTAMPTZ,
    ADD COLUMN reembed_updated_at              TIMESTAMPTZ,
    ADD CONSTRAINT ck_knowledge_bases_reembed CHECK (
        (reembed_status IS NULL AND reembed_id IS NULL AND pending_embedding_connection_id IS NULL
            AND pending_embedding_model IS NULL AND pending_embedding_dimensions IS NULL)
        OR (reembed_status IS NOT NULL AND reembed_id IS NOT NULL AND pending_embedding_connection_id IS NOT NULL
            AND pending_embedding_model IS NOT NULL AND pending_embedding_dimensions IS NOT NULL));

-- Job định kỳ tìm lần nhúng lại RUNNING không có tiến độ quá lâu (job thất lạc) để đẩy lại.
CREATE INDEX ix_knowledge_bases_reembed ON knowledge_bases (reembed_status, reembed_updated_at)
    WHERE reembed_status IS NOT NULL;
