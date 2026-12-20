# Quan sát (observability)

## Hiện có (M0)
| Nguồn | platform-api | knowledge-engine |
|---|---|---|
| Health | `/actuator/health` (liveness/readiness probes) | `/health` (liveness), `/ready` (Postgres, Qdrant, Redis) |
| Metrics | `/actuator/metrics` (cần JWT) | — |
| Log | Logback text; `LOG_LEVEL` | structlog JSON (`LOG_JSON=true`), `LOG_LEVEL` |
| Định danh tương quan | `runId` của lượt chat lưu ở `messages.run_id` | `run_id` trong log pipeline chat |

Mỗi lượt chat lưu `model`, `input_tokens`, `output_tokens`, `latency_ms`, `status` — đủ để thống kê chi phí và
tỉ lệ fallback bằng SQL:

```sql
-- Tỉ lệ fallback & token theo ngày (DB platform)
select date_trunc('day', created_at) d,
       count(*) filter (where status = 'FALLBACK')::float / count(*) as fallback_rate,
       sum(input_tokens) in_tok, sum(output_tokens) out_tok,
       percentile_cont(0.95) within group (order by latency_ms) p95_ms
from messages where role = 'ASSISTANT' group by 1 order by 1 desc;

-- Câu trả lời bị đánh giá 👎 gần đây (đầu vào cho golden set — quality/rag-evaluation.md)
select m.content, f.comment, f.created_at
from message_feedback f join messages m on m.id = f.message_id
where f.rating = 'DOWN' order by f.created_at desc limit 50;
```

## Chỉ số cần theo dõi
| Chỉ số | Ngưỡng cảnh báo gợi ý | Ý nghĩa |
|---|---|---|
| Tỉ lệ `FAILED` trong lượt chat | > 2% / 15 phút | nhà cung cấp lỗi, key hết hạn, engine down |
| Tỉ lệ `FALLBACK` | tăng đột biến so với tuần trước | tài liệu thiếu, ngưỡng sai, embedding đổi |
| p95 thời gian tới token đầu | > 5 s | retrieval/rerank chậm hoặc model chậm |
| Tài liệu `QUEUED` > 10 phút | > 0 | worker dừng / Redis lỗi |
| `XINFO GROUPS ingestion:jobs` → `lag`, `pending` | tăng liên tục | worker không theo kịp / đã dừng |
| `XLEN ingestion:dead` | tăng | tài liệu làm sập worker 3 lần (log `worker.dead_letter`) — xem tệp, thử index lại |
| Tài liệu `FAILED` | theo dõi theo ngày | định dạng lạ, lỗi parse, quota embedding |
| Tỉ lệ 👎 | > 15% | chất lượng câu trả lời giảm — chạy eval (`knowledge_engine.evals`, CF-31) |

## Tracing phân tán (CF-50)
Một trace đi xuyên: request HTTP vào platform-api → gọi engine (`traceparent` gắn tay vì `java.net.http` không
tự instrument) → FastAPI → các lời gọi httpx tới nhà cung cấp LLM/embedding. Upload/lập chỉ mục lại: platform ghi
`traceparent` vào job Redis, worker mở span `ingestion.process` nối tiếp cùng trace.

| | platform-api | knowledge-engine |
|---|---|---|
| Log | `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs` (compose) → JSON có `traceId`, `spanId` | `LOG_JSON=true` → `trace_id`, `span_id` |
| Xuất span | khi có `OTEL_EXPORTER_OTLP_ENDPOINT` (Boot ánh xạ biến `OTEL_*`) | như bên trái; service `knowledge-engine-api`/`-worker` |
| Lấy mẫu | `TRACING_SAMPLE_RATE` (mặc định 1.0) | theo quyết định của platform (parent-based) |
| Metric OTLP | tắt; bật `OTLP_METRICS_ENABLED=true` khi có collector nhận metric | — |

Chạy thử với Jaeger: `docker compose -f compose.yaml -f compose.observability.yaml --profile app up -d --build`,
mở http://localhost:16686. Tìm theo `trace_id` trong log để nhảy thẳng tới trace. Đã kiểm chứng (2026-12-05): một
trace upload đi platform-api (`xadd`) → worker `ingestion.process` → callback về platform; chat/chunk preview đi
platform-api → knowledge-engine-api. API truy vấn của Jaeger v2 là `/api/v3/...` (vd. `/api/v3/services`).

Healthcheck worker: worker không mở cổng HTTP → compose đặt `WORKER_HEARTBEAT_FILE`; vòng đọc Redis chạm tệp này
(≤ 5 s/lần, kể cả khi Redis tạm mất) và healthcheck báo lỗi nếu tệp cũ hơn 60 s (vòng lặp bị treo/chết).

**Trace RAG từng bước (CF-34)** khác tracing hạ tầng: lưu theo tin nhắn (`messages.trace_json`), xem trong UI chat
(nút "Trace") — điểm dense/rerank, ứng viên top 10, lý do fallback, thời gian từng bước, TTFT.

## Lộ trình
- **CF-15**: dashboard usage & chi phí theo bảng giá model.

Không bao giờ log: API key, nội dung `ProviderSpec`, access/refresh token, mật khẩu.
