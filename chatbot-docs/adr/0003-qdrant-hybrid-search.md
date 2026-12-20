# ADR-0003 — Qdrant + hybrid search, Postgres là nguồn sự thật của chunk

**Trạng thái:** Accepted · 2026-12-04

## Quyết định
- Vector DB: **Qdrant** — hỗ trợ named vectors dense + sparse (modifier IDF), lọc payload nhanh,
  multitenancy theo payload (`is_tenant`).
- Collection theo **không gian embedding** (`chunks__{model}__{dims}`), không theo KB: nhiều KB cùng model
  truy vấn một lần với filter `knowledge_base_id IN (...)`. KB khác model → truy vấn từng collection rồi RRF.
- Fusion **RRF phía client** (Python) thay vì Fusion API của Qdrant, để giữ được điểm cosine gốc cho
  cổng fallback và dễ unit test.
- Nội dung chunk ở **Postgres** (`knowledge.chunks`); Qdrant chỉ giữ vector + payload lọc → rebuild được.

## Hệ quả
- (+) Mất/hỏng Qdrant → chạy lại index từ `chunks` (script M1), không cần gọi lại parse.
- (+) Neighbor expansion là truy vấn SQL đơn giản `ordinal BETWEEN`.
- (−) Mỗi truy vấn thêm 1 query Postgres lấy nội dung (≤ 10 ms với index PK).

## Phương án đã loại
- **pgvector**: gọn hạ tầng nhưng hybrid sparse/IDF và lọc multitenancy kém hơn ở quy mô lớn.
  Có thể cân nhắc lại nếu cần giảm số thành phần vận hành.
- **Collection theo KB**: đơn giản nhưng số collection tăng tuyến tính → Qdrant khuyến nghị tránh.
