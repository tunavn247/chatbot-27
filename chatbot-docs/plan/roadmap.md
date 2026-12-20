# Roadmap

Mỗi milestone kết thúc bằng một bản demo chạy được + eval (từ M1). Thời lượng ước tính cho 1 dev toàn thời gian.

```mermaid
gantt
  dateFormat YYYY-MM-DD
  title Tuna Chatbot — lộ trình
  section Nền tảng
  M0 Skeleton end-to-end        :done,   m0, 2026-12-04, 3d
  M1 Chất lượng & vận hành      :active, m1, after m0, 14d
  M2 Sẵn sàng nội bộ (beta)     :        m2, after m1, 21d
  section Mở rộng
  M3 RAG nâng cao & chi phí     :        m3, after m2, 21d
  M4 Tích hợp & bảo mật doanh nghiệp :  m4, after m3, 21d
  M5 Kênh & thương mại hoá      :        m5, after m4, 28d
```

## M0 — Skeleton end-to-end ✅
**Mục tiêu:** luồng dọc chạy được, khung chuẩn cho mọi service.
- Repo + CLAUDE.md + README cho 5 repo; compose hạ tầng; Dockerfile từng service.
- platform-api: auth (JWT + refresh rotation), workspace cá nhân, provider connection (AES-GCM), KB, upload,
  trợ lý, hội thoại, chat SSE proxy, feedback, API nội bộ cho worker.
- knowledge-engine: adapter OpenAI-compatible / Anthropic / Mock, parser PDF/DOCX/HTML/MD/TXT/CSV/XLSX,
  chunker theo cấu trúc + context header, hybrid dense/sparse + RRF, rerank tuỳ chọn, neighbor expansion,
  cổng fallback, rewrite nhiều lượt, smalltalk, SSE.
- studio-web: đăng nhập, quản lý provider/KB/tài liệu/trợ lý, chat streaming có trích dẫn.
- **Demo:** không cần API key (provider Mock) hoặc với key thật.

## M1 — Chất lượng & vận hành (2 tuần)
**Mục tiêu:** đo được chất lượng, vận hành không mất dữ liệu.
- Eval: golden set ≥ 50 câu (có câu không trả lời được), runner tính hit@k, citation precision, fallback đúng, LLM-judge correctness. (`CF-30..33`)
- Trace từng bước chat run (`chat_runs`, `chat_run_steps` ở DB knowledge) + màn hình xem trace. (`CF-34`)
- Ingest bền: re-enqueue document kẹt, dead-letter sau 3 lần, `XAUTOCLAIM`. (`CF-20, CF-21`)
- OpenTelemetry (traces xuyên platform → engine), log JSON có trace_id. (`CF-50`)
- CI cho 3 service (lint, type-check, test, build image), Renovate. (`CF-51, CF-52`)
- Rate limit `/auth` + `/chat` (Redis). (`CF-40`)
- Lưu tệp S3-compatible. (`CF-22`)
- Hủy stream phía server (client disconnect → đánh dấu `CANCELLED`). (`CF-12`)

## M2 — Sẵn sàng nội bộ / beta (3 tuần)
- Mời thành viên, RBAC OWNER/ADMIN/MEMBER, chuyển workspace. (`CF-01, CF-02`)
- Reranker bật mặc định khi KB lớn; hiệu chỉnh ngưỡng theo eval. (`CF-35`)
- Đổi model embedding KB → re-embed zero-downtime. (`CF-23`)
- Fallback provider cho trợ lý (lỗi/timeout → provider dự phòng). (`CF-13`)
- Quét prompt injection lúc ingest. (`CF-41`)
- Xoay khoá mã hoá (key rotation). (`CF-42`)
- Đổi tên hội thoại, tìm kiếm hội thoại; xuất hội thoại. (`CF-14`)

## M3 — RAG nâng cao & chi phí (3 tuần)
- Per-intent routing + query decomposition (so sánh, multi-hop). (`CF-36`)
- Metadata tài liệu + lọc (loại, hiệu lực, tag). (`CF-24`)
- Docling/OCR, table-aware retrieval. (`CF-25`)
- Dashboard usage/chi phí; hạn mức token theo workspace. (`CF-15, CF-16`)
- Prompt template có version + A/B theo eval. (`CF-37`)

## M4 — Tích hợp & bảo mật doanh nghiệp (3 tuần)
- Public API key + widget nhúng (`chat-widget` — service web mới). (`CF-60, CF-61`)
- SSO OIDC; JWT RS256 + JWKS; mTLS nội bộ. (`CF-43, CF-44`)
- Nguồn dữ liệu đồng bộ: URL/sitemap crawler, Google Drive, Notion. (`CF-26`)
- Semantic cache câu trả lời. (`CF-38`)
- Audit log. (`CF-45`)

## M5 — Kênh & thương mại hoá (4 tuần)
- Kênh Zalo OA / Messenger / Telegram (`channel-gateway` — service mới). (`CF-62`)
- Managed key + billing theo token. (`CF-17`)
- Agentic retrieval (công cụ tra cứu nhiều bước). (`CF-39`)
- Triển khai đa node / Kubernetes (Helm). (`CF-53`)
