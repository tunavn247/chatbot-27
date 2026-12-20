-- CF-24: metadata tài liệu (loại văn bản, tag, ngày hiệu lực) + bộ lọc tài liệu của trợ lý áp vào retrieval.
-- Giá trị đã được chuẩn hoá ở service (knowledge/DocumentLabels): tag lowercase, không trùng; loại giữ cách viết hiển thị.
-- metadata_version tăng mỗi lần sửa — engine giữ bản sao kèm version để bỏ job đồng bộ cũ và phát hiện ingest dùng
-- metadata đã lỗi thời (07-api-contracts § Job Redis `document_metadata`).
ALTER TABLE documents
    ADD COLUMN doc_type         TEXT CHECK (doc_type IS NULL OR length(doc_type) BETWEEN 1 AND 50),
    ADD COLUMN tags             TEXT[] NOT NULL DEFAULT '{}' CHECK (cardinality(tags) <= 20),
    ADD COLUMN effective_from   DATE,
    ADD COLUMN effective_to     DATE,
    ADD COLUMN metadata_version INT    NOT NULL DEFAULT 0 CHECK (metadata_version >= 0),
    ADD CONSTRAINT ck_documents_effective_range CHECK (
        effective_from IS NULL OR effective_to IS NULL OR effective_from <= effective_to);

-- Bộ lọc của trợ lý: tag (any-of), loại văn bản (any-of), chỉ tài liệu còn hiệu lực. Rỗng + FALSE = không lọc.
ALTER TABLE assistants
    ADD COLUMN filter_tags           TEXT[]  NOT NULL DEFAULT '{}' CHECK (cardinality(filter_tags) <= 20),
    ADD COLUMN filter_doc_types      TEXT[]  NOT NULL DEFAULT '{}' CHECK (cardinality(filter_doc_types) <= 20),
    ADD COLUMN filter_effective_only BOOLEAN NOT NULL DEFAULT FALSE;
