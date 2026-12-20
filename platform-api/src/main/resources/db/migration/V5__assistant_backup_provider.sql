-- CF-13: provider dự phòng cho trợ lý — engine chuyển sang khi provider chính lỗi/không phản hồi trước token đầu tiên.
ALTER TABLE assistants
    ADD COLUMN backup_connection_id UUID REFERENCES provider_connections (id) ON DELETE RESTRICT,
    ADD COLUMN backup_chat_model    TEXT,
    ADD CONSTRAINT ck_assistants_backup_pair CHECK ((backup_connection_id IS NULL) = (backup_chat_model IS NULL));

CREATE INDEX ix_assistants_backup_connection ON assistants (backup_connection_id)
    WHERE backup_connection_id IS NOT NULL;
