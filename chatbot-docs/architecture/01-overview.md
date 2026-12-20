# 01 — Tổng quan kiến trúc

## Bối cảnh (C4 — Context)

```mermaid
flowchart TB
  admin([Admin workspace]) & user([Người dùng cuối])
  subgraph Tuna Chatbot
    sys[Hệ thống Tuna Chatbot]
  end
  llm{{Nhà cung cấp AI<br/>OpenAI · Anthropic · DeepSeek · Gemini · Groq · OpenRouter · Ollama…}}
  rr{{Reranker API<br/>Cohere · Jina · Voyage}}
  admin -- cấu hình provider, KB, trợ lý --> sys
  user -- hỏi đáp --> sys
  sys -- chat / embedding --> llm
  sys -- rerank (tuỳ chọn) --> rr
```

## Container (C4 — Container)

```mermaid
flowchart LR
  subgraph edge[Mạng edge]
    web[studio-web<br/>React SPA + Caddy]
  end
  subgraph app[Mạng internal]
    api[platform-api<br/>Spring Boot 4.2 / Java 25]
    ke[knowledge-engine API<br/>FastAPI]
    kw[knowledge-engine worker<br/>asyncio consumer]
    pg[(PostgreSQL 18<br/>DB platform · DB knowledge)]
    rd[(Redis 8<br/>Streams · rate limit)]
    qd[(Qdrant 1.20<br/>dense + sparse)]
  end
  web -- "/api/v1 (JWT) REST + SSE" --> api
  api -- "/internal/v1 (service token) SSE" --> ke
  api -- "XADD ingestion:jobs" --> rd
  rd -- "XREADGROUP" --> kw
  kw -- "/internal/v1 spec · content · status" --> api
  api --> pg
  ke & kw --> pg
  ke & kw --> qd
```

## Phân vai — ai sở hữu gì

| Service | Sở hữu (system of record) | Không làm |
|---|---|---|
| **platform-api** | Người dùng, workspace, provider connection (secret mã hoá), KB, metadata tài liệu + tệp gốc, trợ lý, hội thoại, tin nhắn, feedback, usage | Không parse/embed/gọi LLM |
| **knowledge-engine** | Chunk (DB `knowledge`), vector (Qdrant — có thể rebuild), thuật toán RAG, adapter LLM | Không lưu secret, không biết user/quyền; mọi ngữ cảnh nhận từ platform-api |
| **studio-web** | Trạng thái UI | Không giữ refresh token (HttpOnly cookie), không thấy API key thật |

Lý do chia như vậy: [ADR-0002](../adr/0002-java-platform-python-engine.md).

## Luồng chính

### 1. Upload & ingest
```mermaid
sequenceDiagram
  participant W as studio-web
  participant P as platform-api
  participant R as Redis
  participant K as engine worker
  participant Q as Qdrant
  W->>P: POST /api/v1/knowledge-bases/{kb}/documents (multipart)
  P->>P: kiểm tra loại/kích thước, SHA-256 dedup, lưu tệp (local/S3), documents.status=QUEUED
  P->>R: XADD ingestion:jobs {document_id}
  P-->>W: 201 Document(QUEUED)
  K->>R: XREADGROUP (consumer group knowledge-engine)
  K->>P: GET /internal/v1/documents/{id}/ingestion-spec (kèm embedding provider + key)
  K->>P: POST .../ingestion-status PROCESSING
  K->>P: GET /internal/v1/documents/{id}/content
  K->>K: parse → chunk (+context header) → embed (batch)
  K->>Q: upsert points (dense + sparse), xoá point cũ của document
  K->>P: POST .../ingestion-status READY (chunk_count)
  K->>R: XACK
```

### 2. Chat
```mermaid
sequenceDiagram
  participant W as studio-web
  participant P as platform-api
  participant K as engine API
  W->>P: POST /api/v1/chat/stream {assistantId, conversationId?, message}
  P->>P: xác thực, nạp trợ lý + KB + giải mã key, lưu user message, lấy 10 lượt history
  P-->>W: event conversation
  P->>K: POST /internal/v1/chat/stream (ChatRequest)
  K-->>P: run_started → rewrite → sources → token* → done
  P-->>W: chuyển tiếp từng event
  P->>P: on done: lưu assistant message (answer, citations, usage)
  P-->>W: done (+message_id)
```

## Công nghệ & phiên bản (chốt 2026-12)

| Lớp | Lựa chọn |
|---|---|
| Java service | Java 25 LTS, Spring Boot 4.2.0 (Spring Framework 7, Jackson 3), Spring Modulith 2.2, Flyway, Hibernate 7, springdoc 3.2 |
| Python service | Python 3.14, FastAPI 0.165, Pydantic 2.14, SQLAlchemy 2.1 async + asyncpg, Alembic, httpx 0.29, `anthropic` SDK, qdrant-client 1.20, redis-py 8 |
| Web | React 19.3, Vite 8.4, TypeScript 6.0, Tailwind CSS 4.3, TanStack Query 5, React Router 8 |
| Dữ liệu | PostgreSQL 18, Qdrant 1.20, Redis 8.8 |
| Đóng gói | Docker, Compose; Caddy 2.11 phục vụ SPA + reverse proxy |

> TypeScript 7 (bản Go) đã ra nhưng `typescript-eslint` chưa hỗ trợ → giữ 6.0.x. Xem [ADR-0007](../adr/0007-version-policy.md).
