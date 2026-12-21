# CF-61 — Widget chat nhúng web (`chat-widget`)

FR-46 (phần widget) · M4 · P2 · size L · thư mục: `chat-widget` (mới), `platform-api`, `studio-web`, `chatbot-infra`,
`chatbot-docs`. Nền: khoá API + `/api/public/v1` (CF-60).

## Bối cảnh

Khoá API của CF-60 là **bí mật**, chỉ gọi từ máy chủ. Muốn đặt trợ lý lên website (trang hỗ trợ, intranet) thì cần một
thứ nhúng được bằng một thẻ `<script>`, chạy trong trình duyệt của khách, không lộ bí mật và không để website khác
"mượn" trợ lý (và hạn mức token) của mình.

## Thiết kế

### Khái niệm

- **Widget** (module mới `widget`): gắn với một trợ lý, có **khoá công khai** `tcbw_<24 ký tự [a-z0-9]>` (không bí
  mật — nằm trong HTML của website) và danh sách **origin được phép** (`https://host[:port]`, tối đa 20; http chỉ nên
  dùng cho nội bộ). Giao diện: tiêu đề, lời chào, màu chủ đạo.
- **Khách** (visitor): mỗi trình duyệt tạo một phiên ẩn danh qua widget ⇒ **token khách** `tcbv_<43 base64url>` (256 bit;
  DB chỉ giữ SHA-256). Hội thoại thuộc về khách: khách khác (hay người đoán được `conversationId`) không đọc / hỏi tiếp
  được.
- Origin là hàng rào **của trình duyệt**: trang ở origin lạ không đọc được phản hồi (CORS) và bị từ chối 403. Công cụ
  ngoài trình duyệt vẫn giả được header `Origin` — giống mọi widget công khai; rủi ro đó chặn bằng rate limit theo khách,
  theo widget, theo IP và hạn mức token workspace (CF-16). Ghi rõ trong docs/UI.

### Dữ liệu (Flyway `V14__chat_widgets.sql`)

| Bảng/cột | |
|---|---|
| `chat_widgets` | id, workspace_id + assistant_id (FK CASCADE), name (1–100), public_key (UNIQUE), allowed_origins `TEXT[]`, title, welcome_message, color (`#rrggbb`), created_by (không FK), created_at, updated_at, disabled_at |
| `widget_visitors` | id, widget_id (FK CASCADE), workspace_id, token_hash (UNIQUE), created_at, last_seen_at (ghi tối đa mỗi phút) |
| `conversations.widget_id`, `conversations.widget_visitor_id` | FK CASCADE; `ck_conversations_owner` thành `num_nonnulls(user_id, api_key_id, widget_id) = 1`, và `widget_id`/`widget_visitor_id` cùng NULL hoặc cùng có |

Tắt widget = `disabled_at` (không đảo ngược; giữ hội thoại cho usage/nhật ký). Xoá trợ lý ⇒ widget và hội thoại bị xoá.
Hội thoại widget không hiện cho thành viên; usage theo "người dùng" hiện `Widget · <tên>`.

### API công khai — `/api/public/v1/widgets/{publicKey}/…` (chain bảo mật riêng, CORS theo widget)

- Mọi request phải có `Origin` thuộc `allowed_origins` (thiếu / lạ ⇒ 403 `origin_not_allowed`). Khoá lạ hoặc widget đã
  tắt ⇒ 404 `widget_not_found`. Preflight `OPTIONS` trả CORS theo danh sách của chính widget trong đường dẫn.
- `GET /config` → `{title, welcomeMessage, color, assistantName}`.
- `POST /sessions` → 201 `{visitorToken}`. Rate limit theo IP (ngưỡng đăng nhập) — chống tạo phiên hàng loạt.
- `POST /chat` (`Authorization: Bearer tcbv_…`) `{message (1–4000), conversationId?}` → `text/event-stream`, cùng event
  với `/api/v1/chat/stream`. Token sai / thuộc widget khác ⇒ 401 `invalid_visitor_token`. Rate limit theo khách (ngưỡng
  chat) **và** theo widget (gấp 20 lần ngưỡng chat); hạn mức token workspace như chat thường.
- `GET /conversations/{id}/messages` (Bearer khách) → `[{id, role, content, status, createdAt}]` để khôi phục khung chat
  khi tải lại trang. Hội thoại của khách khác ⇒ 404.

### API quản trị — `/api/v1/widgets` (OWNER/ADMIN)

- `GET` → `[Widget]`; `Widget = {id, name, assistantId, assistantName, publicKey, allowedOrigins, title, welcomeMessage,
  color, createdAt, createdBy: email|null, disabledAt}`.
- `POST` `{name, assistantId, allowedOrigins, title?, welcomeMessage?, color?}` → 201 `Widget` · tối đa 20 widget đang
  hoạt động / workspace (400 `widget_limit_reached`) · origin sai dạng ⇒ 400 `invalid_origin`.
- `PUT /{id}` cùng body → `Widget` (đổi origin có hiệu lực ngay) · widget đã tắt ⇒ 409 `widget_disabled`.
- `DELETE /{id}` → 204 tắt (idempotent).
- Nhật ký (CF-45, loại mới `widget`): `widget.created`, `widget.updated` (tên trường đổi), `widget.disabled`.

### `chat-widget` (thư mục mới)

- TypeScript thuần + Vite (library mode, IIFE) ⇒ một tệp `widget.js` (~ vài chục KB), không framework.
- Nhúng: `<script src="https://<studio>/widget/widget.js" data-widget-key="tcbw_…" async></script>`. API base lấy từ
  origin của chính thẻ script.
- Shadow DOM (không đụng CSS của trang chủ): nút tròn góc phải dưới ⇒ khung chat (tiêu đề, lời chào, tin nhắn, ô nhập).
  Stream token, thay bằng `done.answer`, hiện tên tài liệu được trích dẫn. Markdown tối giản dựng bằng DOM API
  (`textContent`) — **không** `innerHTML` từ câu trả lời.
- `localStorage` (theo khoá widget): token khách + hội thoại hiện tại ⇒ tải lại trang vẫn thấy hội thoại. 401 ⇒ tạo phiên
  mới một lần. Nút "Hội thoại mới".
- Phục vụ bằng container `chat-widget` (Caddy tĩnh); Caddy của studio-web chuyển `/widget/*` tới đó.

### `studio-web`

Trang "API & tích hợp" thêm mục **Widget nhúng**: danh sách (tên, trợ lý, origin, trạng thái), tạo / sửa (tên, trợ lý,
origin mỗi dòng một cái, tiêu đề, lời chào, màu), đoạn mã nhúng + nút sao chép, tắt (xác nhận).

## Tiêu chí chấp nhận

- [x] Trang ở origin được phép nhúng một thẻ script là chat được (stream), tải lại trang vẫn thấy hội thoại.
- [x] Origin lạ / thiếu ⇒ 403 và trình duyệt không đọc được phản hồi; widget tắt / khoá lạ ⇒ 404; khách không đọc / hỏi
   tiếp hội thoại của khách khác; token khách không dùng được ở `/api/v1` hay `/api/public/v1/chat`.
- [x] Rate limit theo khách, theo widget, tạo phiên theo IP; hạn mức token workspace áp dụng; usage hiện `Widget · <tên>`.
- [x] Quản trị widget: OWNER/ADMIN, cô lập workspace, nhật ký; UI tiếng Việt có loading/empty/error.
- [x] Câu trả lời chứa HTML/script không được thực thi trong widget.

## Kế hoạch test

- `WidgetIntegrationTest` (engine mock): vòng đời widget, origin/CORS (preflight + request), phiên khách, chat + hỏi
  tiếp + đọc lại tin nhắn, cô lập khách/widget/workspace, 401/403/404, rate limit, usage, nhật ký. Các bộ quét endpoint
  (`WorkspaceIsolationIntegrationTest`, `RoleAccessIntegrationTest`, `AuditLogIntegrationTest`) phủ endpoint quản trị.
- `chat-widget`: vitest (parser SSE, markdown an toàn, lưu trữ, gắn widget vào Shadow DOM với fetch giả).
- Chạy thật: trang HTML ở origin khác (`http://localhost:8089`) nhúng widget qua stack compose; origin không được phép bị
  chặn.

## Kết quả

- platform-api: module `widget` (V14), `WidgetOriginFilter` (origin + CORS trước Spring Security), chain `@Order(0)`;
  `./mvnw spotless:check verify` — 126 test, 0 lỗi (`WidgetIntegrationTest` + các bộ quét endpoint).
- `chat-widget`: `widget.js` 16,9 kB (gzip 6,3 kB); vitest 15 test; typecheck/lint/build sạch.
- studio-web: mục "Widget nhúng website" trên trang API & tích hợp, nhãn nhật ký; 88 test; typecheck/lint/build sạch.
- Hạ tầng: service `chat-widget` (profile `app`), Caddy studio-web chuyển `/widget/*`; CI `ci-chat-widget.yml`;
  smoke test thêm bước widget (widget.js, origin lạ 403, chat khách).
- Chạy thật (stack compose): tạo widget ở Studio, trang `http://localhost:8089` nhúng một thẻ script chat được (stream,
  trích dẫn), tải lại vẫn thấy hội thoại; cùng trang ở `http://localhost:8090` bị trình duyệt chặn CORS, widget không
  hiện; DB chỉ giữ hash token khách, hội thoại có `user_id` NULL.
