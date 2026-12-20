-- CF-37: phiên bản system prompt (ảnh chụp bất biến) + thử nghiệm A/B. Trợ lý trỏ tới phiên bản đang dùng; khôi phục /
-- chọn bên thắng chỉ đổi con trỏ nên thống kê của một phiên bản không bị tách.
CREATE TABLE assistant_prompt_versions (
    id            UUID PRIMARY KEY,
    workspace_id  UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    assistant_id  UUID        NOT NULL REFERENCES assistants (id) ON DELETE CASCADE,
    version       INT         NOT NULL CHECK (version >= 1),
    system_prompt TEXT        NOT NULL,
    created_by    UUID,                                  -- không FK: người tạo rời workspace vẫn giữ lịch sử
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (assistant_id, version)
);

ALTER TABLE assistants
    ADD COLUMN prompt_version_id     UUID REFERENCES assistant_prompt_versions (id),
    ADD COLUMN experiment_version_id UUID REFERENCES assistant_prompt_versions (id),
    ADD COLUMN experiment_percent    INT CHECK (experiment_percent BETWEEN 1 AND 99),
    ADD CONSTRAINT ck_assistants_experiment CHECK ((experiment_version_id IS NULL) = (experiment_percent IS NULL));

-- Phiên bản prompt đã dùng: hội thoại (gán lúc tạo, giữ suốt thử nghiệm) và từng câu trả lời (để so sánh).
ALTER TABLE conversations ADD COLUMN prompt_version_id UUID REFERENCES assistant_prompt_versions (id) ON DELETE SET NULL;
ALTER TABLE messages ADD COLUMN prompt_version_id UUID REFERENCES assistant_prompt_versions (id) ON DELETE SET NULL;
CREATE INDEX ix_messages_prompt_version ON messages (prompt_version_id) WHERE prompt_version_id IS NOT NULL;

-- Backfill: mỗi trợ lý hiện có ⇒ phiên bản 1 = prompt hiện tại.
INSERT INTO assistant_prompt_versions (id, workspace_id, assistant_id, version, system_prompt, created_at)
SELECT gen_random_uuid(), workspace_id, id, 1, system_prompt, created_at FROM assistants;
UPDATE assistants a SET prompt_version_id = v.id FROM assistant_prompt_versions v WHERE v.assistant_id = a.id;
