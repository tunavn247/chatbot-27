# CLAUDE.md — studio-web

Web UI (React 19, Vite 8, TS 6, Tailwind 4) của Tuna Chatbot. Thiết kế ở `../chatbot-docs` — **docs thắng code**.
Hợp đồng API: `architecture/07-api-contracts.md`. Backlog: `plan/backlog.md` (mã `CF-xx`).

## Lệnh
```bash
npm run dev | npm run typecheck | npm run lint | npm test | npm run build
```
Cả 4 lệnh kiểm tra phải xanh trước commit.

## Quy tắc bất biến
- Chỉ gọi backend qua `src/lib/api/*` (đường dẫn tương đối `/api/v1/...`, cùng origin). Không hard-code host.
- Không lưu token vào localStorage/sessionStorage. Không log token/API key.
- Server state dùng TanStack Query (`lib/queries.ts` giữ query key); không tự cache bằng useState.
- Chat SSE: bỏ qua event không biết; `done.answer` là bản cuối có thẩm quyền.
- Không render HTML thô từ câu trả lời (react-markdown mặc định, không thêm rehype-raw).
- UI tiếng Việt; thông báo lỗi lấy từ `ApiError.message` (problem+json `detail`).
- TypeScript giữ 6.x cho tới khi typescript-eslint hỗ trợ 7.x.
- Commit: `type(scope): [CF-xx] summary` — xem `chatbot-docs/rules/git.md`.
