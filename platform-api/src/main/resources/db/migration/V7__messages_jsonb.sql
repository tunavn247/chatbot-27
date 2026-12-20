-- CF-63: nguồn/trích dẫn của tin nhắn TEXT → JSONB để truy vấn được bên trong (vd. thống kê tài liệu được trích dẫn).
-- trace_json giữ TEXT: blob gỡ lỗi chỉ đọc nguyên khối (JSONB sẽ sắp xếp lại khoá). extra_headers_json của
-- provider_connections giữ TEXT: là ciphertext (v2:…) khi khác '{}'.
-- Đổi kiểu viết lại bảng (khoá ACCESS EXCLUSIVE) — chạy lúc ít tải nếu bảng messages lớn.
ALTER TABLE messages ALTER COLUMN sources_json DROP DEFAULT;
ALTER TABLE messages ALTER COLUMN sources_json TYPE JSONB USING COALESCE(NULLIF(sources_json, ''), '[]')::jsonb;
ALTER TABLE messages ALTER COLUMN sources_json SET DEFAULT '[]'::jsonb;

ALTER TABLE messages ALTER COLUMN citations_json DROP DEFAULT;
ALTER TABLE messages ALTER COLUMN citations_json TYPE JSONB USING COALESCE(NULLIF(citations_json, ''), '[]')::jsonb;
ALTER TABLE messages ALTER COLUMN citations_json SET DEFAULT '[]'::jsonb;

ALTER TABLE messages
    ADD CONSTRAINT ck_messages_sources_array CHECK (jsonb_typeof(sources_json) = 'array'),
    ADD CONSTRAINT ck_messages_citations_array CHECK (jsonb_typeof(citations_json) = 'array');
