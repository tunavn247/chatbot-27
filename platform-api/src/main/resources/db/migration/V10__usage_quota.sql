-- CF-16 (FR-15): hạn mức token theo workspace / tháng.
-- usage_counters: tổng token câu trả lời theo tháng UTC, cộng trong cùng transaction lưu tin nhắn (listener đồng bộ) —
-- không giảm khi xoá hội thoại (khác dashboard CF-15 vốn đọc thẳng `messages`). Nền cho sổ cái usage chi tiết sau này.
CREATE TABLE usage_counters (
    workspace_id       UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    period             DATE        NOT NULL CHECK (extract(day FROM period) = 1), -- ngày 1 của tháng (UTC)
    assistant_messages BIGINT      NOT NULL DEFAULT 0 CHECK (assistant_messages >= 0),
    input_tokens       BIGINT      NOT NULL DEFAULT 0 CHECK (input_tokens >= 0),
    output_tokens      BIGINT      NOT NULL DEFAULT 0 CHECK (output_tokens >= 0),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (workspace_id, period)
);

-- Không có hàng = không giới hạn.
CREATE TABLE token_quotas (
    workspace_id        UUID PRIMARY KEY REFERENCES workspaces (id) ON DELETE CASCADE,
    monthly_token_limit BIGINT      NOT NULL CHECK (monthly_token_limit BETWEEN 1 AND 1000000000000),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Backfill từ tin nhắn hiện có để tháng đang chạy đúng ngay khi triển khai (cùng phạm vi đếm với CF-15).
INSERT INTO usage_counters (workspace_id, period, assistant_messages, input_tokens, output_tokens)
SELECT workspace_id,
       date_trunc('month', created_at AT TIME ZONE 'UTC')::date,
       count(*),
       coalesce(sum(greatest(input_tokens, 0)), 0),
       coalesce(sum(greatest(output_tokens, 0)), 0)
FROM messages
WHERE role = 'ASSISTANT'
GROUP BY 1, 2;
