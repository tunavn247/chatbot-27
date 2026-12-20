# CF-45 — Audit log

M4 · P2 · size M · repo: `platform-api`, `studio-web`, `chatbot-docs`

## Bối cảnh

Workspace có nhiều quản trị viên (CF-01/02) cùng sửa nhà cung cấp, kho tài liệu, trợ lý, thành viên, bảng giá và hạn
mức token. Khi có sự cố ("ai xoá kho này?", "ai đổi API key?", "sao trợ lý trả lời khác hôm qua?") hiện không có dấu
vết nào ngoài log ứng dụng (không theo workspace, không có giao diện, xoay vòng nhanh). Gói Business (03-cost-model)
hứa audit log.

## Thiết kế

### Dữ liệu (module mới `audit`, Flyway `V11__audit_events.sql`)

`audit_events`: `id` (UUIDv7 — tăng theo thời gian, dùng làm con trỏ phân trang), `workspace_id` (FK CASCADE),
`actor_user_id` (NULL = hệ thống), `actor_email` (ảnh chụp lúc ghi — người bị xoá khỏi workspace vẫn hiện đúng),
`action` (`<loại>.<động từ>`, vd. `assistant.updated`), `target_type`, `target_id`, `target_label` (ảnh chụp tên),
`details JSONB` (trường đã đổi, giá trị không nhạy cảm), `ip`, `created_at` · index (`workspace_id`, `id DESC`),
(`workspace_id`, `action`, `id DESC`).

**Chỉ thêm** — không có API sửa/xoá; chỉ job giữ hạn xoá bản ghi cũ hơn `AUDIT_RETENTION_DAYS` (mặc định 365, chạy hằng
ngày).

### Ghi (cùng transaction với thay đổi)

- API public của module: `AuditLog.record(workspaceId, action, target, details)` — `@Transactional(MANDATORY)` ⇒
  có bản ghi ⇔ thay đổi đã commit; gọi ngoài transaction là lỗi lập trình (test bắt).
- Người thao tác + IP lấy từ ngữ cảnh request (JWT `sub` + `email`, `request.getRemoteAddr()` — Caddy ghi đè
  `X-Forwarded-For`). Luồng chưa xác thực (đăng nhập, đăng ký, chấp nhận lời mời) truyền người thao tác tường minh.
- `audit` chỉ phụ thuộc `shared` ⇒ mọi module gọi được mà không tạo vòng.
- **Không bao giờ** ghi secret: API key chỉ ghi `"apiKeyChanged": true`; nội dung tài liệu, câu hỏi, câu trả lời không
  ghi. System prompt chỉ ghi "đã đổi", không ghi nội dung.

### Hành động được ghi

| Loại | Hành động |
|---|---|
| `workspace` | `created` (đăng ký) |
| `auth` | `login`, `workspace_switched` (vào workspace đích), `password_changed` (workspace hiện tại) |
| `member` | `role_changed` (`from`, `to`), `removed` |
| `invitation` | `created` (email, vai trò), `revoked`, `accepted` (người thao tác = người được mời) |
| `provider` | `created`, `updated` (trường đã đổi, `apiKeyChanged`), `deleted` |
| `knowledge_base` | `created`, `updated`, `deleted`, `embedding_changed` (model cũ → mới), `reembed_retried`, `reembed_cancelled`, `reindexed`, `reindexed_all` |
| `document` | `uploaded`, `deleted`, `metadata_updated`, `reindexed` |
| `assistant` | `created`, `updated` (tên trường đã đổi), `deleted` |
| `usage` | `price_set`, `price_deleted`, `quota_set` (`from`, `to`) |

**Không ghi:** hội thoại/tin nhắn/feedback (dữ liệu cá nhân của thành viên, đã có ở bảng riêng), chat, thử kết nối,
refresh/logout, quên/đặt lại mật khẩu (chưa xác thực, không gắn workspace), đăng nhập sai (chưa biết workspace — đã có
rate limit), callback nội bộ của engine.

`AuditCoverageTest` liệt kê mọi endpoint ghi (`POST/PUT/PATCH/DELETE`) qua handler mapping; endpoint mới chưa được xếp
vào "có ghi" hoặc "miễn" ⇒ test đỏ.

### API (OWNER/ADMIN)

`GET /api/v1/audit-events?category=&actorId=&before=&limit=50` → `{items: [AuditEvent], nextCursor: string|null}`.
`category` = phần trước dấu chấm của `action`; `before` = id của bản ghi cuối trang trước; `limit` 1–100.
`AuditEvent = {id, createdAt, actor: {id, email} | null, action, targetType, targetId, targetLabel, details, ip}`.
400 `invalid_category` / `invalid_limit` / `invalid_cursor`.

### UI `studio-web` — trang "Nhật ký hoạt động" (`/audit`, menu quản trị)

Bảng: thời gian (giờ máy), người thao tác, hành động (nhãn tiếng Việt), đối tượng, chi tiết (tóm tắt `details`), IP.
Lọc theo loại + theo thành viên; "Tải thêm" (phân trang con trỏ). Trạng thái loading/empty/error.

## Tiêu chí chấp nhận

Đối chiếu 2026-12-20: `./mvnw verify` (114 test, mới: `AuditLogIntegrationTest` ×3), web 75 test, chạy thử trên stack
compose (migration V11, đổi hạn mức qua UI ⇒ bản ghi `usage.quota_set` hiện ở trang Nhật ký hoạt động).

- [x] Mỗi hành động trong bảng trên tạo đúng một bản ghi với người thao tác, đối tượng, IP; thao tác lỗi/rollback không để
  lại bản ghi.
- [x] Không bản ghi nào chứa API key, nội dung tài liệu, câu hỏi, câu trả lời hay system prompt.
- [x] Chỉ OWNER/ADMIN đọc được; cô lập workspace; không có endpoint sửa/xoá nhật ký.
- [x] Phân trang con trỏ ổn định khi có bản ghi mới chen vào; lọc theo loại và người thao tác.
- [x] Endpoint ghi mới chưa phân loại ⇒ test đỏ.
- [x] Bản ghi quá hạn giữ bị xoá bởi job.
- [x] UI có loading/empty/error; tiếng Việt.

## Kế hoạch test

- Integration `AuditLogIntegrationTest`: chuỗi thao tác quản trị → đúng danh sách `action` theo thứ tự; người thao tác
  và IP (`X-Forwarded-For` qua MockMvc `remoteAddr`); không có secret; rollback (vd. tạo trợ lý với kết nối không tồn
  tại) không ghi; MEMBER 403; phân trang + lọc; job giữ hạn.
- `AuditCoverageTest` (mọi endpoint ghi được phân loại).
- `WorkspaceIsolationIntegrationTest` / `RoleAccessIntegrationTest` tự quét endpoint mới; `ModularityTests`.
- Web: hàm thuần mô tả hành động/chi tiết (`lib/audit.test.ts`).

## Ngoài kế hoạch

- Sửa lỗi có sẵn: gọi sai method HTTP / sai content-type / thiếu tham số trả 500 — nay 405 / 415 / 400 problem+json.
