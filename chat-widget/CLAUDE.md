# CLAUDE.md — chat-widget

Widget chat nhúng website (CF-61): một tệp `widget.js` (IIFE, không phụ thuộc) chạy trong trang của **khách hàng**.
Thiết kế ở `../chatbot-docs` — **docs thắng code**. Hợp đồng: `architecture/07-api-contracts.md` mục "Widget nhúng".

## Lệnh
```bash
npm run dev | npm run typecheck | npm run lint | npm test | npm run build
```
Cả 4 lệnh kiểm tra phải xanh trước commit.

## Quy tắc bất biến
- Chạy trên trang lạ: mọi UI nằm trong **Shadow DOM**; không đụng biến toàn cục, style hay DOM của trang chủ ngoài phần
  tử host `#tuna-chat-widget`.
- Không bao giờ `innerHTML`/`outerHTML`/`insertAdjacentHTML` (eslint chặn). Câu trả lời dựng bằng DOM API + `textContent`;
  link chỉ `http(s)`, mở `rel="noopener noreferrer"`.
- Chỉ gọi `/api/public/v1/widgets/{publicKey}/**`, `credentials: 'omit'` — không cookie Studio, không token người dùng.
- localStorage chỉ giữ visitor token + id hội thoại của khách (khoá `tuna-chat-widget:<publicKey>`); bị chặn storage
  vẫn phải chạy (mất lịch sử khi tải lại là chấp nhận được).
- Chat SSE: bỏ qua event không biết; `done.answer` là bản cuối có thẩm quyền. 401 ⇒ xin phiên mới rồi thử lại **một** lần.
- Giữ bundle nhỏ (hiện ~17 kB, gzip ~6 kB): không thêm thư viện runtime.
- TypeScript giữ 6.x cho tới khi typescript-eslint hỗ trợ 7.x.
- Commit: `type(scope): [CF-xx] summary` — xem `chatbot-docs/rules/git.md`.
