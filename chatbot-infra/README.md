# chatbot-infra

Cấu hình chạy Tuna Chatbot bằng Docker Compose: hạ tầng dữ liệu cho dev và toàn bộ stack.

| Service | Image | Cổng host | Mạng |
|---|---|---|---|
| postgres | postgres:18.7 | 5432 | internal |
| redis | redis:8.8 | 6379 | internal |
| qdrant | qdrant/qdrant:v1.20.3 | 6333 | internal |
| platform-api *(profile app)* | build `../platform-api` | — | internal, edge |
| knowledge-engine-api *(app)* | build `../knowledge-engine` | — | internal |
| knowledge-engine-worker *(app)* | cùng image engine | — | internal |
| studio-web *(app)* | build `../studio-web` (Caddy) | 3000 | edge |

Postgres có 2 database tách biệt: `platform` (user `platform`) và `knowledge` (user `knowledge`),
tạo bởi `postgres/init/01-create-databases.sh` ở lần khởi động đầu tiên (volume trống).

## Lệnh

```bash
cp .env.example .env                              # giá trị dev dùng được ngay
docker compose up -d                              # chỉ hạ tầng → chạy service bằng IDE/CLI
docker compose --profile app up -d --build        # toàn bộ → http://localhost:3000
docker compose --profile app logs -f knowledge-engine-worker
docker compose down                               # dừng (giữ dữ liệu)
docker compose down -v                            # dừng + XOÁ dữ liệu (cẩn thận)
./scripts/gen-secrets.sh                          # sinh secret cho môi trường thật
./scripts/smoke-test.sh                           # E2E qua http://localhost:3000 (provider Mock, không cần key)
./scripts/backup.sh                               # sao lưu → backups/<UTC>/ (xem deployment.md § Sao lưu)
./scripts/restore.sh backups/<UTC>                # khôi phục (ghi đè, hỏi xác nhận)

# Tracing (CF-50): thêm Jaeger, UI http://localhost:16686
docker compose -f compose.yaml -f compose.observability.yaml --profile app up -d --build
# Production có TLS tự động (CF-55): cần DOMAIN, ACME_EMAIL trong .env
docker compose -f compose.yaml -f compose.prod.yaml --profile app up -d --build
```

CI: `.github/workflows/e2e.yml` ở **thư mục gốc** của monorepo (ADR-0009) dựng toàn bộ stack + smoke test cho mỗi PR và
hằng đêm.

Compose build từ thư mục anh em trong cùng repo: `../platform-api`, `../knowledge-engine`, `../studio-web`.

> **Compose v5 (build qua bake) báo `additional privileges requested: pass "--allow=fs.read=..\platform-api\Dockerfile"`**:
> bake chặn đọc thư mục ngoài `chatbot-infra/`. Cho phép bằng biến môi trường của shell (không đặt trong `.env` được):
> `export BUILDX_BAKE_ENTITLEMENTS_FS=0` (PowerShell: `$env:BUILDX_BAKE_ENTITLEMENTS_FS=0`) rồi chạy lại lệnh `--build`.
>
> **Windows / Git Bash**: `scripts/*.sh` chạy được với `curl.exe` mingw và `python` thật (stub Microsoft Store của
> `python3` được bỏ qua tự động).

## Production (tóm tắt — chi tiết: chatbot-docs/operations/deployment.md)

- Sinh secret bằng `scripts/gen-secrets.sh`, `COOKIE_SECURE=true`.
- Không publish cổng postgres/redis/qdrant ra Internet (xoá `ports:` hoặc bind `127.0.0.1`).
- TLS: `compose.prod.yaml` (Caddy biên `caddy/Caddyfile`, HTTPS + HSTS tự động) hoặc Ingress/Cloudflare của bạn.
