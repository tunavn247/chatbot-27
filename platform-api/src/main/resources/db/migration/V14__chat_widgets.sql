-- CF-61: widget chat nhúng web. Khoá công khai (nằm trong HTML của website) + danh sách origin được phép; mỗi trình
-- duyệt là một khách ẩn danh với token riêng (DB chỉ giữ SHA-256). Hội thoại widget thuộc về khách.
CREATE TABLE chat_widgets (
    id              UUID PRIMARY KEY,
    workspace_id    UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    assistant_id    UUID        NOT NULL REFERENCES assistants (id) ON DELETE CASCADE,
    name            TEXT        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 100),
    public_key      TEXT        NOT NULL UNIQUE CHECK (public_key ~ '^tcbw_[a-z0-9]{24}$'),
    allowed_origins TEXT[]      NOT NULL CHECK (cardinality(allowed_origins) BETWEEN 1 AND 20),
    title           TEXT        CHECK (char_length(title) <= 100),
    welcome_message TEXT        CHECK (char_length(welcome_message) <= 500),
    color           TEXT        NOT NULL CHECK (color ~ '^#[0-9a-f]{6}$'),
    created_by      UUID,                                -- không FK: người tạo rời workspace vẫn giữ lịch sử
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    disabled_at     TIMESTAMPTZ
);
CREATE INDEX ix_chat_widgets_workspace ON chat_widgets (workspace_id, created_at DESC);

CREATE TABLE widget_visitors (
    id           UUID PRIMARY KEY,
    widget_id    UUID        NOT NULL REFERENCES chat_widgets (id) ON DELETE CASCADE,
    workspace_id UUID        NOT NULL,
    token_hash   TEXT        NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_widget_visitors_widget ON widget_visitors (widget_id);

ALTER TABLE conversations
    ADD COLUMN widget_id         UUID REFERENCES chat_widgets (id) ON DELETE CASCADE,
    ADD COLUMN widget_visitor_id UUID REFERENCES widget_visitors (id) ON DELETE CASCADE,
    DROP CONSTRAINT ck_conversations_owner,
    ADD CONSTRAINT ck_conversations_owner CHECK (num_nonnulls(user_id, api_key_id, widget_visitor_id) = 1),
    ADD CONSTRAINT ck_conversations_widget CHECK ((widget_id IS NULL) = (widget_visitor_id IS NULL));
CREATE INDEX ix_conversations_widget_visitor ON conversations (widget_visitor_id) WHERE widget_visitor_id IS NOT NULL;
