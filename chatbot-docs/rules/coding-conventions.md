# Quy ước code

## Chung
- Tên biến/hàm/class/commit: tiếng Anh. Text hiển thị cho người dùng: tiếng Việt. Comment nghiệp vụ khó: tiếng Việt được.
- Không thêm dependency khi chưa nêu lý do trong PR; ưu tiên thư viện đã có.
- Không log secret, token, nội dung tài liệu đầy đủ.
- JSON trên dây: camelCase.

## platform-api (Java)
- Package theo module (`identity`, `workspace`, `provider`, `knowledge`, `assistant`, `conversation`, `engine`, `shared`);
  trong module: `api/` (controller + DTO record), `domain/` (entity, enum), `internal/` (repository, adapter).
- Module khác chỉ gọi lớp public ở package gốc của module (`*Service`). `ModularityTests` phải xanh.
- DTO là `record`, validate bằng Jakarta Validation. Không trả entity JPA ra ngoài.
- Lỗi: ném `ApiException(HttpStatus, code, message)` → `GlobalExceptionHandler` trả RFC 9457.
- Mọi query repository có tham số `workspaceId`.
- Format: Spotless (palantir-java-format) — `./mvnw spotless:apply`.

## knowledge-engine (Python)
- Python 3.14, type hint đầy đủ, `ruff` (lint + format), `mypy --strict` cho `providers/`, `retrieval/` (M1).
- Pydantic model hợp đồng kế thừa `CamelModel`.
- I/O async (`httpx.AsyncClient`, `asyncpg`, `AsyncQdrantClient`, `redis.asyncio`).
- Logic thuần (chunker, sparse, fusion, context) tách khỏi I/O để unit test.
- Logging: `structlog`, JSON ở prod.

## studio-web (React)
- Feature folder (`features/<name>/`), UI dùng chung ở `shared/ui`.
- Server state: TanStack Query; không Redux. Form: state cục bộ (React Hook Form khi form phức tạp — M1).
- Không lưu token vào localStorage. Gọi API qua `shared/api/http.ts`.
- Tailwind 4, không CSS-in-JS. Icon: lucide-react.
- `npm run check` (lint + type-check + test) trước khi commit.
