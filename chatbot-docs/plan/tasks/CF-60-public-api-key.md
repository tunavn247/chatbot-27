# CF-60 — Public API key cho tích hợp

FR-46 (phần API) · M4 · P2 · size M · repo: `platform-api`, `studio-web`, `chatbot-docs`

## Bối cảnh

Đội dev muốn gọi trợ lý từ hệ thống của mình (backend web, bot nội bộ, n8n…) mà không dùng tài khoản người thật. Cần
khoá API do quản trị viên tạo, **gắn với một trợ lý**, thu hồi được, không bao giờ lưu dạng rõ. Widget nhúng (CF-61)
sẽ dựa trên nền này (khoá công khai theo origin là việc của CF-61).

## Thiết kế

### Khoá

- Định dạng `tcb_<prefix 12 ký tự>_<bí mật 43 ký tự base64url = 256 bit>`. `prefix` (ngẫu nhiên, duy nhất) để tra cứu và
  hiển thị; DB chỉ lưu **SHA-256** của cả chuỗi (khoá đủ entropy ⇒ không cần bcrypt). So khớp hằng thời gian.
- Hiện **một lần** lúc tạo. Mất ⇒ thu hồi và tạo khoá mới.
- Phạm vi: chỉ chat với đúng trợ lý gắn kèm, trong workspace của nó. Không đọc/sửa gì khác.
- Thu hồi = `revoked_at` (giữ hàng để nhật ký và usage còn tên). Xoá trợ lý ⇒ khoá bị xoá theo (cascade).
- `last_used_at` cập nhật tối đa mỗi phút một lần.

### Dữ liệu (module mới `apikey`, Flyway `V12__api_keys.sql`)

| Bảng/cột | |
|---|---|
| `api_keys` | id, workspace_id (FK CASCADE), assistant_id (FK CASCADE), name (1–100), prefix (unique), secret_hash, created_by, created_at, last_used_at, revoked_at |
| `conversations.api_key_id` | mới, FK `api_keys` CASCADE; `user_id` bỏ NOT NULL; CHECK đúng một trong hai khác NULL |

Hội thoại qua API thuộc về khoá (không thuộc người dùng nào) ⇒ không hiện ở danh sách hội thoại của thành viên; vẫn tính
vào usage, hạn mức token (CF-16), dashboard (breakdown theo "người dùng" hiện "API · <tên khoá>").

### API

Quản trị (JWT, OWNER/ADMIN):
- `GET /api/v1/api-keys` → `[ApiKey]`; `ApiKey = {id, name, prefix, assistantId, assistantName, createdAt, lastUsedAt,
  revokedAt, createdBy: email|null}`.
- `POST /api/v1/api-keys` `{name, assistantId}` → 201 `{apiKey: ApiKey, secret}` — `secret` chỉ trả lần này. Tối đa 50
  khoá đang hoạt động / workspace (400 `api_key_limit_reached`).
- `DELETE /api/v1/api-keys/{id}` → 204 thu hồi (idempotent).
- Nhật ký (CF-45): `api_key.created`, `api_key.revoked` (loại mới `api_key`).

Công khai (`Authorization: Bearer tcb_…`, chain bảo mật riêng — không đi qua JWT):
- `GET /api/public/v1/assistant` → `{id, name, description}` của trợ lý gắn với khoá.
- `POST /api/public/v1/chat` `{message (1–8000), conversationId?}` → `text/event-stream`, **cùng định dạng event** với
  `/api/v1/chat/stream` (`done` có `conversationId` để hỏi tiếp). `conversationId` của khoá khác / người dùng ⇒ 404.
- Khoá sai/thu hồi ⇒ 401 `invalid_api_key`. Rate limit chat theo khoá (cùng ngưỡng `/chat`), hạn mức token như chat thường.
- Không CORS: khoá bí mật chỉ dùng phía server (ghi rõ trong docs/UI).

### UI `studio-web` — trang "API & tích hợp" (`/api-keys`)

Danh sách khoá (tên, trợ lý, prefix, tạo bởi/lúc, dùng lần cuối, trạng thái) · tạo khoá (tên + trợ lý) ⇒ hộp hiện khoá
một lần + nút sao chép + ví dụ `curl` · thu hồi (xác nhận).

## Tiêu chí chấp nhận

Đối chiếu 2026-12-20: `./mvnw verify` (116 test, mới: `ApiKeyIntegrationTest` ×2), web 78 test, chạy thử trên stack
compose: tạo khoá ở UI, `curl` chat + hỏi tiếp qua Caddy, hội thoại thuộc khoá, dashboard hiện `API · <tên>`, thu hồi ⇒
401, nhật ký không chứa bí mật.

- [x] Tạo khoá trả bí mật đúng một lần; DB không chứa bí mật dạng rõ; danh sách không lộ bí mật.
- [x] Khoá hợp lệ chat được với đúng trợ lý (SSE, lưu hội thoại, hỏi tiếp bằng `conversationId`); khoá thu hồi / sai /
  thiếu ⇒ 401; khoá không gọi được `/api/v1/**`; JWT không gọi được `/api/public/**`.
- [x] Hội thoại của khoá không lộ cho thành viên, khoá khác hay workspace khác; tính vào hạn mức token và usage.
- [x] Quản trị khoá: OWNER/ADMIN, cô lập workspace, ghi nhật ký; MEMBER 403.
- [x] UI có loading/empty/error, sao chép khoá, ví dụ gọi API; tiếng Việt.

## Kế hoạch test

- Integration `ApiKeyIntegrationTest` (engine mock): vòng đời khoá, chat + hỏi tiếp, 401 các kiểu, phân tách JWT/khoá,
  cô lập hội thoại, hạn mức 429, usage breakdown nhãn khoá, nhật ký.
- `WorkspaceIsolationIntegrationTest` / `RoleAccessIntegrationTest` / `AuditLogIntegrationTest` (phân loại endpoint) tự
  quét endpoint quản trị mới; `ModularityTests`.
- Unit: định dạng/sinh/kiểm tra khoá.
- Web: hàm thuần dựng ví dụ `curl`.
