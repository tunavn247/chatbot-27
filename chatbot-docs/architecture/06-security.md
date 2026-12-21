# 06 — Bảo mật

## Xác thực người dùng

| Thành phần | M0 (hiện tại) | Mục tiêu |
|---|---|---|
| Mật khẩu | BCrypt (strength 12) | Argon2id (M2) |
| Access token | JWT **RS256** (CF-44), 15 phút, header `kid` = JWK thumbprint, claim `iss`, `sub` (user), `wid` (workspace), `role`; khoá công khai ở `GET /api/v1/auth/jwks` để service khác tự xác minh | mTLS nội bộ (CF-64) |
| Refresh token | Ngẫu nhiên 256-bit, lưu **SHA-256**, cookie `HttpOnly; Secure; SameSite=Strict; Path=/api/v1/auth`, 30 ngày, **rotation** + phát hiện tái sử dụng (revoke cả family) | + giới hạn thiết bị |
| Đổi / quên mật khẩu (CF-03) | Đổi mật khẩu cần mật khẩu hiện tại (sai → `400 invalid_current_password`, không phải 401). Đổi hoặc đặt lại ⇒ thu hồi **mọi** refresh token (mọi thiết bị, mọi workspace) + mọi link đặt lại còn mở, gửi email thông báo nếu có SMTP; thiết bị đang đổi nhận phiên mới. Quên mật khẩu: token 256-bit, lưu SHA-256, hết hạn 30 phút (`PASSWORD_RESET_TTL`), dùng một lần, link `/reset-password#token=…` (fragment). `forgot` luôn `202` dù email có tài khoản hay không; email gửi **nền sau commit** nên độ trễ cũng không lộ; mỗi tài khoản tối đa 1 email/phút. Chưa cấu hình SMTP → `503 mail_not_configured` (không phụ thuộc email) | Giới hạn theo email |
| Lưu token ở web | Access token **chỉ trong bộ nhớ**; reload trang → gọi `/auth/refresh` | — |
| Rate limit | Redis fixed window (Lua nguyên tử, chung mọi instance — CF-40): `POST /auth/login`, `/auth/register`, `/auth/change-password`, `/auth/password/forgot|reset` 30/phút **theo IP** (chung một bucket); `POST /chat/**` 20/phút **theo user**. Vượt → `429` + `Retry-After`. Redis lỗi → cho qua (fail-open). `refresh`/`logout` không giới hạn (token 256-bit; tránh đăng xuất cả văn phòng chung IP NAT). IP lấy từ `X-Forwarded-For` do Caddy ghi đè → platform-api **không** được mở cổng trực tiếp | + giới hạn theo email khi đăng nhập sai, hạn mức token/tháng (CF-16) |

## Phân quyền & cô lập workspace

- Mọi repository method nhận `workspaceId` lấy từ JWT (`CurrentUser`), **không bao giờ** từ request body/path.
- Truy cập tài nguyên của workspace khác → `404` (không lộ tồn tại).
- Engine nhận `workspace_id` + danh sách `knowledge_base_id` từ platform-api và luôn lọc Qdrant/Postgres theo cả hai.
- Vai trò (CF-02), claim `role` trong JWT (lấy từ `workspace_members.role` lúc đăng nhập/refresh):
  | Vai trò | Được phép |
  |---|---|
  | `OWNER`, `ADMIN` | toàn bộ API: nhà cung cấp, kho tài liệu, trợ lý (và thành viên — CF-01) |
  | `MEMBER` | chỉ chat: `GET /me`, `GET /assistants[/{id}]` (chỉ đọc), `POST /chat/stream`, hội thoại/tin nhắn **của chính mình** (gồm đổi tên, tìm kiếm, xuất — CF-14; tệp xuất không kèm trace) |
- Quyền khai báo **tập trung** ở `SecurityConfig` (URL + `hasAnyRole`), **mặc định chỉ quản trị**: endpoint mới không
  vô tình mở cho MEMBER. Thiếu quyền → `403 forbidden` (problem+json). `RoleAccessIntegrationTest` quét mọi endpoint
  để giữ bảng trên đúng; `WorkspaceIsolationIntegrationTest` (CF-46) quét mọi endpoint cho cô lập workspace.
- Đổi vai trò/xoá thành viên (CF-01): thu hồi mọi refresh token của người đó **trong workspace đó** → phải đăng nhập
  lại; access token đang có còn hiệu lực tối đa 15 phút (chấp nhận ở M2). Thao tác quản trị thành viên đọc vai trò của
  người thao tác từ DB, không tin claim JWT.
- Lời mời (CF-01): token 256-bit ngẫu nhiên, lưu SHA-256, hết hạn 7 ngày, dùng một lần, chỉ chấp nhận bởi tài khoản có
  đúng email được mời. Link đặt token ở **fragment** (`/invite#token=…`) và API nhận token trong **body** → token không
  xuất hiện trong access log của Caddy/platform. Email gửi qua SMTP nếu cấu hình; không log link.

## Bí mật nhà cung cấp (API key)

- Mã hoá **AES-256-GCM**, nonce 96-bit ngẫu nhiên mỗi lần, định dạng lưu `v2:<kid>:<base64(nonce|ciphertext|tag)>`
  (CF-42). `kid` = 8 hex đầu của SHA-256(nhãn ‖ khoá) — định danh công khai, không lộ khoá — và được đưa vào AAD nên
  không thể gắn nhãn lại ciphertext. Định dạng cũ `v1:<base64(…)>` (không kid) vẫn đọc được: thử lần lượt mọi khoá,
  thẻ GCM xác định khoá đúng.
- Khoá chủ `PLATFORM_ENCRYPTION_KEY` (32 byte base64) từ env/secret manager, không commit. **Xoay khoá (CF-42):**
  khoá cũ chuyển sang `PLATFORM_ENCRYPTION_PREVIOUS_KEYS` (danh sách, chỉ để giải mã); khi khởi động platform-api mã
  hoá lại mọi API key/header chưa dùng khoá mới (luồng nền, theo lô, compare-and-swap từng cột — không ghi đè giá trị
  người dùng vừa đổi, chạy đồng thời nhiều instance vẫn an toàn) và log khi có thể gỡ khoá cũ. Header bổ sung còn
  dạng rõ từ trước khi mã hoá cũng được mã hoá trong lượt này. Quy trình vận hành:
  [deployment.md › Xoay khoá mã hoá](../operations/deployment.md#xoay-khoá-mã-hoá-cf-42).
- API chỉ trả `apiKeyHint` (`sk-…abcd`). Cập nhật connection không gửi key → giữ key cũ.
- Key giải mã chỉ tồn tại trong bộ nhớ khi dựng `ProviderSpec` gửi engine qua mạng nội bộ; engine không lưu,
  không log. Job ingest trong Redis **chỉ chứa `document_id`** — worker lấy spec qua API nội bộ.

## Khoá API tích hợp (CF-60)

- Khoá `tcb_<prefix>_<256 bit base64url>`, sinh bằng `SecureRandom`; DB chỉ giữ SHA-256 (khoá ngẫu nhiên đủ entropy nên
  không cần bcrypt), so khớp hằng thời gian; bí mật chỉ trả **một lần** lúc tạo, không log, không vào nhật ký.
- Phạm vi hẹp: một khoá = một trợ lý trong một workspace, chỉ `/api/public/v1` (chat + đọc tên trợ lý). Không quản trị,
  không đọc tài liệu, không đọc hội thoại của người dùng.
- Chain Spring Security riêng (`@Order(1)`, `securityMatcher("/api/public/**")`): không JWT, không CORS, stateless. Rate
  limit theo khoá; hạn mức token workspace vẫn áp.
- Thu hồi tức thì (`revoked_at`, kiểm mỗi request). Chỉ OWNER/ADMIN tạo/thu hồi; ghi `api_key.created/revoked`.
- Chưa có: hạn dùng tự hết, giới hạn IP nguồn.

## Widget nhúng website (CF-61)

- Khoá widget `tcbw_…` **công khai** (nằm trong HTML) — không phải bí mật, chỉ định danh widget. Quyền chỉ gồm: đọc cấu
  hình hiển thị, tạo phiên khách, chat với đúng một trợ lý, đọc hội thoại của chính khách.
- Danh sách origin (1–20, `scheme://host[:port]` chuẩn hoá, không wildcard) kiểm trong filter chạy **trước** Spring
  Security: sai / thiếu `Origin` ⇒ 403 không có header CORS, nên trình duyệt ở trang lạ không đọc được gì. Client ngoài
  trình duyệt vẫn giả được `Origin` (giống mọi widget công khai) ⇒ chặn lạm dụng bằng rate limit theo khách, theo
  widget, tạo phiên theo IP, cộng hạn mức token workspace; lộ / bị lạm dụng thì tắt widget (tức thì) và tạo widget mới.
- Token khách `tcbv_…` 256 bit, DB chỉ giữ SHA-256; chỉ dùng được với widget đã cấp nó, không dùng được ở `/api/v1` hay
  `/api/public/v1/chat`. Không cookie (`credentials: 'omit'`, không `Allow-Credentials`) ⇒ không CSRF.
- `widget.js` chạy trong trang của khách hàng: UI trong Shadow DOM, câu trả lời dựng bằng DOM API (`textContent`,
  eslint cấm `innerHTML`), link chỉ `http(s)` với `rel="noopener noreferrer"`. Trang nhúng có CSP thì cần cho phép
  `script-src` và `connect-src` tới origin Studio.
- Quản trị widget: OWNER/ADMIN, cô lập workspace, nhật ký `widget.created/updated/disabled` (chỉ tên trường, origin).

## Khoá ký JWT (CF-44)

- `JWT_PRIVATE_KEY`: RSA ≥ 2048 bit (script sinh 3072), PKCS#8 hoặc PKCS#1, PEM hoặc base64 DER. Không đặt + 
  `JWT_EPHEMERAL_KEY_ALLOWED=true` (dev/CI) ⇒ khoá tạm mỗi lần khởi động (token cũ 401 ⇒ client refresh bằng cookie,
  không bị đăng xuất). `compose.prod.yaml` đặt `false` ⇒ thiếu khoá thì dừng ngay.
- Decoder chỉ nhận RS256 với khoá trong JWKS của chính mình (theo `kid`): HS256, `alg=none`, khoá lạ ⇒ 401. `iss`,
  `exp`, `nbf` do validator kiểm.
- Xoay khoá không gián đoạn: `JWT_PREVIOUS_PUBLIC_KEYS` giữ khoá công khai cũ (xác minh + công bố ở JWKS) cho tới khi
  access token cũ hết hạn (≥ `JWT_ACCESS_TTL`). Quy trình: `operations/deployment.md`.
- Nhiều instance phải dùng **cùng** khoá (không dùng khoá tạm khi scale ngang).

## Service-to-service

- Header `X-Service-Token` so sánh constant-time; `/internal/**` chỉ mở trên mạng `internal` của Compose,
  Caddy không route `/internal`.
- CF-23 (đổi embedding): `PUT/POST/DELETE /knowledge-bases/{id}/embedding[…]` chỉ OWNER/ADMIN. Internal
  `/internal/v1/knowledge-bases/{id}/embedding` và `/reembeds/**` qua `X-Service-Token`; `ReembedSpec` (có
  `ProviderSpec` kèm API key) chỉ đi HTTP nội bộ, job Redis `reembed`/`purge_embedding` chỉ chứa id/model/số chiều.
  Engine lọc `workspace_id` + `knowledge_base_id` khi đọc chunk và xoá point; job purge đối chiếu `workspaceId` với
  platform trước khi xoá. `reembedId` sinh mới mỗi lần chạy — callback của lần đã huỷ/thay thế bị từ chối (409).
- CF-13: API key của provider dự phòng được giải mã và gửi giống provider chính (chỉ trong `ChatRequest.backupLlm`).
- CF-64 (M4): mTLS nội bộ hoặc JWT service ngắn hạn — JWKS (CF-44) đã sẵn để service khác tự xác minh token người dùng.

## Tài liệu & prompt injection

- Upload: whitelist phần mở rộng + MIME, giới hạn kích thước, tên tệp được chuẩn hoá; lưu bằng key ngẫu nhiên
  (không dùng tên gốc làm đường dẫn).
- Nội dung tài liệu là **dữ liệu, không phải chỉ thị**: system prompt nói rõ; ngữ cảnh được bọc trong thẻ
  `<sources>`. Lúc ingest (CF-41) mỗi chunk được quét bằng heuristic tất định (luật regex có trọng số, EN + VI,
  chuẩn hoá bỏ dấu/ký tự vô hình/Unicode tag — xem [04-rag-pipeline](04-rag-pipeline.md)): điểm ≥
  `INJECTION_BLOCK_THRESHOLD` (6) → `blocked` (lưu để debug nhưng không embed, không vào Qdrant, retriever không bao
  giờ đưa vào ngữ cảnh, kể cả qua neighbor expansion); ≥ `INJECTION_FLAG_THRESHOLD` (3) → `injection_risk` (chỉ đánh
  dấu). Một tín hiệu đơn lẻ không đủ chặn (tài liệu chỉ *trích dẫn* "ignore previous instructions" chỉ bị đánh dấu).
  Mọi chunk bị chặn → tài liệu `FAILED`. Log chỉ ghi id luật + số đếm, không ghi nội dung chunk. Xem trước chunk
  (CF-28) hiện badge + số đoạn bị chặn.
- Render markdown câu trả lời ở web **không cho phép HTML thô** (react-markdown mặc định không render HTML).

## Nhật ký hoạt động (CF-45)

- Mọi thao tác quản trị (nhà cung cấp, kho, tài liệu, trợ lý, thành viên, lời mời, bảng giá, hạn mức) cùng đăng nhập,
  chuyển workspace, đổi mật khẩu được ghi vào `audit_events` **trong cùng transaction** với thay đổi — thao tác lỗi hoặc
  rollback không để lại bản ghi. Người thao tác từ JWT (luồng chưa có JWT truyền tường minh), IP = `remoteAddr` (Caddy
  ghi đè `X-Forwarded-For`).
- Không ghi secret/nội dung: API key chỉ `apiKeyChanged`, header bổ sung chỉ "đã thay", system prompt chỉ tên trường;
  không ghi hội thoại, câu hỏi, nội dung tài liệu. Hội thoại/tin nhắn/feedback của thành viên không vào nhật ký.
- Chỉ OWNER/ADMIN đọc; không có API sửa/xoá; giữ `AUDIT_RETENTION` (mặc định 365 ngày). `AuditLogIntegrationTest`
  bắt buộc mọi endpoint ghi mới phải được xếp loại (ghi nhật ký hoặc miễn có lý do).
- Chưa có: đăng nhập sai (chưa biết workspace — đã có rate limit), quên/đặt lại mật khẩu, xuất nhật ký, chống sửa ở tầng
  DB (trigger/WORM) — follow-up khi có yêu cầu tuân thủ.

## Khác

- CORS chỉ cho origin của studio-web; mặc định cùng origin qua Caddy nên không cần CORS ở prod.
- Lỗi trả theo RFC 9457 `application/problem+json`, không lộ stack trace.
- Header bảo mật (CSP, HSTS, X-Content-Type-Options) đặt ở Caddy.
- Dependency: Renovate + `npm audit`/`uv`/OWASP dependency-check trong CI (M1).
