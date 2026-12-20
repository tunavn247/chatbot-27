-- CF-03: quên mật khẩu qua email. Chỉ lưu SHA-256 của token (token nằm ở fragment link /reset-password#token=…).
CREATE TABLE password_reset_tokens (
    id         UUID PRIMARY KEY,
    user_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash TEXT        NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at    TIMESTAMPTZ,                                   -- đã dùng hoặc bị thay bằng token mới hơn
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_password_reset_user ON password_reset_tokens (user_id, created_at DESC);
