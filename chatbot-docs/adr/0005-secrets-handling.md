# ADR-0005 — Secret chỉ ở platform-api

**Trạng thái:** Accepted · 2026-12-04

## Quyết định
- API key nhà cung cấp lưu mã hoá AES-256-GCM trong DB `platform`, khoá chủ từ env `PLATFORM_ENCRYPTION_KEY`.
  Xoay khoá (CF-42): ciphertext mang `kid`, khoá cũ trong `PLATFORM_ENCRYPTION_PREVIOUS_KEYS`, platform-api tự mã hoá
  lại khi khởi động — xem `architecture/06-security.md`.
- knowledge-engine **không có DB chứa secret**. Khi cần:
  - Chat (đồng bộ): platform-api đính `ProviderSpec` (có key) trong `ChatRequest` nội bộ.
  - Ingest (bất đồng bộ): message Redis chỉ có `documentId`; worker gọi `GET /internal/v1/documents/{id}/ingestion-spec`.
- Mọi API nội bộ yêu cầu `X-Service-Token` và chỉ chạy trên mạng nội bộ.

## Hệ quả
- (+) Một nơi duy nhất để audit, xoay khoá, thu hồi key.
- (+) Redis/hàng đợi không bao giờ chứa key.
- (−) Key đi qua mạng nội bộ dạng rõ trong payload HTTP → M4 bật mTLS / TLS nội bộ.

## Phương án đã loại
- Engine đọc chung bảng `provider_connections`: phá ranh giới DB, phải chia sẻ khoá mã hoá.
- Đưa key vào job message: key nằm trong Redis (persist AOF) — không chấp nhận.
