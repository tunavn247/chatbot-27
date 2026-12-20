# Triển khai

## Mô hình M0–M1: một máy chủ (Docker Compose)

```mermaid
flowchart LR
  U[Người dùng] -->|HTTPS 443| P[edge: Caddy TLS tự động<br/>compose.prod.yaml]
  P -->|:80 nội bộ| W[studio-web<br/>Caddy + SPA]
  W -->|/api| A[platform-api :8080]
  A --> PG[(Postgres)]
  A --> R[(Redis)]
  A -->|/internal| E[knowledge-engine-api :8090]
  K[knowledge-engine-worker] --> R
  K -->|/internal| A
  E --> Q[(Qdrant)]
  E --> PG
  K --> Q
  K --> PG
```

Chỉ Caddy biên mở ra ngoài (80/443). Mạng `internal` (Postgres, Redis, Qdrant, engine) không publish cổng ở
production — xoá các mục `ports:` của hạ tầng trong `compose.yaml` hoặc dùng file override.

### TLS (CF-55)
```bash
# .env: DOMAIN=chat.example.com, ACME_EMAIL=ops@example.com, COOKIE_SECURE=true
docker compose -f compose.yaml -f compose.prod.yaml --profile app up -d --build
```
`edge` (Caddy, `chatbot-infra/caddy/Caddyfile`) tự xin & gia hạn chứng chỉ, chuyển HTTP→HTTPS, thêm HSTS, HTTP/3;
studio-web thôi publish cổng 3000. Chứng chỉ nằm trong volume `caddy-data` — giữ volume này (xin lại liên tục sẽ chạm
giới hạn tần suất của CA). IP client: Caddy biên ghi `X-Forwarded-For`; Caddy của studio-web chỉ tin header này từ dải
IP private (`trusted_proxies private_ranges`); platform-api lấy IP đầu tiên (`forward-headers-strategy: framework`) cho
rate limit. Đặt sau Cloudflare/LB khác: thêm dải IP của họ vào `trusted_proxies` của Caddy biên.

### Checklist trước khi lên production
- [ ] `./scripts/gen-secrets.sh` sinh `JWT_PRIVATE_KEY` (RSA 3072, CF-44), `PLATFORM_ENCRYPTION_KEY`, `SERVICE_TOKEN`,
  mật khẩu DB **mới**. `compose.prod.yaml` không cho chạy thiếu `JWT_PRIVATE_KEY`.
- [ ] **Sao lưu `PLATFORM_ENCRYPTION_KEY`** ở nơi an toàn tách khỏi backup DB. Mất khoá = mất mọi API key đã lưu.
- [ ] `COOKIE_SECURE=true`, phục vụ qua HTTPS (cookie refresh `Secure; SameSite=Strict`) — `compose.prod.yaml` đặt sẵn.
- [ ] `CORS_ORIGINS` chỉ gồm domain thật (khi web và API cùng origin qua Caddy thì không cần CORS).
- [ ] Bỏ publish cổng Postgres/Redis/Qdrant; đặt `QDRANT_API_KEY`, `REDIS_PASSWORD`.
- [ ] Volume `postgres-data`, `qdrant-data`, `platform-files` nằm trên ổ có backup (CF-54).
- [ ] Giới hạn upload ở proxy ngoài ≥ `MAX_UPLOAD_SIZE` (50 MB) và timeout đọc ≥ 10 phút cho `/api/v1/chat/stream`;
      **tắt buffering** cho SSE (Nginx: `proxy_buffering off;`).
- [ ] Theo dõi `/actuator/health` (platform-api) và `/ready` (engine).
- [ ] **Không** publish cổng platform-api (8080): rate limit theo IP tin `X-Forwarded-For` do Caddy ghi đè.
      Điều chỉnh `RATE_LIMIT_AUTH` / `RATE_LIMIT_CHAT` (request/phút) theo quy mô.
- [ ] Theo dõi `XLEN ingestion:dead` và `lag` của consumer group (xem observability.md).
- [ ] Dùng image đã qua CI (`ghcr.io/<owner>/<service>:sha-…`) thay vì build trên máy chủ khi có thể.

### Nâng cấp
1. Backup Postgres (`pg_dump` 2 DB) + snapshot Qdrant.
2. `git pull` các repo → `docker compose --profile app up -d --build`.
3. Migration chạy tự động: Flyway (platform-api lúc khởi động), Alembic (`knowledge-engine-api` trước uvicorn).
   Migration phải tương thích ngược một phiên bản (expand → migrate → contract) để rollback được.

### Sao lưu & khôi phục (CF-54)
```bash
./scripts/backup.sh                      # → backups/<UTC>/{platform,knowledge}.dump, files.tgz, qdrant.tgz, SHA256SUMS
BACKUP_DIR=/mnt/backup BACKUP_KEEP=14 ./scripts/backup.sh
./scripts/restore.sh backups/20261205T023000Z   # hỏi xác nhận; --yes để chạy không tương tác
```
- Postgres: `pg_dump -Fc` 2 DB (giữ owner). Tệp gốc: tar volume `platform-files` qua container helper.
- Qdrant: sao lưu **nguội** (dừng qdrant trong lúc tar — chat tạm không truy xuất được); `SKIP_QDRANT=1` để bỏ.
- Redis không sao lưu (hàng đợi + rate limit). Tài liệu `QUEUED`/`PROCESSING` được platform-api tự đẩy lại (CF-20).
- `PLATFORM_ENCRYPTION_KEY` **không** nằm trong backup — lưu riêng; restore phải dùng đúng khoá của lúc sao lưu
  (hoặc khoá mới + khoá đó trong `PLATFORM_ENCRYPTION_PREVIOUS_KEYS` — xem Xoay khoá mã hoá).
- Cron hằng đêm + đồng bộ thư mục backup ra ngoài máy chủ (rclone → S3/R2). Diễn tập restore trên máy khác
  mỗi quý.

### Xoay khoá mã hoá (CF-42)
Khoá `PLATFORM_ENCRYPTION_KEY` mã hoá API key và header bổ sung của nhà cung cấp. Xoay định kỳ (ví dụ mỗi năm) hoặc
ngay khi nghi lộ khoá:
1. Sinh khoá mới: `openssl rand -base64 32`. Lưu cả khoá mới **và** khoá cũ ở nơi an toàn (backup DB cũ vẫn cần khoá cũ).
2. Trong `.env`: `PLATFORM_ENCRYPTION_KEY=<khoá mới>`, `PLATFORM_ENCRYPTION_PREVIOUS_KEYS=<khoá cũ>` (nhiều khoá: phân
   tách bằng dấu phẩy).
3. `docker compose --profile app up -d platform-api`. Log khởi động:
   `Khoá mã hoá secret đang dùng: kid=…`, rồi `CF-42: đã mã hoá lại N kết nối…` và
   `không còn secret nào dùng khoá cũ — có thể gỡ PLATFORM_ENCRYPTION_PREVIOUS_KEYS`.
4. Thấy dòng cuối → xoá `PLATFORM_ENCRYPTION_PREVIOUS_KEYS` ở lần triển khai sau. Nếu log `ERROR … KHÔNG giải mã
   được` kèm danh sách id kết nối: thiếu một khoá cũ hơn — thêm lại vào danh sách, hoặc yêu cầu workspace nhập lại API
   key cho các kết nối đó.

Tắt việc tự mã hoá lại bằng `PLATFORM_ENCRYPTION_REENCRYPT_ON_STARTUP=false` (giá trị cũ vẫn đọc được miễn còn khoá).
Khi đã gỡ khoá cũ, backup chụp trước lúc xoay chỉ restore được nếu thêm lại khoá đó vào `PLATFORM_ENCRYPTION_PREVIOUS_KEYS`.

### Xoay khoá ký JWT (CF-44)
Access token sống `JWT_ACCESS_TTL` (15 phút); refresh token không phụ thuộc khoá ký nên xoay khoá không đăng xuất ai.
1. `./scripts/jwt-public-key.sh` (đọc `JWT_PRIVATE_KEY` trong `.env`) ⇒ khoá công khai hiện tại.
2. Đặt giá trị đó vào `JWT_PREVIOUS_PUBLIC_KEYS` (nhiều khoá: phân tách bằng dấu phẩy), thay `JWT_PRIVATE_KEY` bằng khoá
   mới từ `./scripts/gen-secrets.sh`, `docker compose … up -d platform-api`. `GET /api/v1/auth/jwks` có 2 khoá.
3. Sau ≥ `JWT_ACCESS_TTL` (+ thời gian cache JWKS 5 phút của bên xác minh), xoá `JWT_PREVIOUS_PUBLIC_KEYS`, khởi động
   lại. Khoá bị lộ: bỏ bước chờ — token ký bằng khoá cũ bị từ chối ngay, client tự refresh.

Nâng cấp từ bản dùng `JWT_SECRET` (HS256): thêm `JWT_PRIVATE_KEY`, có thể xoá `JWT_SECRET`. Token HS256 đang lưu trong
trình duyệt nhận 401 một lần rồi được refresh tự động.

### Lưu tệp trên S3 / R2 / MinIO (CF-22)
Mặc định tệp gốc nằm ở volume `platform-files`. Để dùng object storage, đặt trong `.env`:

| Nhà cung cấp | Biến |
|---|---|
| AWS S3 | `STORAGE_TYPE=s3`, `S3_REGION=ap-southeast-1`, `S3_BUCKET`, `S3_ACCESS_KEY`/`S3_SECRET_KEY` (bỏ trống để dùng IAM role) |
| Cloudflare R2 | như trên + `S3_ENDPOINT=https://<account-id>.r2.cloudflarestorage.com`, `S3_REGION=auto` |
| MinIO | `S3_ENDPOINT=http://minio:9000`, `S3_PATH_STYLE=true` |

Bucket phải tạo sẵn, **chặn public access**; key chỉ cần `GetObject/PutObject/DeleteObject` trên bucket (hoặc
`S3_PREFIX`). Đổi `local → s3` không tự chuyển tệp cũ: copy thư mục `/data/files` lên bucket giữ nguyên đường dẫn
(`<S3_PREFIX>/<workspace>/<kb>/<document>`), vd. `rclone copy`. `backup.sh` không sao lưu bucket — bật versioning
hoặc replication phía nhà cung cấp.

### Email: mời thành viên (CF-01) & quên mật khẩu (CF-03)
Đặt trong `.env`: `APP_PUBLIC_URL` (prod tự là `https://$DOMAIN`), `SMTP_HOST`, `SMTP_PORT` (587), `SMTP_USERNAME`,
`SMTP_PASSWORD`, `MAIL_FROM` (địa chỉ đã xác thực SPF/DKIM ở nhà cung cấp: SES, Postmark, Resend, Gmail Workspace…).
Không đặt `SMTP_HOST` ⇒ không gửi email; trang **Thành viên** hiển thị link mời để quản trị viên tự gửi. SMTP lỗi
không chặn việc tạo lời mời (`emailSent: false`). Thử local: chạy Mailpit trên mạng `internal` rồi
`SMTP_HOST=mailpit SMTP_PORT=1025 SMTP_AUTH=false SMTP_STARTTLS=false`.
Quên mật khẩu **cần** SMTP: không có thì `POST /auth/password/forgot` trả `503` và trang "Quên mật khẩu" báo liên hệ
quản trị viên (người dùng vẫn đổi được mật khẩu khi đã đăng nhập ở trang **Tài khoản**). Link đặt lại hết hạn sau
`PASSWORD_RESET_TTL` (mặc định 30m).

### Nhật ký hoạt động (CF-45)
Trang **Nhật ký hoạt động** (OWNER/ADMIN). Bản ghi cũ hơn `AUDIT_RETENTION` (mặc định `365d`, dạng Duration của
Spring: `90d`, `720h`…) bị xoá lúc 03:23 UTC mỗi ngày. Nhật ký nằm trong Postgres nên đi theo backup `platform`.

### Khôi phục Qdrant
Qdrant không chứa dữ liệu nguồn duy nhất nhưng bảng `chunks` **không lưu vector** — dựng lại cần embed lại
(cần API key, chỉ platform-api giữ). Thứ tự ưu tiên: (1) `qdrant.tgz` từ backup; (2) CF-27: UI → Kho tài liệu →
**Lập chỉ mục lại tất cả** (`POST /api/v1/knowledge-bases/reindex`) hoặc từng kho (`POST /api/v1/knowledge-bases/{id}/reindex`)
— engine embed lại toàn bộ bằng key đã lưu, tốn phí API embedding và thời gian tuỳ kích thước kho.

## Mô hình M3+: tách dịch vụ
- `knowledge-engine-worker` scale ngang (consumer group Redis tự chia job).
- `platform-api` stateless (JWT) — scale ngang sau load balancer; tệp gốc chuyển S3-compatible (CF-22).
- Postgres managed (RDS/Cloud SQL/Neon), Qdrant Cloud hoặc cluster, Redis managed.
- Kubernetes/Helm: CF-53.
