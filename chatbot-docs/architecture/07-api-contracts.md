# 07 — Hợp đồng API

Quy ước chung:
- JSON **camelCase** trên dây ở mọi service (Python dùng alias camelCase).
- Lỗi: RFC 9457 `application/problem+json` `{type, title, status, detail, code}`.
- `429 rate_limited` (thêm `retryAfterSeconds`, header `Retry-After`, `RateLimit-Limit`, `RateLimit-Remaining`) cho `POST /auth/login|register|change-password|password/*` và `POST /chat/**` — xem 06-security.
- `429 token_quota_exceeded` (CF-16, không có `Retry-After`) cho `POST /chat/stream` khi workspace đã dùng hết hạn mức token tháng — `detail` nêu hạn mức và ngày đặt lại.
- `403 forbidden` khi vai trò không đủ quyền (CF-02): MEMBER chỉ được `GET /me`, `GET /assistants[/{id}]`, `POST /chat/stream`, `/conversations/**`, `/messages/**`; mọi endpoint khác cần OWNER/ADMIN. Tài nguyên của workspace khác vẫn là `404`.
- Lỗi phía client của chính Spring MVC cũng là problem+json (trước CF-45 rơi vào 500): `405 method_not_allowed`, `415 unsupported_media_type`, `400 missing_parameter`.
- ID là UUID dạng chuỗi. Thời gian ISO-8601 UTC.
- OpenAPI sinh tự động: platform-api `/v3/api-docs` (Swagger UI `/swagger-ui.html`), knowledge-engine `/docs`.

## 1. Public API — platform-api `/api/v1` (Bearer JWT, trừ `/auth/*`)

| Method | Path | Mô tả |
|---|---|---|
| POST | `/auth/register` | `{email, password, displayName}` → `AuthResponse` + cookie refresh |
| POST | `/auth/login` | `{email, password}` → `AuthResponse` + cookie refresh |
| GET | `/auth/jwks` | CF-44, công khai: JWKS `{keys: [{kty: RSA, alg: RS256, use: sig, kid, n, e}]}` — khoá đang ký + khoá cũ còn xác minh; `Cache-Control: max-age=300, public`. `accessToken` là JWT RS256 có `kid`, `iss = tuna-platform-api` |
| POST | `/auth/refresh` | cookie → `AuthResponse` (rotation) |
| POST | `/auth/logout` | revoke refresh token, xoá cookie |
| POST | `/auth/change-password` | CF-03 (Bearer) `{currentPassword, newPassword(8–128)}` → `AuthResponse` + cookie mới; mọi phiên khác bị thu hồi · `400 invalid_current_password` / `password_unchanged` |
| POST | `/auth/password/forgot` | CF-03 `{email}` → **202** luôn (không lộ email có tài khoản); gửi link `<APP_PUBLIC_URL>/reset-password#token=…` (30 phút, tối đa 1 email/phút/tài khoản) · `503 mail_not_configured` khi chưa có SMTP |
| POST | `/auth/password/reset` | CF-03 `{token, newPassword(8–128)}` → 204; token dùng một lần; thu hồi mọi phiên · `400 reset_token_invalid` (sai/hết hạn/đã dùng) |
| GET | `/me` | `{user, workspace, role}` |
| GET | `/workspaces` | CF-01 workspace của tôi `[{id, name, role}]` (mọi vai trò) |
| POST | `/auth/switch-workspace` | CF-01 `{workspaceId}` (Bearer + cookie refresh) → `AuthResponse` của workspace đích; không phải thành viên → 404. Refresh sau đó giữ workspace này |
| GET | `/workspace/members` | CF-01 (OWNER/ADMIN) `[{userId, email, displayName, role, joinedAt}]` |
| PUT | `/workspace/members/{userId}` | `{role: ADMIN\|MEMBER}` → 204 · chỉ OWNER; không đổi OWNER/chính mình (`owner_immutable` 403, `cannot_change_self` 400); thu hồi phiên của người đó |
| DELETE | `/workspace/members/{userId}` | 204 · ADMIN xoá MEMBER, OWNER xoá cả ADMIN; thu hồi phiên |
| GET | `/workspace/invitations` | 100 lời mời gần nhất `[{id, email, role, status: PENDING\|ACCEPTED\|REVOKED\|EXPIRED, expiresAt, createdAt}]` (không có token) |
| POST | `/workspace/invitations` | `{email, role}` → 201 `{invitation, inviteUrl, emailSent}` · `inviteUrl` = `<APP_PUBLIC_URL>/invite#token=…` chỉ trả **một lần**; mời ADMIN cần OWNER; đã là thành viên → 409 `already_member`; mời lại cùng email → lời mời cũ REVOKED |
| DELETE | `/workspace/invitations/{id}` | thu hồi → 204 |
| POST | `/invitations/preview` | `{token}` → `{workspaceName, email, role, invitedBy, expiresAt, status}` (mọi vai trò; token trong body, không lên URL) |
| POST | `/invitations/accept` | `{token}` → `{workspaceId, workspaceName, role}` · email tài khoản phải trùng (`invitation_email_mismatch` 403); hết hạn/thu hồi/đã dùng → 410 `invitation_expired\|invitation_revoked\|invitation_used`; bấm lại sau khi đã tham gia → 200 (idempotent) |
| GET | `/provider-catalog` | danh sách preset |
| GET/POST | `/provider-connections` | list / tạo `{name, preset, type, baseUrl, apiKey?, defaultChatModel?, defaultEmbeddingModel?, extraHeaders?}` |
| GET/PUT/DELETE | `/provider-connections/{id}` | PUT: `apiKey` trống → giữ key cũ, `clearApiKey: true` → xoá; `extraHeaders: null` → giữ, `{}` → xoá |
| POST | `/provider-connections/{id}/test` | `{kind: "chat"\|"embedding", model}` → `{ok, latencyMs, message}` |
| GET | `/provider-connections/{id}/models` | `{models: string[]}` |
| GET/POST | `/knowledge-bases` | tạo `{name, description, embeddingConnectionId, embeddingModel, embeddingDimensions, chunkSize?, chunkOverlap?}` |
| GET/PUT/DELETE | `/knowledge-bases/{id}` | PUT chỉ đổi name/description (đổi embedding: `PUT …/embedding`). `KnowledgeBase` có `reembed` (CF-23): `null` hoặc `{status: "RUNNING"\|"FAILED", embeddingConnectionId, embeddingModel, embeddingDimensions, done, total, error, startedAt, updatedAt}` — đích đang chờ, `done/total` = số tài liệu. DELETE khi `RUNNING` → 409 `reembed_in_progress` |
| PUT | `/knowledge-bases/{id}/embedding` | CF-23 (FR-25) `{embeddingConnectionId, embeddingModel, embeddingDimensions(1–16384)}` → `KnowledgeBase`. **200** = chuyển ngay (kho chưa có tài liệu READY, hoặc chỉ đổi kết nối với cùng model + số chiều); **202** = bắt đầu nhúng lại (`reembed.status = RUNNING`), kho **vẫn dùng embedding cũ** (chat không gián đoạn) tới khi engine xong rồi hoán đổi nguyên tử. 400 `embedding_unchanged` / `embedding_not_supported` (Anthropic) / `validation_failed`; 404 kho hoặc kết nối lạ; 409 `reembed_in_progress` (đang RUNNING) / `documents_processing` (còn tài liệu QUEUED/PROCESSING). Đích `FAILED` cũ bị thay thế (point dở dang được dọn) |
| POST | `/knowledge-bases/{id}/embedding/retry` | CF-23 chạy lại lần nhúng lại `FAILED` (cùng đích, làm lại từ đầu) → **202** `KnowledgeBase` · 409 `no_failed_reembed` / `reembed_in_progress` / `documents_processing` |
| DELETE | `/knowledge-bases/{id}/embedding/pending` | CF-23 huỷ đích đang chờ (`RUNNING`/`FAILED`) → 200 `KnowledgeBase` (giữ embedding hiện tại; point dở dang ở collection đích được dọn) · 409 `no_pending_embedding` |
| GET | `/knowledge-bases/{id}/documents` | danh sách tài liệu + trạng thái · CF-24: mỗi `Document` có `docType: string\|null`, `tags: string[]`, `effectiveFrom`, `effectiveTo` (`YYYY-MM-DD`\|null) |
| POST | `/knowledge-bases/{id}/documents` | multipart `file` → `Document` (201) · 409 nếu trùng SHA-256 · CF-24 field tuỳ chọn `docType`, `tags` (lặp lại), `effectiveFrom`, `effectiveTo` (400 `invalid_date` nếu sai định dạng) |
| PUT | `/documents/{id}/metadata` | CF-24 (FR-28) `{docType?, tags?, effectiveFrom?, effectiveTo?}` → `Document` — **ghi đè toàn bộ** (thiếu/null = xoá). Chuẩn hoá: NFC, bỏ ký tự điều khiển, gộp khoảng trắng; tag lowercase, bỏ trùng; loại văn bản giữ cách viết. 400 `invalid_doc_type` (> 50 ký tự) / `invalid_tag` (> 50 ký tự hoặc chứa dấu phẩy) / `too_many_tags` (> 20) / `invalid_effective_range` (from > to); 409 `reembed_in_progress`. Sau commit gửi job `document_metadata` |
| GET | `/knowledge-bases/{id}/document-facets` | CF-24 `{docTypes: string[], tags: string[]}` — giá trị đang dùng trong kho, đã sắp xếp (loại văn bản bỏ trùng không phân biệt hoa thường) |
| DELETE | `/documents/{id}` | xoá tệp + chunk + vector |
| POST | `/documents/{id}/reindex` | đưa lại vào hàng đợi |
| POST | `/knowledge-bases/{id}/reindex` | CF-27 đưa mọi tài liệu READY/FAILED của kho vào hàng đợi → `{queued, skipped}` (skipped = đang QUEUED/PROCESSING) · 409 `reembed_in_progress` khi kho đang nhúng lại (CF-23 — áp dụng cả tải lên, `DELETE /documents/{id}`, `POST /documents/{id}/reindex`) |
| POST | `/knowledge-bases/reindex` | CF-27 như trên cho mọi kho của workspace (dựng lại Qdrant); tài liệu của kho đang nhúng lại tính vào `skipped` |
| GET | `/documents/{id}/chunks?offset=0&limit=50` | CF-28 xem trước chunk (limit ≤ 200) → `{total, blockedCount, chunks: [{ordinal, content, contextHeader, headingPath, page, tokenCount, overlapChars, injectionStatus, injectionRules}]}`; `injectionStatus`: `clean`\|`injection_risk`\|`blocked`\|`unscanned` (CF-41); tài liệu chưa lập chỉ mục → `total: 0` |
| GET/POST | `/assistants` | tạo `AssistantRequest` · CF-24 `documentFilter`: `null` (= không lọc) hoặc `{tags: string[], docTypes: string[], effectiveOnly: boolean}` (≤ 20 phần tử mỗi danh sách, chuẩn hoá như metadata; 400 `invalid_tag` / `too_many_tags` / `invalid_doc_type` / `too_many_doc_types`). PUT ghi đè: thiếu/`null` = bỏ lọc. `Assistant.documentFilter` luôn là object |
| GET/PUT/DELETE | `/assistants/{id}` | CF-37: PUT đổi `systemPrompt` ⇒ phiên bản prompt mới; 409 `experiment_running` khi đang thử nghiệm A/B (trường khác vẫn sửa được) |
| GET | `/assistants/{id}/prompt-versions` | CF-37 `PromptHistory` = `{currentVersionId, experiment: null \| {versionId, version, percent}, versions: [{id, version, systemPrompt, createdAt, createdBy, current}]}` (mới nhất trước) |
| POST | `/assistants/{id}/prompt-versions/{versionId}/restore` | CF-37 dùng lại phiên bản cũ (chỉ đổi con trỏ, không tạo phiên bản) → `PromptHistory` · 409 `experiment_running` · phiên bản của trợ lý khác → 404 |
| PUT | `/assistants/{id}/experiment` | CF-37 `{versionId, percent}` bắt đầu / đổi tỉ lệ A/B: B nhận `percent`% (1–99) hội thoại **mới** → `PromptHistory` · 400 `invalid_percent` / `experiment_same_version` |
| DELETE | `/assistants/{id}/experiment?adopt=false` | CF-37 kết thúc: `adopt=true` ⇒ B thành phiên bản đang dùng, mặc định giữ A → `PromptHistory` · 409 `no_experiment` |
| GET | `/assistants/{id}/prompt-versions/stats` | CF-37 theo mọi phiên bản: `[{versionId, version, current, experiment, replies, thumbsUp, thumbsDown, fallbacks, failures, inputTokens, outputTokens}]` (chỉ câu trả lời từ V13, có ghi phiên bản) |
| GET | `/conversations?assistantId=&q=` | danh sách hội thoại của user hiện tại (tối đa 100, mới hoạt động trước). CF-14 `q` (≤ 200 ký tự, quá → 400 `query_too_long`): khớp tiêu đề **hoặc** nội dung tin nhắn, không phân biệt hoa thường, `%` `_` `\` hiểu theo nghĩa đen; chưa bỏ dấu tiếng Việt |
| PATCH | `/conversations/{id}` | CF-14 đổi tên `{title}` (gộp khoảng trắng, 1–200 ký tự, sai → 400 `invalid_title`) → `Conversation`; không đổi `updatedAt`; tiêu đề LLM (CF-18) không ghi đè tên người dùng đặt; chỉ chủ hội thoại (khác → 404) |
| GET | `/conversations/{id}/messages` | tin nhắn theo thời gian |
| GET | `/conversations/{id}/export?format=markdown\|json&tz=` | CF-14 tải tệp (mặc định `markdown`): `text/markdown; charset=UTF-8` \| `application/json`; `Content-Disposition: attachment; filename="<slug>-<yyyy-MM-dd>.md\|json"` (+ `filename*=UTF-8''…` khi tiêu đề có ký tự ngoài ASCII); `tz` = múi giờ IANA cho thời gian/ngày (mặc định UTC). JSON `{version: 1, exportedAt, conversation: {id, assistantId, assistantName, title, createdAt, updatedAt}, messages: [{id, role, content, status, sources, citations, model, inputTokens, outputTokens, latencyMs, createdAt}]}`; Markdown: tiêu đề, trợ lý, thời gian, từng tin (Người dùng/Trợ lý) + nguồn được trích dẫn. **Không** kèm trace. 400 `unsupported_format` / `invalid_time_zone`; chỉ chủ hội thoại (khác → 404) |
| DELETE | `/conversations/{id}` | |
| POST | `/chat/stream` | `{assistantId, conversationId?, message}` → `text/event-stream` · 429 `token_quota_exceeded` (CF-16) trả problem+json **trước** khi mở stream, không tạo hội thoại/tin nhắn |
| POST | `/messages/{id}/feedback` | `{rating: "UP"\|"DOWN", comment?}` |
| GET | `/messages/{id}/trace` | CF-34 trace từng bước của câu trả lời `{version, steps: [{name, ms, ...}]}` — chỉ chủ hội thoại; 404 nếu không có (tin cũ/bị dừng) |
| GET | `/usage/summary?from=&to=&tz=` | CF-15 (OWNER/ADMIN) tổng usage câu trả lời của workspace → `{from, to, timeZone, assistantMessages, inputTokens, outputTokens, costs: [{currency, amount}], unpricedModels: [model]}` — xem **Usage & chi phí** bên dưới |
| GET | `/usage/daily?from=&to=&tz=` | CF-15 theo ngày (đủ mọi ngày, ngày trống = 0) → `{from, to, timeZone, days: [{date, assistantMessages, inputTokens, outputTokens, costs}]}` |
| GET | `/usage/breakdown?by=model\|assistant\|user&limit=20&from=&to=&tz=` | CF-15 top `limit` (1–100) theo tổng token giảm dần → `{by, from, to, timeZone, items: [{key, label, detail, assistantMessages, inputTokens, outputTokens, costs, unpricedModels}]}` · `key` = tên model (`(không rõ)` khi tin không ghi model) / id trợ lý / id người dùng; `label` = tên; `detail` = email (chỉ `by=user`) · 400 `invalid_breakdown` / `invalid_limit` |
| GET | `/usage/prices` | CF-15 bảng giá của workspace `[{model, inputPerMtok, outputPerMtok, currency, updatedAt}]` (theo tên model) |
| PUT | `/usage/prices` | CF-15 tạo/cập nhật theo `model` `{model(1–200, trim), inputPerMtok, outputPerMtok, currency?}` → `ModelPrice` · giá 0–1 000 000, ≤ 6 chữ số thập phân; `currency` `[A-Z]{3}` (mặc định `USD`); tối đa 500 dòng/workspace (400 `price_limit_reached`) |
| GET | `/usage/quota` | CF-16 (OWNER/ADMIN) hạn mức token tháng hiện tại (UTC) → `TokenQuota {period: "YYYY-MM", periodStart, resetsAt, monthlyTokenLimit: number\|null, assistantMessages, inputTokens, outputTokens, usedTokens, remainingTokens: number\|null, exceeded}` — xem **Hạn mức token** bên dưới |
| PUT | `/usage/quota` | CF-16 `{monthlyTokenLimit: number\|null}` → `TokenQuota` · `null` = bỏ hạn mức; ngoài 1 – 10¹² → 400 `validation_failed` |
| GET | `/api-keys` | CF-60 (OWNER/ADMIN) → `[ApiKey]` — khoá còn hiệu lực trước. `ApiKey = {id, name, prefix, assistantId, assistantName, createdAt, lastUsedAt, revokedAt, createdBy: email\|null}` — **không bao giờ** có bí mật |
| POST | `/api-keys` | CF-60 `{name (1–100), assistantId}` → 201 `{apiKey: ApiKey, secret}` — `secret` (`tcb_<prefix>_<43 ký tự>`) chỉ trả **một lần**. Trợ lý workspace khác → 404; ≥ 50 khoá còn hiệu lực → 400 `api_key_limit_reached` |
| DELETE | `/api-keys/{id}` | CF-60 thu hồi → 204 (idempotent; khoá dùng ngay bị 401) |
| GET | `/widgets` | CF-61 (OWNER/ADMIN) → `[ChatWidget]` — widget đang bật trước. `ChatWidget = {id, name, assistantId, assistantName, publicKey, allowedOrigins[], title\|null, welcomeMessage\|null, color, createdAt, createdBy: email\|null, disabledAt}` |
| POST | `/widgets` | CF-61 `{name (1–100), assistantId, allowedOrigins (1–20 origin `http(s)://host[:port]`, không đường dẫn/wildcard), title? (≤ 100), welcomeMessage? (≤ 500), color? (`#rrggbb`, mặc định `#2563eb`)}` → 201 `ChatWidget`. Origin chuẩn hoá (chữ thường, bỏ cổng mặc định, bỏ trùng). Lỗi 400: `invalid_origin`, `invalid_color`, `invalid_title`, `invalid_welcome_message`, `widget_limit_reached` (≥ 20 widget đang bật); trợ lý workspace khác ⇒ 404 |
| PUT | `/widgets/{id}` | CF-61 cùng body → `ChatWidget` (khoá công khai giữ nguyên). Widget đã tắt ⇒ 409 `widget_disabled` |
| DELETE | `/widgets/{id}` | CF-61 tắt → 204 (idempotent, không bật lại được; widget và hội thoại khách được giữ cho usage/nhật ký) |
| GET | `/audit-events?category=&actorId=&before=&limit=50` | CF-45 (OWNER/ADMIN) nhật ký thao tác quản trị, mới nhất trước → `{items: [AuditEvent], nextCursor: string\|null}` — xem **Nhật ký hoạt động** bên dưới. Không có endpoint sửa/xoá |
| DELETE | `/usage/prices?model=` | CF-15 → 204 · thiếu `model` → 400 `invalid_model`; chưa có giá → 404. Tên model ở query/body, không ở path (model có thể chứa `/`, vd. `openai/gpt-4o-mini`) |

**Usage & chi phí (CF-15, FR-53)** — chỉ OWNER/ADMIN (MEMBER 403). `from`/`to` = ngày `yyyy-MM-dd`, **bao gồm** cả hai
đầu, theo `tz` (id vùng IANA, mặc định `UTC`; offset như `+07:00` bị từ chối). Mặc định `to` = hôm nay theo `tz`,
`from` = `to − 29 ngày`. Ranh giới = 00:00 `from` → 00:00 `to + 1` tại `tz` (đúng ngày đổi giờ). 400
`invalid_time_zone` / `invalid_range` (`from > to`) / `range_too_long` (> 366 ngày) / `malformed_request` (ngày sai
định dạng). Chỉ đếm tin nhắn `ASSISTANT` (mọi `status`; token NULL = 0) của hội thoại còn tồn tại. Chi phí =
`input_tokens / 1 000 000 × inputPerMtok + output_tokens / 1 000 000 × outputPerMtok` theo giá khớp **đúng tên model**,
cộng chính xác rồi làm tròn 6 chữ số (HALF_UP), tách theo `currency` (không quy đổi). Model có token mà chưa có giá
không được tính và nằm trong `unpricedModels`. **Chưa gồm**: token sinh tiêu đề (CF-18), embedding (ingest/nhúng
lại/câu hỏi), rerank. Token viết lại câu hỏi đã nằm trong usage của câu trả lời.

**Hạn mức token (CF-16, FR-15)** — kỳ = tháng dương lịch **UTC** (`resetsAt` = 00:00 UTC ngày 1 tháng sau; giờ VN là
07:00). `usedTokens = inputTokens + outputTokens` lấy từ bộ đếm `usage_counters` (cùng phạm vi đếm với dashboard, nhưng
**không giảm khi xoá hội thoại**). Trước mỗi lượt chat, nếu có hạn mức và `usedTokens ≥ monthlyTokenLimit` ⇒ 429
`token_quota_exceeded` cho mọi vai trò. Hạn mức **mềm**: lượt đang chạy không bị cắt; lượt cuối và các lượt song song có
thể làm vượt một chút. `remainingTokens = max(0, limit − used)`; `exceeded = used ≥ limit`.

**Nhật ký hoạt động (CF-45)** — `AuditEvent = {id, createdAt, actor: {id, email} | null, action, targetType, targetId,
targetLabel, details, ip}`. `action` = `<loại>.<động từ>` (danh sách đầy đủ: `plan/tasks/CF-45-audit-log.md`);
`category` = phần trước dấu chấm (`workspace`, `auth`, `member`, `invitation`, `provider`, `knowledge_base`, `document`,
`assistant`, `api_key`, `usage`); `actor` null = hệ thống; `actor.email`, `targetLabel` là ảnh chụp lúc ghi. Phân trang con trỏ:
`before` = `nextCursor` của trang trước (id UUIDv7, ổn định khi có bản ghi mới). `limit` 1–100. 400 `invalid_category` /
`invalid_limit` / `invalid_cursor`. `details` **không bao giờ** chứa API key, giá trị header, system prompt, nội dung tài
liệu hay hội thoại — chỉ tên trường đã đổi (`changed`), `apiKeyChanged`, vai trò, model, hạn mức, nhãn phân loại.

`AssistantRequest`:
```json
{
  "name": "Trợ lý quy chế",
  "description": "…",
  "systemPrompt": "Bạn là trợ lý…",
  "chatConnectionId": "uuid", "chatModel": "claude-opus-5-5",
  "temperature": null, "maxTokens": 2048, "reasoningEffort": null,
  "answerMode": "STRICT", "fallbackMessage": "Xin lỗi, tài liệu hiện có chưa đề cập…",
  "knowledgeBaseIds": ["uuid"],
  "topK": 6, "scoreThreshold": 0.3, "neighborWindow": 1,
  "rerankConnectionId": null, "rerankModel": null,
  "backupConnectionId": null, "backupChatModel": null
}
```
CF-13 `backupConnectionId` + `backupChatModel`: provider dự phòng (tuỳ chọn). Có kết nối mà thiếu model → 400
`backup_model_required`; trùng hệt kết nối + model chính → 400 `backup_same_as_primary`; kết nối của workspace khác →
404; chỉ có model mà không có kết nối → bỏ qua (lưu null). Kết nối đang làm dự phòng không xoá được (409).

## 1b. API tích hợp — platform-api `/api/public/v1` (khoá API, CF-60)

Xác thực `Authorization: Bearer tcb_…` (khoá tạo ở trang **API & tích hợp**). Chain bảo mật riêng: JWT không dùng được ở
đây, khoá không dùng được ở `/api/v1`. **Không CORS** — khoá là bí mật, chỉ gọi từ máy chủ. Thiếu/sai/đã thu hồi ⇒ 401
`invalid_api_key`. Rate limit chat như `/chat/stream` nhưng đếm theo khoá; hạn mức token (CF-16) áp như chat thường.

| Method | Path | Ghi chú |
|---|---|---|
| GET | `/assistant` | `{id, name, description}` của trợ lý gắn với khoá |
| POST | `/chat` | `{message (1–8000), conversationId?}` → `text/event-stream`, **cùng event** với `/api/v1/chat/stream` (xem SSE chat stream). Hỏi tiếp: gửi `conversationId` từ event `conversation`/`done`. Hội thoại của khoá khác, của người dùng, hay của trợ lý khác ⇒ 404 |

Hội thoại qua khoá thuộc về khoá (`user_id` NULL): không hiện trong `/api/v1/conversations` của ai; dashboard usage theo
"người dùng" hiện `API · <tên khoá>` (detail `Khoá API`).

## 1c. Widget nhúng website — platform-api `/api/public/v1/widgets/{publicKey}` (CF-61)

`publicKey` = `tcbw_<24 ký tự [a-z0-9]>`, **công khai** (nằm trong HTML). Mọi request phải có header `Origin` thuộc
`allowedOrigins` của widget: đúng ⇒ `Access-Control-Allow-Origin: <origin>` + `Vary: Origin` (không
`Allow-Credentials` — widget gọi với `credentials: 'omit'`); thiếu / sai ⇒ 403 `origin_not_allowed` **không** có header
CORS. Khoá lạ hoặc widget đã tắt ⇒ 404 `widget_not_found`. Preflight `OPTIONS` ⇒ 204 (`GET, POST`;
`Authorization, Content-Type`; max-age 600). Chain bảo mật riêng (`@Order(0)`): không JWT, không khoá API, stateless.

| Method | Path | Ghi chú |
|---|---|---|
| GET | `/config` | `{title, welcomeMessage, color, assistantName}` — `title` trống ⇒ tên trợ lý |
| POST | `/sessions` | → 201 `{visitorToken}` (`tcbv_<43 base64url>`, chỉ trả một lần; DB giữ SHA-256). Rate limit theo IP (ngưỡng `auth`) |
| POST | `/chat` | `Authorization: Bearer tcbv_…`, `{message (1–4000), conversationId?}` → `text/event-stream`, **cùng event** với `/api/v1/chat/stream`. Token sai / của widget khác ⇒ 401 `invalid_visitor_token`; hội thoại của khách khác ⇒ 404. Rate limit theo khách (ngưỡng `chat`) và theo widget (`chat` × 20) ⇒ 429 `rate_limited` + `Retry-After` (có CORS để widget đọc được) |
| GET | `/conversations/{id}/messages` | Bearer token khách → `[{id, role, content, status, sources, citations, createdAt}]` — chỉ hội thoại của chính khách |

Hội thoại của khách thuộc về widget (`user_id` NULL, `widget_id` + `widget_visitor_id`): không hiện ở
`/api/v1/conversations`; dashboard usage theo "người dùng" hiện `Widget · <tên>` (detail `Widget nhúng web`). Hạn mức
token workspace (CF-16) áp như chat thường. `widget.js` phục vụ ở `/widget/widget.js` (container `chat-widget`, qua
Caddy của studio-web).

## 2. Internal API — platform-api `/internal/v1` (header `X-Service-Token`)

| Method | Path | Mô tả |
|---|---|---|
| GET | `/documents/{id}/ingestion-spec` | `IngestionSpec` |
| GET | `/documents/{id}/content` | bytes gốc (`application/octet-stream`) |
| POST | `/documents/{id}/ingestion-status` | `{status: "PROCESSING"\|"READY"\|"FAILED", chunkCount?, error?, metadataVersion?}` · CF-24 `metadataVersion` (kèm `READY`) = version metadata của spec engine đã dùng; nhỏ hơn version hiện tại ⇒ platform gửi job `document_metadata` sau commit |
| GET | `/documents/{id}/metadata` | CF-24 `DocumentMetadataSpec` `{documentId, workspaceId, knowledgeBaseId, docType, tags, effectiveFrom, effectiveTo, version}` — bản mới nhất · 404 tài liệu đã xoá |
| | | CF-23: `ingestion-spec` và `ingestion-status` (`PROCESSING`) trả **409 `reembed_in_progress`** khi kho đang nhúng lại — job ingest khi đó chỉ có thể là bản sao trễ; engine ACK và bỏ qua (không báo FAILED) |
| GET | `/knowledge-bases/{id}/embedding` | CF-23 `EmbeddingState` `{knowledgeBaseId, workspaceId, model, dimensions}` — không gian hiện tại, không secret · 404 kho đã xoá |
| GET | `/knowledge-bases/{id}/reembeds/{reembedId}` | CF-23 `ReembedSpec` · 404 kho đã xoá · 409 `reembed_not_running` (đã huỷ/thay thế/kết thúc) |
| POST | `/knowledge-bases/{id}/reembeds/{reembedId}/progress` | `{done, total}` (số tài liệu) → 204 · 404/409 như trên ⇒ engine dừng ngay |
| POST | `/knowledge-bases/{id}/reembeds/{reembedId}/complete` | `{documents, chunks}` → 204: **hoán đổi nguyên tử** (embedding hiện tại := đích, xoá trạng thái chờ) + job `purge_embedding` cho không gian cũ sau commit · 404/409 |
| POST | `/knowledge-bases/{id}/reembeds/{reembedId}/failure` | `{error}` → 204: `FAILED`, kho giữ embedding cũ · 404/409 (engine coi là đã ghi nhận) |

`ReembedSpec` (CF-23):
```json
{
  "reembedId": "uuid", "knowledgeBaseId": "uuid", "workspaceId": "uuid",
  "source": EmbeddingSpec,   // đang phục vụ (collection cũ)
  "target": EmbeddingSpec    // đích
}
```

Job Redis (`ingestion:jobs`, consumer group `knowledge-engine`, gửi **sau commit**; mọi job có thể kèm `traceparent`).
Field `type` phân loại — job không có `type` là ingest (tương thích ngược). Job **không bao giờ** chứa secret: engine
lấy `ProviderSpec` qua HTTP nội bộ.

| `type` | Field | Ý nghĩa |
|---|---|---|
| _(không có)_ / `ingest` | `documentId` | ingest một tài liệu (ADR-0006) |
| `reembed` | `knowledgeBaseId`, `reembedId` | CF-23 nhúng lại toàn bộ chunk của kho sang `target` |
| `document_metadata` | `documentId`, `knowledgeBaseId` | CF-24 đồng bộ metadata vào `indexed_documents` + payload Qdrant: engine giữ khoá kho, đọc `GET …/metadata` mới nhất, bỏ qua nếu tài liệu chưa index hoặc version đã lưu mới hơn |
| `purge_embedding` | `knowledgeBaseId`, `workspaceId`, `model`, `dimensions` | CF-23 xoá point của kho ở collection của không gian (`model`, `dimensions`) — engine hỏi `GET …/embedding` và **chỉ xoá khi đó không phải không gian hiện tại** (kho đã xoá ⇒ xoá) |

`IngestionSpec`:
```json
{
  "documentId": "uuid", "workspaceId": "uuid", "knowledgeBaseId": "uuid",
  "filename": "quy-che.pdf", "contentType": "application/pdf", "sha256": "…",
  "chunkSize": 500, "chunkOverlap": 60,
  "embedding": { "provider": ProviderSpec, "model": "text-embedding-3-small", "dimensions": 1536 },
  "metadata": { "docType": "Quy chế", "tags": ["nhân sự"], "effectiveFrom": "2026-01-01", "effectiveTo": null, "version": 3 }
}
```
`metadata` (CF-24): engine cũ bỏ qua; thiếu ⇒ rỗng, version 0.

`ProviderSpec`: `{ "type": "OPENAI_COMPATIBLE"|"ANTHROPIC"|"MOCK", "baseUrl": "…", "apiKey": "…"|null, "extraHeaders": {} }`

## 3. Internal API — knowledge-engine `/internal/v1` (header `X-Service-Token`)

| Method | Path | Mô tả |
|---|---|---|
| POST | `/chat/stream` | `ChatRequest` → SSE |
| POST | `/providers/test` | `{provider, kind, model, dimensions?}` → `{ok, latencyMs, message}` |
| POST | `/providers/models` | `{provider}` → `{models: string[]}` |
| GET | `/documents/{id}/chunks` | CF-28 `?offset&limit` → `{total, blockedCount, chunks}`; mỗi chunk thêm `injectionStatus`, `injectionRules` (CF-41, tuỳ chọn — platform coi thiếu là `unscanned`/0) (platform kiểm tra workspace trước khi gọi) |
| POST | `/titles` | CF-18 `{llm, question, answer}` → `{title: string \| null}` — platform gọi nền sau lượt COMPLETED đầu tiên của hội thoại mới; chỉ thay tiêu đề nếu vẫn là bản mặc định (cắt từ câu hỏi) |
| DELETE | `/documents/{documentId}` | xoá chunk + vector của tài liệu |
| GET | `/health`, `/ready` (không cần token) | |

`ChatRequest`:
```json
{
  "runId": "uuid", "workspaceId": "uuid",
  "query": "Thời gian thử việc tối đa?",
  "history": [{"role": "user", "content": "…"}, {"role": "assistant", "content": "…"}],
  "assistant": {"name": "…", "systemPrompt": "…", "answerMode": "STRICT", "fallbackMessage": "…"},
  "llm": {"provider": ProviderSpec, "model": "…", "temperature": null, "maxTokens": 2048, "reasoningEffort": null},
  "knowledgeBases": [{"id": "uuid", "embedding": {"provider": ProviderSpec, "model": "…", "dimensions": 1536}}],
  "retrieval": {"topK": 6, "candidateK": 30, "scoreThreshold": 0.3, "neighborWindow": 1,
                "rerank": null, "documentFilter": null},
  "backupLlm": null
}
```
`documentFilter` (CF-24): `null` (không thêm điều kiện nào) hoặc `{"tags": [...], "docTypes": [...], "effectiveOn": "YYYY-MM-DD"|null}`
— `docTypes` là khoá lowercase; `effectiveOn` = ngày hiện tại theo **UTC** khi trợ lý bật `effectiveOnly`. Engine áp
cùng điều kiện cho dense, sparse, nạp chunk và neighbor expansion; trace bước `retrieve` có `documentFilter`.
`rerank`: `null` hoặc `{"provider": ProviderSpec, "model": "rerank-v3.5"}`.
`backupLlm` (CF-13): `null` hoặc cùng dạng `llm` (temperature/maxTokens/reasoningEffort lấy theo trợ lý). Engine chuyển
sang khi provider chính lỗi (`ProviderError`) hoặc chưa trả chunk đầu tiên sau `CHAT_BACKUP_FIRST_CHUNK_TIMEOUT_SECONDS`
(mặc định 20) — **chỉ khi chưa gửi token nào**; tối đa một lần mỗi lượt; lỗi ở bước rewrite cũng chuyển luôn cho cả lượt.
Trace thêm bước `failover {code, fromModel, toModel}`; bước `generate` có `provider`.

## SSE chat stream

Mỗi event: `event: <type>\ndata: <json>\n\n`. Kết thúc bằng event `done` hoặc `error`.
**Client phải bỏ qua event không biết.**

| `event` | `data` | Nguồn |
|---|---|---|
| `conversation` | `{conversationId, userMessageId}` | platform-api (đầu tiên) |
| `run_started` | `{runId}` | engine |
| `rewrite` | `{query}` — câu hỏi độc lập sau khi viết lại | engine (khi có history) |
| `sources` | `{sources: Source[]}` — ngữ cảnh đã đánh số | engine (trước token) |
| `token` | `{delta}` | engine (lặp) |
| `done` | `{status, answer, citations: number[], fallbackReason?, usage: {model, provider, inputTokens, outputTokens}, latencyMs, messageId?, conversationId?}` | engine; platform-api bổ sung `messageId`, `conversationId` và **tách `trace`** (engine gửi kèm `done`/`error`, platform lưu vào `messages.trace_json`, không chuyển xuống trình duyệt) |
| `error` | `{code, message}` | engine hoặc platform-api |

`Source`: `{index, chunkId, documentId, documentName, page, heading, snippet, score}`
`status`: `COMPLETED` · `FALLBACK` (`fallbackReason`: `no_context` · `low_score` · `refusal` · `smalltalk`… ) · `FAILED`.

Thứ tự: `conversation → run_started → rewrite? → sources → token* → done`.

**`done.answer` là bản cuối có thẩm quyền**: client phải thay toàn bộ nội dung đã ghép từ `token` bằng `answer`
(engine có thể chuẩn hoá trích dẫn, cắt phần thừa, hoặc thay bằng câu dự phòng khi model từ chối). platform-api
lưu đúng `answer` này. Client ngắt kết nối giữa chừng ⇒ platform-api đóng stream tới engine và lưu phần đã sinh với
`status = CANCELLED` (không trả về client).
Fallback: `conversation → run_started → rewrite? → sources(rỗng) → token(fallback message) → done(FALLBACK)`.

### Trace chat run (CF-34)
Engine gắn `trace: {version: 1, steps: [...]}` vào `done` và `error`. Mỗi bước `{name, ms, ...chi tiết}`:

| Bước | Chi tiết |
|---|---|
| `intent` | `intent` (`smalltalk`/`question`), `historyTurns` |
| `rewrite` | `skipped`, `changed`, `query`, `inputTokens`, `outputTokens` |
| `retrieve` | `sources`, `fallbackReason`, `topK`, `candidateK`, `candidates`, `topDense`, `topRerank`, `lexicalCoverage`, `threshold`, `reranked`, `embedMs`, `searchMs`, `rerankMs`, `topCandidates[≤10]: {rank, documentId, documentName, ordinal, page, score, dense, selected, preview≤200 ký tự}` |
| `generate` | `kind` (`smalltalk`/`grounded`/`ungrounded`), `model`, `ttftMs`, `finishReason`, `inputTokens`, `outputTokens`, `answerChars` |
| `error` | `code` — `ms` tính từ đầu run |

Trace không chứa system prompt hay API key. Thêm trường mới được (UI hiện khoá lạ nguyên văn); đổi nghĩa trường → tăng `version`.
