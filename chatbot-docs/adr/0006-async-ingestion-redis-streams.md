# ADR-0006 — Ingest bất đồng bộ qua Redis Streams

**Trạng thái:** Accepted · 2026-12-04

## Quyết định
- platform-api `XADD ingestion:jobs MAXLEN ~ 10000 * documentId <id>` sau khi commit bản ghi document.
- Worker dùng consumer group `knowledge-engine`, `XREADGROUP` block 5 s, xử lý xong mới `XACK`.
- Worker chết giữa chừng → message ở PEL; mọi worker chạy `XAUTOCLAIM` **mỗi 60 s** (có phân trang), lấy lại
  message idle > 10 phút.
- Trạng thái báo về platform-api qua HTTP nội bộ (`ingestion-status`), không qua stream thứ hai.
- Pipeline idempotent (xoá chunk/point cũ của document trước khi ghi) → xử lý lặp an toàn.

## Hệ quả
- (+) Redis vốn cần cho rate limit/cache → không thêm hạ tầng (RabbitMQ/Kafka).
- (−) XADD sau commit có thể thất bại → document kẹt `QUEUED`. Đã làm (CF-20): job định kỳ (2 phút) re-enqueue
  document `QUEUED` quá 5 phút — **trừ khi** consumer group còn `lag > 0` (worker chậm/tắt, job vẫn trong stream →
  không dồn bản sao). Cần chặt hơn nữa thì chuyển sang transactional outbox.
- (−) Message thất lạc khi đang xử lý (Redis mất dữ liệu, bị trim) → document kẹt `PROCESSING`. Đã làm (CF-20):
  `PROCESSING` quá `app.ingestion-processing-timeout` (mặc định 30 phút, phải > 10 phút × 3 lần giao) → `UPDATE`
  có điều kiện về `QUEUED` (không ghi đè READY/FAILED engine vừa báo) rồi XADD sau commit.
- (−) Không có dead-letter sẵn. Đã làm (CF-21): sau `XAUTOCLAIM`, đọc `times_delivered` (`XPENDING`); quá 3 lần →
  báo `FAILED` cho platform-api, chép sang stream `ingestion:dead` (MAXLEN ~ 10000), rồi ACK. Nếu platform-api
  chưa ghi nhận `FAILED` thì giữ trong PEL để lần reclaim sau thử lại.

## Phương án đã loại
- Celery: nặng, cần broker riêng và gắn chặt Python; dự án cũ gặp vấn đề lock/heartbeat.
- Postgres `SKIP LOCKED` queue: hợp lý nhưng engine sẽ phải đọc DB của platform.
