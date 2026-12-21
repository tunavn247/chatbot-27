# platform-api

Cổng API và **hệ thống ghi nhận (system of record)** của Tuna Chatbot: người dùng, workspace, kết nối nhà cung cấp
LLM (API key mã hoá AES-256-GCM), knowledge base, tài liệu, trợ lý, hội thoại. Chuyển tiếp chat dạng SSE tới
`knowledge-engine` và lưu câu trả lời.

## Stack
Java 25 · Spring Boot 4.2 · Spring Modulith 2.2 · Spring Security (JWT RS256 + JWKS, refresh token rotation) ·
Spring Data JPA / Hibernate 7 · Flyway · PostgreSQL 18 · Redis Streams · Jackson 3 · springdoc-openapi 3 ·
virtual threads · Testcontainers 2

## Module (Spring Modulith — `ModularityTests` kiểm tra ranh giới)

| Module | Trách nhiệm |
|---|---|
| `shared` | cấu hình, bảo mật (JWT, service token), mã hoá secret, lỗi RFC 9457, UUIDv7 |
| `identity` | đăng ký, đăng nhập, refresh token rotation (phát hiện tái sử dụng ⇒ thu hồi cả family), `/me` |
| `workspace` | workspace + thành viên (M0: workspace cá nhân) |
| `engine` | hợp đồng dây + client HTTP/SSE tới knowledge-engine |
| `provider` | catalog preset (OpenAI, Claude, DeepSeek, Gemini, Groq, OpenRouter, Mistral, xAI, Qwen, Ollama, Azure, Cohere/Jina rerank, Custom, Mock) + kết nối đã mã hoá |
| `knowledge` | knowledge base, tải lên tài liệu, hàng đợi ingestion (Redis Stream sau commit), API nội bộ cho worker |
| `assistant` | trợ lý: system prompt (có phiên bản + A/B, CF-37), model, KB, tham số retrieval/rerank |
| `conversation` | hội thoại, tin nhắn, feedback, relay chat SSE |
| `usage` | CF-15: `/api/v1/usage/*` — tổng hợp token & chi phí ước tính (bảng giá model do quản trị viên nhập); CF-16: hạn mức token / tháng (`/usage/quota`, bộ đếm `usage_counters`) |
| `audit` | CF-45: nhật ký thao tác quản trị `/api/v1/audit-events` — `AuditLog.record` gọi trong transaction của module khác; chỉ phụ thuộc `shared` |
| `apikey` | CF-60: khoá API tích hợp `/api/v1/api-keys` + API công khai `/api/public/v1` (chain bảo mật riêng); cài `ApiKeyAuthenticator` của `shared`, chat qua `ConversationService` |
| `widget` | CF-61: widget nhúng website `/api/v1/widgets` + API khách `/api/public/v1/widgets/{key}` (`WidgetOriginFilter` kiểm origin + CORS trước Spring Security); chat qua `ConversationService` |

Phụ thuộc một chiều: `identity → workspace`; `provider → engine`; `knowledge → provider, engine`;
`assistant → provider, knowledge`; `conversation → assistant, knowledge, provider, engine`;
`usage → conversation, assistant, identity`. `conversation` không phụ thuộc ngược: nó định nghĩa SPI `ChatAdmission`
(chặn trước lượt chat) và event `AssistantReplySaved` (listener đồng bộ, cùng transaction) để `usage` cài đặt/nghe.

## Chạy local

```bash
# 1. Hạ tầng (Postgres, Redis, Qdrant)
cd ../chatbot-infra && cp .env.example .env && docker compose up -d && cd -

# 2. platform-api (profile dev dùng giá trị khớp chatbot-infra/.env.example)
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
# → http://localhost:8080/swagger-ui.html
```

Windows PowerShell: `.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"`.

## Kiểm tra

```bash
./mvnw test        # unit + ModularityTests + integration (Testcontainers — cần Docker)
./mvnw verify
./mvnw spotless:apply   # format (palantir-java-format) — chạy thủ công
```

## Biến môi trường

| Biến | Mặc định | Ghi chú |
|---|---|---|
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | `jdbc:postgresql://localhost:5432/platform` / `platform` / — | |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | `localhost` / `6379` / — | |
| `JWT_PRIVATE_KEY` | — | CF-44: RSA ≥ 2048 bit ký access token RS256 (PKCS#8/PKCS#1, PEM hoặc base64 DER) — `chatbot-infra/scripts/gen-secrets.sh` |
| `JWT_PREVIOUS_PUBLIC_KEYS` | — | khoá công khai cũ (phân tách bằng dấu phẩy) còn xác minh token khi xoay khoá |
| `JWT_EPHEMERAL_KEY_ALLOWED` | `false` (`true` ở profile dev, compose dev) | không có `JWT_PRIVATE_KEY` ⇒ khoá tạm; `false` ⇒ dừng khi thiếu khoá |
| `PLATFORM_ENCRYPTION_KEY` | — (bắt buộc) | đúng 32 byte, base64 — **mất khoá = mất mọi API key đã lưu** |
| `SERVICE_TOKEN` | — (bắt buộc) | dùng chung với knowledge-engine |
| `ENGINE_BASE_URL` | `http://localhost:8090` | |
| `STORAGE_LOCAL_PATH` | `./data/files` | tệp gốc của tài liệu |
| `CORS_ORIGINS` | `http://localhost:5173` | phân tách bằng dấu phẩy |
| `COOKIE_SECURE` | `true` | `false` khi chạy http local |
| `CHAT_HISTORY_MESSAGES` | `10` | số tin gần nhất gửi kèm để viết lại câu hỏi |
| `MAX_UPLOAD_SIZE` | `50MB` | |

## API
Public `/api/v1/**` (Bearer JWT) và internal `/internal/v1/**` (`X-Service-Token`).
Hợp đồng chi tiết: `../chatbot-docs/architecture/07-api-contracts.md` · OpenAPI: `/v3/api-docs`.
