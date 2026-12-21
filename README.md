# chatbot-final — Workspace

Workspace chứa toàn bộ hệ thống **Tuna Chatbot**: chatbot nạp tài liệu (RAG) và trả lời có trích dẫn,
tích hợp linh hoạt nhiều nhà cung cấp LLM (OpenAI, Claude, DeepSeek, Gemini, Groq, OpenRouter, Ollama, …).

Toàn bộ là **một git repo (monorepo)** trên GitHub — [ADR-0009](chatbot-docs/adr/0009-monorepo-on-github.md), thay ADR-0001.
Mỗi thư mục con là một service/phần riêng với tooling riêng:

| Thư mục | Vai trò | Công nghệ | Cổng dev |
|---|---|---|---|
| [`chatbot-docs/`](chatbot-docs/) | Business, kiến trúc, ADR, roadmap, backlog — **nguồn sự thật** | Markdown + Mermaid | — |
| [`chatbot-infra/`](chatbot-infra/) | Docker Compose (Postgres, Redis, Qdrant + full stack), env mẫu, script | Docker Compose | — |
| [`platform-api/`](platform-api/) | API public: tài khoản, workspace, provider key (mã hoá), knowledge base, tài liệu, trợ lý, hội thoại, chat SSE | Java 25 · Spring Boot 4.2 · PostgreSQL 18 | 8080 |
| [`knowledge-engine/`](knowledge-engine/) | Động cơ RAG: parse → chunk → embed → index, hybrid retrieval, gọi LLM đa nhà cung cấp | Python 3.14 · FastAPI · Qdrant | 8090 |
| [`studio-web/`](studio-web/) | Giao diện quản trị + chat | React 19 · Vite 8 · TypeScript 6 · Tailwind 4 | 5173 |
| [`chat-widget/`](chat-widget/) | Widget chat nhúng website (`widget.js`, Shadow DOM) | TypeScript 6 · Vite 8 (IIFE) | — (qua studio-web `/widget/*`) |

```mermaid
flowchart LR
  U[Người dùng] --> W[studio-web]
  V[Khách trên website] -- widget.js --> CW[chat-widget]
  V -- /api/public/v1/widgets CORS + SSE --> P
  W -- /api/v1 REST + SSE --> P[platform-api]
  P -- /internal/v1 HTTP + SSE --> K[knowledge-engine API]
  P -- XADD ingestion:jobs --> R[(Redis)]
  R -- XREADGROUP --> KW[knowledge-engine worker]
  KW -- /internal/v1 spec, content, status --> P
  P --> PG[(PostgreSQL: platform)]
  K & KW --> KG[(PostgreSQL: knowledge)]
  K & KW --> Q[(Qdrant)]
  K & KW --> LLM{{OpenAI · Claude · DeepSeek · Gemini · …}}
```

## Chạy nhanh (dev)

```bash
# 1. Hạ tầng
cd chatbot-infra && cp .env.example .env && docker compose up -d

# 2. knowledge-engine (2 tiến trình: api + worker)
cd knowledge-engine && cp .env.example .env && uv sync && uv run alembic upgrade head
uv run uvicorn knowledge_engine.main:app --port 8090 --reload
uv run python -m knowledge_engine.worker

# 3. platform-api
cd platform-api && ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev   # Swagger: /swagger-ui.html

# 4. studio-web
cd studio-web && npm install && npm run dev   # http://localhost:5173
```

Hoặc chạy toàn bộ bằng Docker: `cd chatbot-infra && cp .env.example .env && docker compose --profile app up -d --build`
→ http://localhost:3000.

Không có API key vẫn chạy thử được: tạo kết nối **Mock (offline)** — embedding băm cục bộ + LLM trả lời
trích xuất từ ngữ cảnh. Chi tiết: [chatbot-docs/operations/local-dev.md](chatbot-docs/operations/local-dev.md).

Bắt đầu đọc tài liệu tại [chatbot-docs/README.md](chatbot-docs/README.md).

## Kiểm tra chất lượng

| Thư mục | Lệnh |
|---|---|
| knowledge-engine | `uv run pytest` · `uv run ruff check .` · `uv run mypy` · `uv run python -m knowledge_engine.evals validate` |
| platform-api | `./mvnw verify` (unit + Spring Modulith + integration Testcontainers — cần Docker) |
| studio-web | `npm run typecheck && npm run lint && npm test && npm run build` |
| chat-widget | `npm run typecheck && npm run lint && npm test && npm run build` |
| chatbot-infra | `docker compose --profile app up -d --build && ./scripts/smoke-test.sh` (E2E, provider Mock) |

CI (GitHub Actions, CF-51) nằm ở [`.github/workflows/`](.github/workflows/) thư mục gốc:
`ci-platform-api.yml`, `ci-knowledge-engine.yml`, `ci-studio-web.yml`, `ci-chat-widget.yml` chỉ chạy khi thư mục service tương ứng đổi
(`paths:`), chạy đúng các lệnh trên rồi build image (push `ghcr.io/<owner>/<service>` khi vào `main`); `e2e.yml` dựng
compose từ `chatbot-infra/` và chạy smoke test (mỗi push vào `main`, mỗi PR + hằng đêm). Renovate (CF-52) dùng một
[`renovate.json`](renovate.json) ở gốc.

Chất lượng trả lời RAG đo bằng eval (`knowledge-engine` README § Eval): golden set 50 câu, hit@k/MRR/fallback,
LLM-judge, so sánh 2 lần chạy và chặn hồi quy > 2 điểm %.
