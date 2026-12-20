# CLAUDE.md — platform-api

Cổng API + system of record (Java 25, Spring Boot 4.2, Spring Modulith) của Tuna Chatbot. Thiết kế & kế hoạch ở
thư mục anh em `../chatbot-docs` (cùng monorepo, ADR-0009) — **docs thắng code**. Đọc trước: `architecture/02-service-boundaries.md`,
`03-data-model.md`, `06-security.md`, `07-api-contracts.md`. Backlog: `plan/backlog.md` (mã `CF-xx`).

## Lệnh
```bash
export JAVA_HOME="C:/Program Files/Java/jdk-25"     # máy dev Windows (Git Bash)
./mvnw -q compile
./mvnw test                                          # cần Docker cho PlatformApiIntegrationTest
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
./mvnw spotless:apply
```

## Quy tắc bất biến
- Module chỉ dùng type ở **package gốc** của module khác (`ModularityTests` phải xanh). Repository/entity nằm trong
  `internal`/`domain` — không dùng chéo module.
- `workspaceId` luôn lấy từ JWT (`CurrentUser`) — hoặc từ khoá API (`ApiKeyPrincipal`, chỉ ở `/api/public/**`, CF-60) —
  không bao giờ từ body/path. Mọi query lọc theo workspace.
- API key chỉ được giải mã trong `ProviderConnectionService` (và `ProviderSecretRotation` để mã hoá lại — CF-42) và
  chỉ đi ra trong `ProviderSpec` gửi engine.
  Response chỉ có `apiKeyHint` / `hasApiKey` / tên header. Không log `ProviderSpec.apiKey`.
- Schema DB chỉ đổi bằng migration Flyway mới (`V{n}__*.sql`), không sửa migration đã phát hành; `ddl-auto=validate`.
- Cột JSON: đọc/ghi qua `JsonMapper` trong service, entity giữ `String`. Cột `JSONB` (CF-63) khai báo
  `columnDefinition = "jsonb"` + `@ColumnTransformer(write = "?::jsonb")` — xem `03-data-model.md`.
- Jackson 3 (`tools.jackson.*`): bật `FAIL_ON_NULL_FOR_PRIMITIVES` — field tuỳ chọn trong request dùng wrapper (`Integer`, `Boolean`).
- Gửi job Redis **sau commit** (`@TransactionalEventListener(AFTER_COMMIT)`); engine xử lý idempotent.
- Đổi hợp đồng với engine → sửa đồng thời `engine/EngineContracts.java`, `knowledge_engine/schemas.py`, `07-api-contracts.md`.
- Commit: `type(scope): [CF-xx] summary` — xem `chatbot-docs/rules/git.md`.
