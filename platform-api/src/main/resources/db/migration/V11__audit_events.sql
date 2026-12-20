-- CF-45: nhật ký thao tác quản trị theo workspace. Chỉ thêm (không có API sửa/xoá); job giữ hạn xoá bản ghi cũ.
-- id là UUIDv7 (tăng theo thời gian) ⇒ dùng làm con trỏ phân trang (keyset), không cần created_at trong khoá.
CREATE TABLE audit_events (
    id            UUID PRIMARY KEY,
    workspace_id  UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    actor_user_id UUID,                                   -- NULL = hệ thống; không FK: người bị xoá vẫn giữ dấu vết
    actor_email   TEXT,                                   -- ảnh chụp lúc ghi
    action        TEXT        NOT NULL CHECK (action ~ '^[a-z_]+\.[a-z_]+$'),
    target_type   TEXT,
    target_id     UUID,
    target_label  TEXT,                                   -- ảnh chụp tên đối tượng lúc ghi
    details       JSONB       NOT NULL DEFAULT '{}'::jsonb,
    ip            INET,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX ix_audit_events_ws ON audit_events (workspace_id, id DESC);
CREATE INDEX ix_audit_events_ws_action ON audit_events (workspace_id, action, id DESC);
CREATE INDEX ix_audit_events_created ON audit_events (created_at);
