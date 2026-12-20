-- CF-15 (FR-53): bảng giá model theo workspace (quản trị viên tự nhập — không hard-code giá nhà cung cấp) + index cho
-- truy vấn tổng hợp usage theo khoảng thời gian.
CREATE TABLE model_prices (
    id              UUID PRIMARY KEY,
    workspace_id    UUID           NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    model           TEXT           NOT NULL CHECK (length(model) BETWEEN 1 AND 200),
    input_per_mtok  NUMERIC(13, 6) NOT NULL CHECK (input_per_mtok >= 0),   -- giá / 1 triệu token vào
    output_per_mtok NUMERIC(13, 6) NOT NULL CHECK (output_per_mtok >= 0),  -- giá / 1 triệu token ra
    currency        TEXT           NOT NULL DEFAULT 'USD' CHECK (currency ~ '^[A-Z]{3}$'),
    created_at      TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT ux_model_prices_ws_model UNIQUE (workspace_id, model)
);

-- Dashboard usage: lọc theo workspace + khoảng created_at, chỉ câu trả lời của trợ lý.
CREATE INDEX ix_messages_ws_created ON messages (workspace_id, created_at) WHERE role = 'ASSISTANT';
