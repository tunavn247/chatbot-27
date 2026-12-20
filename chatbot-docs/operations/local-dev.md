# Chạy local

## Yêu cầu
| Công cụ | Phiên bản | Dùng cho |
|---|---|---|
| Docker Desktop / Engine | 27+ (Compose v2) | hạ tầng, chạy toàn bộ stack, Testcontainers |
| JDK | 25 | platform-api |
| Python + uv | 3.14 · uv 0.11 | knowledge-engine |
| Node.js | 24+ (khuyến nghị 26 LTS) | studio-web |

## Cách 1 — Toàn bộ bằng Docker (nhanh nhất để xem demo)

```bash
cd chatbot-infra
cp .env.example .env                      # giá trị dev; production: ./scripts/gen-secrets.sh
docker compose --profile app up -d --build
# → http://localhost:3000
```

Compose v5 build qua bake: nếu báo `additional privileges requested: pass "--allow=fs.read=..."`, chạy
`export BUILDX_BAKE_ENTITLEMENTS_FS=0` (PowerShell: `$env:BUILDX_BAKE_ENTITLEMENTS_FS=0`) rồi build lại — image build từ
thư mục anh em `../platform-api` … nằm ngoài `chatbot-infra/`.

7 container: `postgres`, `redis`, `qdrant`, `platform-api`, `knowledge-engine-api`, `knowledge-engine-worker`, `studio-web`.

## Cách 2 — Hạ tầng bằng Docker, service chạy trực tiếp (để phát triển)

```bash
# 1. Hạ tầng
cd chatbot-infra && cp .env.example .env && docker compose up -d

# 2. knowledge-engine (2 terminal)
cd knowledge-engine && cp .env.example .env && uv sync && uv run alembic upgrade head
uv run uvicorn knowledge_engine.main:app --port 8090 --reload
uv run python -m knowledge_engine.worker

# 3. platform-api
cd platform-api && ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev     # :8080, Swagger /swagger-ui.html

# 4. studio-web
cd studio-web && npm install && npm run dev                                 # :5173 (proxy /api → :8080)
```

## Thử nhanh không cần API key (provider Mock)

1. Đăng ký tài khoản tại trang web.
2. **Nhà cung cấp AI** → Thêm kết nối → chọn **Mock (offline)**.
3. **Kho tài liệu** → Tạo kho (embedding `mock-embedding`, 256 chiều) → tải lên vài tệp `.md`/`.pdf`/`.docx`.
4. Chờ trạng thái **Sẵn sàng** → **Trợ lý** → tạo trợ lý dùng kết nối Mock, gắn kho.
5. **Trò chuyện** → hỏi. Mock trả lời bằng câu trích xuất từ đoạn liên quan nhất, kèm trích dẫn `[n]`.

Sau đó thêm kết nối thật (OpenAI/Gemini/Ollama cho embedding; Claude/DeepSeek/… cho trả lời) và tạo kho/trợ lý mới.

## Cổng mặc định
| Service | Cổng |
|---|---|
| studio-web (Docker) / dev server | 3000 / 5173 |
| platform-api | 8080 |
| knowledge-engine API | 8090 (chỉ mạng nội bộ khi chạy Docker) |
| Postgres / Redis / Qdrant | 5432 / 6379 / 6333 |

## Sự cố thường gặp
| Triệu chứng | Nguyên nhân / cách xử lý |
|---|---|
| platform-api không khởi động: `PLATFORM_ENCRYPTION_KEY phải là 32 byte` | khoá không phải base64 của đúng 32 byte — sinh lại bằng `scripts/gen-secrets.sh` |
| Tài liệu đứng ở **Chờ xử lý** | worker chưa chạy hoặc Redis lỗi; job QUEUED được đẩy lại tự động mỗi 2 phút |
| Tài liệu **Lỗi** `embedding …` | sai model/số chiều so với nhà cung cấp — dùng nút **Kiểm tra** ở trang Nhà cung cấp |
| Trả lời luôn "không tìm thấy trong tài liệu" | ngưỡng liên quan quá cao cho model embedding đang dùng — giảm `scoreThreshold` (0.2) hoặc bật rerank |
| Đăng xuất ngay sau khi mở trang (http) | `COOKIE_SECURE=true` trên http — đặt `false` khi chạy local không TLS |
| Testcontainers lỗi trên Windows | bật Docker Desktop; với WSL2 đảm bảo `DOCKER_HOST` trỏ đúng |
