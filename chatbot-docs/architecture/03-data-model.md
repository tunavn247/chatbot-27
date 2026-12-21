# 03 — Mô hình dữ liệu

Quy ước chung: PK `UUID` (UUIDv7 sinh ở app — sắp xếp theo thời gian), `TIMESTAMPTZ`, trạng thái là
`TEXT` + `CHECK` (không dùng PG enum để dễ migrate). Mọi bảng nghiệp vụ có
`workspace_id` và index bắt đầu bằng `workspace_id`.

> **Cột JSON:** DB `platform` đọc/ghi JSON bằng `JsonMapper` trong service; entity giữ chuỗi JSON (tránh rủi ro tích hợp
> Hibernate 7 ↔ Jackson 3). CF-63 (V7): `messages.sources_json`/`citations_json` là **`JSONB`** (CHECK là mảng) — entity
> khai báo `columnDefinition = "jsonb"` + `@ColumnTransformer(write = "?::jsonb")`, truy vấn được bên trong (vd.
> `sources_json @> '[{"documentName": …}]'`). Giữ `TEXT`: `messages.trace_json` (blob gỡ lỗi, JSONB sẽ sắp lại khoá) và
> `provider_connections.extra_headers_json` (ciphertext). Rollback app về bản trước V7 cần đổi ngược:
> `ALTER TABLE messages ALTER COLUMN sources_json TYPE text, ALTER COLUMN citations_json TYPE text` (bỏ 2 CHECK, đặt lại
> DEFAULT `'[]'`). DB `knowledge` dùng `JSONB` (SQLAlchemy).

## DB `platform` (sở hữu: platform-api, migrate bằng Flyway)

```mermaid
erDiagram
  users ||--o{ workspace_members : ""
  workspaces ||--o{ workspace_members : ""
  users ||--o{ refresh_tokens : ""
  users ||--o{ password_reset_tokens : ""
  workspaces ||--o{ workspace_invitations : ""
  workspaces ||--o{ provider_connections : ""
  workspaces ||--o{ knowledge_bases : ""
  knowledge_bases ||--o{ documents : ""
  provider_connections ||--o{ knowledge_bases : "embedding"
  workspaces ||--o{ assistants : ""
  provider_connections ||--o{ assistants : "chat / rerank"
  assistants ||--o{ assistant_knowledge_bases : ""
  knowledge_bases ||--o{ assistant_knowledge_bases : ""
  assistants ||--o{ conversations : ""
  users ||--o{ conversations : ""
  assistants ||--o{ api_keys : ""
  assistants ||--o{ assistant_prompt_versions : ""
  assistant_prompt_versions ||--o{ conversations : "A/B"
  api_keys ||--o{ conversations : ""
  assistants ||--o{ chat_widgets : ""
  chat_widgets ||--o{ widget_visitors : ""
  widget_visitors ||--o{ conversations : ""
  conversations ||--o{ messages : ""
  messages ||--o| message_feedback : ""
  workspaces ||--o{ model_prices : ""
  workspaces ||--o{ usage_counters : ""
  workspaces ||--o| token_quotas : ""
  workspaces ||--o{ audit_events : ""
```

| Bảng | Cột chính |
|---|---|
| `users` | id, email (unique, lower), password_hash, display_name, created_at |
| `workspaces` | id, name, created_at |
| `workspace_members` | workspace_id, user_id, role (`OWNER/ADMIN/MEMBER`) |
| `refresh_tokens` | id, user_id, **workspace_id** (CF-01, workspace của phiên; NULL = mặc định), token_hash (SHA-256), family_id, expires_at, revoked_at — dùng lại token đã xoay ⇒ thu hồi cả family (trừ cửa sổ `refresh-reuse-grace` 10s cho nhiều tab) |
| `password_reset_tokens` | CF-03: id, user_id, token_hash (SHA-256), expires_at (30 phút), used_at (đã dùng hoặc bị thay bởi token mới / đổi mật khẩu), created_at |
| `workspace_invitations` | CF-01: id, workspace_id, email, role (`ADMIN/MEMBER`), token_hash (SHA-256, token thô chỉ có trong link), invited_by, expires_at (7 ngày), accepted_at/by, revoked_at — unique một lời mời đang mở cho mỗi (workspace, lower(email)) |
| `provider_connections` | id, workspace_id, name, preset, type (`OPENAI_COMPATIBLE/ANTHROPIC/MOCK`), base_url, api_key_encrypted, api_key_hint, default_chat_model, default_embedding_model, extra_headers_json (TEXT — **mã hoá** AES-GCM khi khác `{}`, vì header có thể chứa secret) |
| `knowledge_bases` | id, workspace_id, name, description, embedding_connection_id, embedding_model, embedding_dimensions, chunk_size, chunk_overlap · CF-23 (V6) đổi embedding: pending_embedding_connection_id (FK RESTRICT), pending_embedding_model, pending_embedding_dimensions (đích), reembed_id (mã lần chạy — callback lệch mã ⇒ 409), reembed_status (`RUNNING`/`FAILED`, NULL = không chờ), reembed_done/reembed_total (số tài liệu), reembed_error, reembed_started_at, reembed_updated_at · CHECK: pending_* + reembed_id cùng NULL hoặc cùng có |
| `documents` | id, workspace_id, knowledge_base_id, filename, content_type, size_bytes, sha256, storage_key, status, chunk_count, error, ingested_at · unique (knowledge_base_id, sha256) · CF-24 (V9): doc_type (1–50 ký tự, giữ cách viết), tags (`TEXT[]`, ≤ 20, đã chuẩn hoá lowercase), effective_from/effective_to (`DATE`, CHECK from ≤ to), metadata_version (tăng mỗi lần sửa) |
| `assistants` | id, workspace_id, name, description, system_prompt, chat_connection_id, chat_model, temperature, max_tokens, reasoning_effort, answer_mode, fallback_message, top_k, score_threshold, neighbor_window, rerank_connection_id, rerank_model, backup_connection_id + backup_chat_model (CF-13, V5: provider dự phòng — cùng null hoặc cùng có, FK `ON DELETE RESTRICT`) · CF-24 (V9) bộ lọc tài liệu: filter_tags, filter_doc_types (`TEXT[]`, ≤ 20, any-of), filter_effective_only (rỗng + FALSE = không lọc) |
| `conversations` | id, workspace_id, assistant_id, user_id (NULL khi qua khoá API), api_key_id (CF-60), title, updated_at · CHECK đúng một chủ |
| `messages` | id, conversation_id, workspace_id, role, content, status (`COMPLETED/FALLBACK/FAILED/CANCELLED`), sources_json, citations_json (JSONB — CF-63, V7), model, input_tokens, output_tokens, latency_ms, run_id, trace_json (CF-34, V2) |
| `message_feedback` | message_id, workspace_id, user_id, rating (`UP/DOWN`), comment |
| `model_prices` | CF-15 (V8, module `usage`): id, workspace_id, model (1–200 ký tự, khớp đúng `messages.model`), input_per_mtok + output_per_mtok (`NUMERIC(13,6)` ≥ 0 — giá / 1 triệu token, quản trị viên tự nhập, **không** hard-code giá nhà cung cấp), currency (`[A-Z]{3}`, mặc định `USD`), created_at, updated_at · unique (workspace_id, model) |

CF-15 (V8): index một phần `ix_messages_ws_created ON messages (workspace_id, created_at) WHERE role = 'ASSISTANT'` cho
dashboard usage (tổng hợp theo workspace + khoảng thời gian). Usage đọc thẳng từ `messages` ⇒ xoá hội thoại là mất usage
của nó; token tiêu đề (CF-18) và embedding chưa được ghi.

CF-16 (V10, module `usage`):

| Bảng | Cột chính |
|---|---|
| `usage_counters` | workspace_id (FK CASCADE), period (`DATE`, ngày 1 của tháng **UTC**), assistant_messages, input_tokens, output_tokens (`BIGINT ≥ 0`), updated_at · PK (workspace_id, period). Cộng bằng upsert trong **cùng transaction** lưu câu trả lời (event `AssistantReplySaved`, listener đồng bộ) ⇒ không giảm khi xoá hội thoại. V10 backfill từ `messages` hiện có |
| `token_quotas` | workspace_id (PK, FK CASCADE), monthly_token_limit (`BIGINT` 1 – 10¹²), updated_at · không có hàng = không giới hạn |

Follow-up: sổ cái `usage_events` chi tiết từng lần gọi (tiêu đề CF-18, embedding, rerank, tách theo provider).

CF-45 (V11, module `audit`): `audit_events` — id (UUIDv7, cũng là con trỏ phân trang), workspace_id (FK CASCADE),
actor_user_id (NULL = hệ thống; **không** FK — người bị xoá vẫn giữ dấu vết), actor_email + target_label (ảnh chụp lúc
ghi), action (`^[a-z_]+\.[a-z_]+$`), target_type, target_id, details `JSONB`, ip `INET`, created_at · index
(workspace_id, id DESC), (workspace_id, action, id DESC), (created_at) cho job giữ hạn. Ghi bằng JDBC trong cùng
transaction với thay đổi (`AuditLog.record`, `MANDATORY`, flush JPA trước). Chỉ thêm; job hằng ngày xoá bản ghi cũ hơn
`AUDIT_RETENTION` (mặc định 365 ngày).

CF-60 (V12, module `apikey`): `api_keys` — id, workspace_id + assistant_id (FK CASCADE: xoá trợ lý ⇒ xoá khoá và hội
thoại của khoá), name (1–100), prefix (12 ký tự `[a-z0-9]`, UNIQUE — tra cứu + hiển thị), secret_hash (SHA-256 hex của
cả khoá; **không lưu bí mật**), created_by (không FK), created_at, last_used_at (ghi tối đa mỗi phút), revoked_at.
`conversations.api_key_id` (FK CASCADE) + `user_id` bỏ NOT NULL + `ck_conversations_owner`: `num_nonnulls(user_id,
api_key_id) = 1`. Usage theo "người dùng" nhóm hội thoại của khoá thành `api-key:<id>`.

CF-37 (V13, module `assistant`): `assistant_prompt_versions` — id, workspace_id + assistant_id (FK CASCADE), version (1,
2, … theo trợ lý, UNIQUE với assistant_id), system_prompt (bất biến), created_by (không FK), created_at. `assistants`
thêm `prompt_version_id` (phiên bản đang dùng; `system_prompt` là bản sao của nó), `experiment_version_id` +
`experiment_percent` (1–99, cùng NULL hoặc cùng có — `ck_assistants_experiment`). `conversations.prompt_version_id` gắn
lúc tạo hội thoại (A/B: giữ suốt hội thoại) và `messages.prompt_version_id` ghi phiên bản đã sinh câu trả lời (FK `ON
DELETE SET NULL`; index một phần cho thống kê). Migration backfill phiên bản 1 = prompt hiện tại cho mọi trợ lý.

CF-61 (V14, module `widget`): `chat_widgets` — id, workspace_id + assistant_id (FK CASCADE), name (1–100), public_key
(`tcbw_[a-z0-9]{24}`, UNIQUE), allowed_origins `TEXT[]` (1–20 origin đã chuẩn hoá), title (≤ 100), welcome_message
(≤ 500), color (`#[0-9a-f]{6}`), created_by (không FK), created_at, updated_at, disabled_at. `widget_visitors` — id,
widget_id (FK CASCADE), token_hash (SHA-256 hex, UNIQUE; **không lưu token**), created_at, last_seen_at (ghi tối đa mỗi
phút). `conversations` thêm `widget_id` + `widget_visitor_id` (FK CASCADE, cùng NULL hoặc cùng có —
`ck_conversations_widget`); `ck_conversations_owner` thành `num_nonnulls(user_id, api_key_id, widget_visitor_id) = 1`.
Usage theo "người dùng" nhóm hội thoại của widget thành `widget:<id>`.

## DB `knowledge` (sở hữu: knowledge-engine, migrate bằng Alembic)

| Bảng | Cột chính |
|---|---|
| `indexed_documents` | document_id (PK), workspace_id, knowledge_base_id, collection_name (CF-23: dời sang collection đích sau hoán đổi; job dọn đồng bộ lại theo không gian hiện tại), checksum, chunk_count, updated_at · CF-24 (Alembic 0003) bản sao metadata để lọc: doc_type (khoá lowercase), tags (`TEXT[]`), effective_from, effective_to, metadata_version — cũng chép vào payload Qdrant mỗi point (`doc_type`, `tags`, `effective_from`/`effective_to` dạng số `YYYYMMDD`) |
| `chunks` | id (= Qdrant point id), document_id, workspace_id, knowledge_base_id, ordinal, content, context_header, heading_path, page, token_count, overlap_chars, injection_status (`clean`/`injection_risk`/`blocked`/`unscanned`, CF-41), metadata (JSONB; `injection: {score, rules}` khi có luật khớp) · index (document_id, ordinal) |

## Qdrant

- Collection theo **không gian embedding**: `chunks__{model_slug}__{dims}` (ví dụ `chunks__text_embedding_3_small__1536`).
- Vector có tên: `dense` (cosine, kích thước = dims) và `sparse` (modifier `idf` → Qdrant tự tính IDF).
- Payload: `workspace_id`, `knowledge_base_id` (index keyword, `is_tenant`), `document_id`, `ordinal`.
- Chunk `injection_status = blocked` (CF-41) **không có point** trong Qdrant; rebuild (CF-27) phải bỏ qua chúng.
- Đổi embedding của kho (CF-23): point được ghi vào collection của không gian mới (cùng point id = chunk id) trong khi
  kho vẫn đọc collection cũ; sau hoán đổi, point của kho ở collection cũ bị xoá theo filter `workspace_id` +
  `knowledge_base_id` (các kho khác dùng chung collection không bị ảnh hưởng).
- **Rebuild được** từ bảng `chunks` → Qdrant không chứa dữ liệu duy nhất nào. Không lưu nội dung chunk
  trong payload (tránh lệch dữ liệu), lấy nội dung từ Postgres sau khi tìm.

## Lưu tệp gốc

`platform-api` sở hữu tệp: `STORAGE_TYPE=local` (thư mục volume) ở dev, `s3` (S3/R2/MinIO-compatible) ở prod — M1.
Worker **không** truy cập storage trực tiếp, chỉ tải qua `GET /internal/v1/documents/{id}/content`.
