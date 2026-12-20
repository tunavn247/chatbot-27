-- CF-01: mời thành viên + chuyển workspace.

-- Refresh token nhớ workspace đang dùng → refresh không quay về workspace cá nhân; thu hồi theo (user, workspace)
-- khi bị xoá khỏi workspace / đổi vai trò. NULL (token cũ) = workspace mặc định.
ALTER TABLE refresh_tokens ADD COLUMN workspace_id UUID REFERENCES workspaces (id) ON DELETE CASCADE;
CREATE INDEX ix_refresh_tokens_user_workspace ON refresh_tokens (user_id, workspace_id) WHERE revoked_at IS NULL;

CREATE TABLE workspace_invitations (
    id           UUID PRIMARY KEY,
    workspace_id UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    email        TEXT        NOT NULL,
    role         TEXT        NOT NULL CHECK (role IN ('ADMIN', 'MEMBER')),
    token_hash   TEXT        NOT NULL UNIQUE,                 -- SHA-256 của token trong link mời
    invited_by   UUID        REFERENCES users (id) ON DELETE SET NULL,
    expires_at   TIMESTAMPTZ NOT NULL,
    accepted_at  TIMESTAMPTZ,
    accepted_by  UUID        REFERENCES users (id) ON DELETE SET NULL,
    revoked_at   TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_invitations_workspace ON workspace_invitations (workspace_id, created_at DESC);
-- Mỗi email tối đa một lời mời đang chờ trong một workspace (mời lại = thu hồi lời mời cũ).
CREATE UNIQUE INDEX ux_invitations_pending ON workspace_invitations (workspace_id, lower(email))
    WHERE accepted_at IS NULL AND revoked_at IS NULL;
