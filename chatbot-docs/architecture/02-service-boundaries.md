# 02 — Ranh giới service & module

## platform-api — Modular monolith (Spring Modulith)

Package gốc `com.tuna.chatbot.platform`. Mỗi module là một package cấp 1; module khác chỉ được gọi qua
API public của module (class ở package gốc của module, thường là `*Facade` hoặc `*Service`), **không**
chạm vào `internal`/`infrastructure`. `ModularityTests` (Spring Modulith) thực thi quy tắc này.

| Module | Trách nhiệm | Bảng |
|---|---|---|
| `identity` | Đăng ký, đăng nhập, refresh token rotation, phát JWT | `users`, `refresh_tokens` |
| `workspace` | Workspace, thành viên, vai trò | `workspaces`, `workspace_members` |
| `provider` | Provider connection, mã hoá key, catalog preset, test/list models (gọi engine) | `provider_connections` |
| `knowledge` | Knowledge base, document, lưu tệp, phát job ingest, API nội bộ cho worker | `knowledge_bases`, `documents` |
| `assistant` | Trợ lý, cấu hình retrieval, liên kết KB; CF-37 phiên bản system prompt + thử nghiệm A/B (`PromptVersionService`) | `assistants`, `assistant_knowledge_bases`, `assistant_prompt_versions` |
| `conversation` | Hội thoại, tin nhắn, chat SSE proxy, feedback; API chỉ-đọc tổng hợp token (`ConversationUsageQueries`); CF-37 chọn prompt theo phiên bản cho mỗi hội thoại + thống kê theo phiên bản (`PromptVersionStats`) | `conversations`, `messages`, `message_feedback` |
| `usage` | CF-15: dashboard usage & chi phí, bảng giá model (đọc usage qua `ConversationUsageQueries`, tên qua `AssistantService`/`IdentityService`) | `model_prices` |
| `audit` | CF-45: nhật ký thao tác quản trị (`AuditLog.record` gọi trong transaction của module khác), giữ hạn | `audit_events` |
| `apikey` | CF-60: khoá API tích hợp, API công khai `/api/public/v1` (chat qua `ConversationService`), cài `ApiKeyAuthenticator` cho `shared` | `api_keys` |
| `widget` | CF-61: widget nhúng website — quản trị `/api/v1/widgets`, API khách `/api/public/v1/widgets/{key}` (filter origin/CORS riêng, chat qua `ConversationService`) | `chat_widgets`, `widget_visitors` |
| `engine` | Client HTTP tới knowledge-engine (hạ tầng dùng chung, không nghiệp vụ) | — |
| `shared` | Cấu hình, security, lỗi (RFC 9457), crypto, web | — |

Cấu trúc trong một module (hexagonal-lite):

```
<module>/
├── <Module>Service.java        # API public của module (use case)
├── api/                        # Controller + request/response DTO (record)
├── domain/                     # Entity JPA, enum, rule nghiệp vụ thuần
└── internal/                   # Repository, adapter — module khác không được import
```

## knowledge-engine — Python package `knowledge_engine`

| Package | Trách nhiệm |
|---|---|
| `api/` | Router FastAPI: `health`, `chat`, `providers`, `documents` (xoá/reindex) |
| `providers/` | Adapter LLM/embedding/rerank: `openai_compatible`, `anthropic_chat`, `rerank`, `mock`; `factory` dựng theo `ProviderSpec` |
| `ingestion/` | `parsers` (registry theo loại tệp), `chunker`, `pipeline`, `consumer` (Redis Streams), `platform_client` |
| `retrieval/` | `sparse` (tokenizer + hashing), `vector_store` (Qdrant), `fusion` (RRF), `retriever`, `context` (neighbor expansion + đánh số nguồn) |
| `chat/` | `intent` (smalltalk), `rewrite`, `prompts`, `pipeline` (điều phối, phát event), `sse` |
| gốc | `config`, `db`, `models` (ORM), `schemas` (hợp đồng Pydantic), `security`, `logging`, `main`, `worker` |

Hai tiến trình từ cùng image: `uvicorn knowledge_engine.main:app` (API) và `python -m knowledge_engine.worker`.

## studio-web — feature-based

```
src/
├── app/            # router, providers (QueryClient, Auth), layout
├── features/
│   ├── auth/       # login, register, AuthProvider
│   ├── chat/       # ChatPage, stream client, citations
│   ├── knowledge/  # KB list/detail, upload, document status
│   ├── assistants/ # CRUD trợ lý
│   └── providers/  # CRUD provider connection, test kết nối
├── shared/
│   ├── api/        # http client (fetch + refresh), types, sse parser
│   └── ui/         # Button, Input, Card, Badge, … (Tailwind)
└── main.tsx
```

## Quy tắc giao tiếp

1. Trình duyệt **chỉ** nói chuyện với `platform-api` (qua cùng origin `/api`).
2. `platform-api` ↔ `knowledge-engine`: HTTP JSON + SSE, header `X-Service-Token`, mạng nội bộ.
3. Ingest bất đồng bộ qua **Redis Streams** (`ingestion:jobs`, consumer group `knowledge-engine`).
4. Không service nào đọc DB của service khác. `platform` DB ↔ `knowledge` DB tách biệt.
5. Hợp đồng thay đổi → cập nhật [07-api-contracts.md](07-api-contracts.md) trong cùng đợt thay đổi.
