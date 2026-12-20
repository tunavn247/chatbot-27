-- CF-34: trace từng bước của chat run (JSON do knowledge-engine tạo, platform chỉ lưu & trả lại nguyên văn).
ALTER TABLE messages ADD COLUMN trace_json TEXT;
