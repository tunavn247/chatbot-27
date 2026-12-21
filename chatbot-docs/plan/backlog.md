# Backlog

Mã task `CF-xx` dùng trong commit (`feat(chat): [CF-12] …`) ở **mọi** repo liên quan.
Priority: **P1** làm sớm (chặn việc khác / rủi ro mất dữ liệu) · **P2** cải thiện rõ · **P3** khi có nhu cầu.
Effort: **S** ≤ ½ ngày · **M** 1–2 ngày · **L** 3+ ngày. Status: `todo` · `doing` · `done`.
Repo: **P** platform-api · **K** knowledge-engine · **W** studio-web · **I** chatbot-infra · **D** chatbot-docs.

Khi bắt đầu một task lớn (M/L): tạo `plan/tasks/CF-xx-<slug>.md` (bối cảnh, thiết kế, tiêu chí chấp nhận,
kế hoạch test) trước khi code.

## Epic A — Tài khoản & workspace
| Mã | Task | Repo | M | P | E | Status |
|---|---|---|---|---|---|---|
| CF-00 | Auth email/mật khẩu, JWT, refresh rotation, workspace cá nhân | P W | M0 | P1 | M | done |
| CF-01 | Mời thành viên qua email (SMTP tuỳ chọn, luôn có link), chấp nhận lời mời, chuyển workspace, quản lý vai trò | P W I | M2 | P2 | M | done |
| CF-02 | RBAC: MEMBER chỉ chat; ADMIN quản trị; kiểm tra ở mọi endpoint (`RoleAccessIntegrationTest`) | P W | M2 | P1 | M | done |
| CF-03 | Đổi mật khẩu (thu hồi mọi phiên), quên mật khẩu qua email (link một lần 30 phút, không lộ email) | P W I | M2 | P2 | M | done |

## Epic B — Chat
| Mã | Task | Repo | M | P | E | Status |
|---|---|---|---|---|---|---|
| CF-10 | Chat SSE end-to-end, lưu tin nhắn + usage | P K W | M0 | P1 | L | done |
| CF-11 | Trích dẫn [n] + panel nguồn | K W | M0 | P1 | M | done |
| CF-12 | Client disconnect → huỷ upstream, lưu `CANCELLED` | P K | M1 | P1 | S | done |
| CF-13 | Provider dự phòng cho trợ lý (lỗi / không phản hồi trước token đầu → chuyển, ghi trace `failover`) | P K W | M2 | P2 | M | done |
| CF-14 | Đổi tên/tìm kiếm (tiêu đề + nội dung)/xuất hội thoại (Markdown, JSON — không kèm trace) | P W | M2 | P3 | M | done |
| CF-15 | Dashboard usage & chi phí (bảng giá model cấu hình được) — `UsageIntegrationTest`, trang `/usage`; follow-up: sổ cái `usage_events` cho embedding/tiêu đề | P W | M3 | P2 | M | done |
| CF-16 | Hạn mức token theo workspace/tháng — bộ đếm `usage_counters` (V10, không giảm khi xoá hội thoại) + `token_quotas`, chặn 429 `token_quota_exceeded`, thẻ hạn mức ở trang usage; `TokenQuotaIntegrationTest`, `QuotaPeriodTest` | P W | M3 | P2 | M | done |
| CF-17 | Managed key + billing | P W | M5 | P3 | L | todo |
| CF-18 | Tiêu đề hội thoại tự sinh bằng LLM | P K | M1 | P3 | S | done |

## Epic C — Ingest & tài liệu
| Mã | Task | Repo | M | P | E | Status |
|---|---|---|---|---|---|---|
| CF-19 | Upload, dedup SHA-256, parse/chunk/embed/index, trạng thái | P K W | M0 | P1 | L | done |
| CF-20 | Re-enqueue document kẹt `QUEUED`/`PROCESSING` (scheduler, chống dồn bản sao theo `lag`) | P | M1 | P1 | S | done |
| CF-21 | XAUTOCLAIM định kỳ + dead-letter (`ingestion:dead`) sau 3 lần | K | M1 | P1 | S | done |
| CF-22 | Storage S3-compatible (R2/MinIO/S3) — `STORAGE_TYPE=s3` (đã chạy thử với MinIO) | P I | M1 | P2 | S | done |
| CF-23 | Re-embed KB khi đổi model (collection mới → swap nguyên tử, dọn collection cũ; chặn sửa nội dung khi đang chạy; huỷ/thử lại) | P K W | M2 | P2 | L | done |
| CF-24 | Metadata tài liệu + filter khi truy vấn — `DocumentMetadataIntegrationTest`, `test_document_filter.py`, `lib/metadata.test.ts`; UI: cột "Phân loại" + lọc ở trang kho, mục "Lọc tài liệu" ở form trợ lý (2026-12-20) | P K W | M3 | P2 | M | done |
| CF-25 | Docling/OCR + table-aware retrieval | K | M3 | P2 | L | todo |
| CF-26 | Connector: URL/sitemap, Google Drive, Notion | P K | M4 | P3 | L | todo |
| CF-27 | Dựng lại Qdrant: "lập chỉ mục lại cả kho/toàn bộ" qua platform-api (chunks không lưu vector → phải embed lại bằng key của platform) | P K W | M1 | P2 | S | done |
| CF-28 | Xem trước chunk của tài liệu (debug ingest) | P K W | M1 | P2 | S | done |

## Epic D — Chất lượng RAG
| Mã | Task | Repo | M | P | E | Status |
|---|---|---|---|---|---|---|
| CF-30 | Định dạng golden set (YAML) + bộ mẫu ≥ 50 câu, nhóm theo loại câu hỏi | D K | M1 | P1 | M | done |
| CF-31 | Eval runner: hit@k, MRR, doc_hit, fallback accuracy | K | M1 | P1 | M | done |
| CF-32 | LLM-judge: correctness, faithfulness, citation precision | K | M1 | P1 | M | done |
| CF-33 | Báo cáo eval so sánh 2 lần chạy (markdown) | K | M1 | P2 | S | done |
| CF-34 | Trace từng bước chat run + UI xem trace | K P W | M1 | P1 | M | done |
| CF-35 | Hiệu chỉnh ngưỡng điểm theo model embedding/reranker — công cụ `evals sweep` đã có, còn chạy với model thật | K | M2 | P1 | S | doing |
| CF-36 | Per-intent routing + query decomposition | K | M3 | P2 | L | todo |
| CF-37 | Prompt template version + A/B | P K | M3 | P3 | M | done |
| CF-38 | Semantic cache câu trả lời | K | M4 | P3 | M | todo |
| CF-39 | Agentic retrieval | K | M5 | P3 | L | todo |

## Epic E — Bảo mật
| Mã | Task | Repo | M | P | E | Status |
|---|---|---|---|---|---|---|
| CF-40 | Rate limit Redis cho /auth (login/register theo IP), /chat (theo user) | P W | M1 | P1 | S | done |
| CF-41 | Quét prompt injection lúc ingest (heuristic có trọng số EN+VI), loại chunk `blocked`; badge ở xem trước chunk | K P W | M2 | P2 | M | done |
| CF-42 | Xoay khoá mã hoá: keyring (`v2:<kid>:…`, AAD), `PLATFORM_ENCRYPTION_PREVIOUS_KEYS`, tự mã hoá lại khi khởi động (CAS) | P I | M2 | P2 | M | done |
| CF-43 | SSO OIDC | P W | M4 | P2 | L | todo |
| CF-44 | JWT RS256 + JWKS — `JwtKeys` (kid = thumbprint, nhận PKCS#8/PKCS#1), `GET /api/v1/auth/jwks`, xoay khoá qua `JWT_PREVIOUS_PUBLIC_KEYS`, prod bắt buộc khoá; mTLS tách sang CF-64 | P I | M4 | P2 | M | done |
| CF-64 | mTLS nội bộ platform-api ↔ knowledge-engine (CA nội bộ, chứng chỉ ngắn hạn) thay/kèm `X-Service-Token` | P K I | M4 | P3 | M | todo |
| CF-45 | Audit log — module `audit` (V11 `audit_events`, ghi cùng transaction, không secret), `GET /audit-events` + trang "Nhật ký hoạt động", giữ hạn 365 ngày; `AuditLogIntegrationTest` (gồm kiểm tra mọi endpoint ghi được xếp loại) | P W | M4 | P2 | M | done |
| CF-46 | Test cô lập workspace tự động cho mọi endpoint — `WorkspaceIsolationIntegrationTest` tự phát hiện endpoint qua handler mapping | P | M1 | P1 | M | done |

## Epic F — Vận hành
| Mã | Task | Repo | M | P | E | Status |
|---|---|---|---|---|---|---|
| CF-50 | OpenTelemetry + log JSON có trace_id — đã kiểm chứng với Jaeger (`compose.observability.yaml`) | P K | M1 | P2 | M | done |
| CF-51 | CI GitHub Actions cho 3 service + build/push image + E2E compose — `.github/workflows/` ở gốc (ADR-0009); lần đầu xanh 2026-12-20 (PR #1), image `sha-aece84f` của 3 service đã lên GHCR | P K W I | M1 | P1 | M | done |
| CF-52 | Renovate (một `renovate.json` ở gốc monorepo, ADR-0009; cần cài Renovate GitHub App) | P K W I | M1 | P3 | S | done |
| CF-53 | Helm chart / Kubernetes | I | M5 | P3 | L | todo |
| CF-54 | Backup/restore Postgres + tệp + Qdrant (`scripts/backup.sh`, `restore.sh`) — đã diễn tập khôi phục 2026-12-05 | I | M1 | P1 | S | done |
| CF-55 | Caddy production (TLS tự động, header bảo mật) — đã chạy thử với `localhost` (CA nội bộ, HSTS/CSP/HTTP3, IP thật qua 2 tầng proxy); còn chờ cấp chứng chỉ ACME với domain thật | I W | M1 | P2 | S | doing |
| CF-63 | Cột JSON `TEXT` → `JSONB` ở DB platform: `messages.sources_json`/`citations_json` (V7); trace + header mã hoá giữ TEXT | P | M2 | P3 | S | done |

## Epic G — Kênh tích hợp
| Mã | Task | Repo | M | P | E | Status |
|---|---|---|---|---|---|---|
| CF-60 | Public API key — module `apikey` (V12 `api_keys`, SHA-256, một khoá = một trợ lý), `/api/public/v1/{assistant,chat}` (SSE, chain bảo mật riêng, không CORS), trang "API & tích hợp"; `ApiKeyIntegrationTest` | P W | M4 | P2 | M | done |
| CF-61 | `chat-widget` nhúng web (thư mục mới) | new | M4 | P2 | L | done |
| CF-62 | `channel-gateway`: Zalo OA, Messenger, Telegram (repo mới) | new | M5 | P3 | L | todo |
