# 03 — Mô hình chi phí & gói dịch vụ

## Ai trả tiền AI?

Mặc định **BYOK (Bring Your Own Key)**: workspace tự nhập API key, chi phí LLM tính thẳng vào tài khoản
nhà cung cấp của họ. Nền tảng chỉ tốn hạ tầng (Postgres, Qdrant, Redis, compute). Đây là lý do provider
connection là khái niệm hạng nhất trong thiết kế.

Mở rộng sau (M5): **Managed key** — nền tảng dùng key của mình, tính phí theo token có markup.
Thiết kế sẵn: mọi câu trả lời đã ghi `input_tokens`, `output_tokens`, `model`, `provider` → đủ để tính tiền.

## Động lực chi phí

| Hạng mục | Tỷ trọng ước tính | Cách giảm |
|---|---|---|
| Token generate (chat) | 60–80% | Model rẻ cho câu đơn giản (routing theo intent — M3), giới hạn `max_tokens`, nén ngữ cảnh, prompt caching (Claude/OpenAI) |
| Token embedding (ingest) | 5–15% (một lần) | Dedup SHA-256, chỉ re-embed khi đổi model, cache embedding |
| Rerank | 5–10% | Chỉ bật khi KB lớn; rerank top-30 thay vì top-100 |
| Rewrite câu hỏi | 3–8% | Chỉ chạy khi có history; dùng model nhỏ |
| Hạ tầng | cố định | Qdrant + Postgres 1 node đủ cho ~1 triệu chunk |

## Gói dự kiến (khi thương mại hoá)

| Gói | Workspace members | KB | Dung lượng tài liệu | Tính năng |
|---|---|---|---|---|
| Free | 1 | 1 | 50 MB | BYOK, chat web |
| Pro | 5 | 10 | 2 GB | + reranker, eval, widget |
| Business | 50 | không giới hạn | 20 GB | + SSO, audit log, kênh Zalo/Messenger, SLA |

Hạn mức thực thi ở `platform-api` (module `workspace` — M3). Chưa cần billing ở M0–M2.
