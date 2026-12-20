-- Tuna Chatbot — platform schema v1. Spec: chatbot-docs/architecture/03-data-model.md
-- Quy ước: PK UUID (UUIDv7 sinh ở app), TIMESTAMPTZ, trạng thái TEXT + CHECK, JSON lưu TEXT (M0).

-- ===================================================================== identity / workspace
CREATE TABLE users (
    id              UUID PRIMARY KEY,
    email           TEXT        NOT NULL,
    password_hash   TEXT        NOT NULL,
    display_name    TEXT        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_users_email ON users (lower(email));

CREATE TABLE workspaces (
    id          UUID PRIMARY KEY,
    name        TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE workspace_members (
    workspace_id UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    user_id      UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role         TEXT        NOT NULL CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER')),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (workspace_id, user_id)
);
CREATE INDEX ix_workspace_members_user ON workspace_members (user_id);

CREATE TABLE refresh_tokens (
    id          UUID PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash  TEXT        NOT NULL UNIQUE,
    family_id   UUID        NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_refresh_tokens_family ON refresh_tokens (family_id);

-- ===================================================================== provider
CREATE TABLE provider_connections (
    id                      UUID PRIMARY KEY,
    workspace_id            UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    name                    TEXT        NOT NULL,
    preset                  TEXT        NOT NULL,
    type                    TEXT        NOT NULL CHECK (type IN ('OPENAI_COMPATIBLE', 'ANTHROPIC', 'MOCK')),
    base_url                TEXT,
    api_key_encrypted       TEXT,
    api_key_hint            TEXT,
    default_chat_model      TEXT,
    default_embedding_model TEXT,
    extra_headers_json      TEXT        NOT NULL DEFAULT '{}',
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_provider_connections_ws ON provider_connections (workspace_id, created_at);

-- ===================================================================== knowledge
CREATE TABLE knowledge_bases (
    id                      UUID PRIMARY KEY,
    workspace_id            UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    name                    TEXT        NOT NULL,
    description             TEXT,
    embedding_connection_id UUID        NOT NULL REFERENCES provider_connections (id) ON DELETE RESTRICT,
    embedding_model         TEXT        NOT NULL,
    embedding_dimensions    INT         NOT NULL CHECK (embedding_dimensions > 0),
    chunk_size              INT         NOT NULL DEFAULT 500 CHECK (chunk_size BETWEEN 100 AND 4000),
    chunk_overlap           INT         NOT NULL DEFAULT 60 CHECK (chunk_overlap >= 0),
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_knowledge_bases_ws ON knowledge_bases (workspace_id, created_at);

CREATE TABLE documents (
    id                  UUID PRIMARY KEY,
    workspace_id        UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    knowledge_base_id   UUID        NOT NULL REFERENCES knowledge_bases (id) ON DELETE CASCADE,
    filename            TEXT        NOT NULL,
    content_type        TEXT,
    size_bytes          BIGINT      NOT NULL,
    sha256              TEXT        NOT NULL,
    storage_key         TEXT        NOT NULL,
    status              TEXT        NOT NULL CHECK (status IN ('QUEUED', 'PROCESSING', 'READY', 'FAILED')),
    chunk_count         INT         NOT NULL DEFAULT 0,
    error               TEXT,
    ingested_at         TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ux_documents_kb_sha UNIQUE (knowledge_base_id, sha256)
);
CREATE INDEX ix_documents_ws_kb ON documents (workspace_id, knowledge_base_id, created_at);
CREATE INDEX ix_documents_status ON documents (status, updated_at);

-- ===================================================================== assistant
CREATE TABLE assistants (
    id                   UUID PRIMARY KEY,
    workspace_id         UUID          NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    name                 TEXT          NOT NULL,
    description          TEXT,
    system_prompt        TEXT          NOT NULL DEFAULT '',
    chat_connection_id   UUID          NOT NULL REFERENCES provider_connections (id) ON DELETE RESTRICT,
    chat_model           TEXT          NOT NULL,
    temperature          NUMERIC(3, 2) CHECK (temperature BETWEEN 0 AND 2),
    max_tokens           INT           NOT NULL DEFAULT 2048 CHECK (max_tokens > 0),
    reasoning_effort     TEXT,
    answer_mode          TEXT          NOT NULL DEFAULT 'STRICT' CHECK (answer_mode IN ('STRICT', 'BALANCED')),
    fallback_message     TEXT          NOT NULL,
    top_k                INT           NOT NULL DEFAULT 6 CHECK (top_k BETWEEN 1 AND 20),
    score_threshold      NUMERIC(4, 3) NOT NULL DEFAULT 0.300 CHECK (score_threshold BETWEEN 0 AND 1),
    neighbor_window      INT           NOT NULL DEFAULT 1 CHECK (neighbor_window BETWEEN 0 AND 3),
    rerank_connection_id UUID          REFERENCES provider_connections (id) ON DELETE SET NULL,
    rerank_model         TEXT,
    created_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX ix_assistants_ws ON assistants (workspace_id, created_at);

CREATE TABLE assistant_knowledge_bases (
    assistant_id      UUID NOT NULL REFERENCES assistants (id) ON DELETE CASCADE,
    knowledge_base_id UUID NOT NULL REFERENCES knowledge_bases (id) ON DELETE CASCADE,
    PRIMARY KEY (assistant_id, knowledge_base_id)
);

-- ===================================================================== conversation
CREATE TABLE conversations (
    id           UUID PRIMARY KEY,
    workspace_id UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    assistant_id UUID        NOT NULL REFERENCES assistants (id) ON DELETE CASCADE,
    user_id      UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    title        TEXT        NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_conversations_ws_user ON conversations (workspace_id, user_id, updated_at DESC);

CREATE TABLE messages (
    id              UUID PRIMARY KEY,
    conversation_id UUID        NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    workspace_id    UUID        NOT NULL,
    role            TEXT        NOT NULL CHECK (role IN ('USER', 'ASSISTANT')),
    content         TEXT        NOT NULL,
    status          TEXT        NOT NULL CHECK (status IN ('COMPLETED', 'FALLBACK', 'FAILED', 'CANCELLED')),
    sources_json    TEXT        NOT NULL DEFAULT '[]',
    citations_json  TEXT        NOT NULL DEFAULT '[]',
    model           TEXT,
    input_tokens    INT,
    output_tokens   INT,
    latency_ms      INT,
    run_id          UUID,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_messages_conversation ON messages (conversation_id, created_at);

CREATE TABLE message_feedback (
    message_id   UUID        NOT NULL REFERENCES messages (id) ON DELETE CASCADE,
    user_id      UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    workspace_id UUID        NOT NULL,
    rating       TEXT        NOT NULL CHECK (rating IN ('UP', 'DOWN')),
    comment      TEXT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (message_id, user_id)
);
