-- CF-60: khoá API cho tích hợp server-to-server, gắn với MỘT trợ lý. Chỉ lưu SHA-256 của khoá (khoá 256-bit ngẫu
-- nhiên ⇒ không cần hàm băm chậm); prefix ngẫu nhiên để tra cứu + hiển thị. Thu hồi = revoked_at (giữ hàng cho nhật ký,
-- usage). Xoá trợ lý ⇒ xoá khoá (và hội thoại của khoá) theo.
CREATE TABLE api_keys (
    id           UUID PRIMARY KEY,
    workspace_id UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    assistant_id UUID        NOT NULL REFERENCES assistants (id) ON DELETE CASCADE,
    name         TEXT        NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    prefix       TEXT        NOT NULL UNIQUE CHECK (prefix ~ '^[a-z0-9]{12}$'),
    secret_hash  TEXT        NOT NULL CHECK (secret_hash ~ '^[0-9a-f]{64}$'),
    created_by   UUID,                                  -- không FK: người tạo rời workspace vẫn giữ khoá
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ
);
CREATE INDEX ix_api_keys_ws ON api_keys (workspace_id, created_at DESC);

-- Hội thoại qua API thuộc về khoá, không thuộc người dùng nào (expand: cột mới nullable, nới NOT NULL của user_id).
ALTER TABLE conversations ADD COLUMN api_key_id UUID REFERENCES api_keys (id) ON DELETE CASCADE;
ALTER TABLE conversations ALTER COLUMN user_id DROP NOT NULL;
ALTER TABLE conversations
    ADD CONSTRAINT ck_conversations_owner CHECK (num_nonnulls(user_id, api_key_id) = 1);
CREATE INDEX ix_conversations_api_key ON conversations (api_key_id) WHERE api_key_id IS NOT NULL;
