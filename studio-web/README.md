# studio-web

Giao diện web của Tuna Chatbot (tiếng Việt): quản lý **nhà cung cấp AI**, **kho tài liệu**, **trợ lý** và
**trò chuyện** có trích dẫn nguồn theo thời gian thực.

## Stack
React 19 · Vite 8 · TypeScript 6 · Tailwind CSS 4 · TanStack Query 5 · React Router 8 · react-markdown + GFM ·
zod 4 · lucide-react · Vitest 5 · ESLint 10 · Caddy 2 (production)

> TypeScript giữ ở 6.x vì `typescript-eslint` chưa hỗ trợ TS 7 (xem ADR-0007).

## Chạy local

```bash
npm install
npm run dev            # http://localhost:5173 — /api được proxy tới http://localhost:8080 (platform-api)
```
Đổi đích proxy: `PLATFORM_API_URL=http://host:8080 npm run dev`.

## Kiểm tra

```bash
npm run typecheck
npm run lint
npm test               # parser SSE, trích dẫn, API client (refresh single-flight)…
npm run build
```

## Thiết kế chính
- **Access token chỉ trong bộ nhớ** (không localStorage). Phiên khôi phục bằng cookie HttpOnly `refresh_token`
  (`POST /api/v1/auth/refresh`), làm mới chủ động ở ~80% TTL. Nhiều request 401 cùng lúc ⇒ **một** lần refresh.
- **Chat SSE qua `fetch`** (cần POST + header Authorization nên không dùng `EventSource`). Parser SSE tự viết,
  chịu được chunk cắt giữa dòng/ký tự UTF-8. Event lạ bị bỏ qua. `done.answer` thay thế nội dung đã stream.
- Trích dẫn `[n]` trong câu trả lời → chip bấm được, làm nổi nguồn tương ứng ở panel phải.
- Markdown render an toàn (không HTML thô), link ngoài `rel=noopener`.
- Production: Caddy phục vụ `dist/` và proxy `/api` → `platform-api:8080` cùng origin (cookie SameSite=Strict),
  `flush_interval -1` cho SSE, CSP + security headers.

## Cấu trúc
```
src/
  lib/api/        client (ApiError, refresh), endpoints, types (DTO)
  lib/            sse.ts, chat-stream.ts, citations.ts, format.ts, queries.ts
  auth/           AuthProvider + useAuth
  components/     ui.tsx (primitive), Layout, chat/ (AnswerMarkdown, SourcesPanel)
  pages/          Login, Chat, KnowledgeBases, KnowledgeBaseDetail, Assistants, Providers, Usage (CF-15)
```
