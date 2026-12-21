# chat-widget

Widget chat nhúng website cho Tuna Chatbot (CF-61). Khách truy cập website hỏi một trợ lý ngay trên trang, không cần
tài khoản. Một thẻ `<script>`:

```html
<script src="https://<studio>/widget/widget.js" data-widget-key="tcbw_…" async></script>
```

Lấy mã ở Studio → **API & tích hợp → Widget nhúng website**. Khoá `tcbw_…` là **công khai**; chỉ các origin trong
danh sách của widget gọi được API (platform-api kiểm tra header `Origin`, trả CORS đúng origin đó).

| Thuộc tính | Ý nghĩa |
|---|---|
| `data-widget-key` | Khoá công khai của widget (bắt buộc) |
| `data-api-origin` | Origin của API — mặc định là origin tải `widget.js` (Studio) |

## Cấu trúc

| Tệp | Vai trò |
|---|---|
| `src/main.ts` | Đọc thuộc tính thẻ script, khởi động widget |
| `src/widget.ts` | `ChatWidget`: nút mở, khung chat trong Shadow DOM, phiên khách, gửi câu hỏi, khôi phục hội thoại |
| `src/api.ts` | Gọi `/api/public/v1/widgets/{key}/config · sessions · chat · conversations/{id}/messages` |
| `src/sse.ts` | Đọc stream SSE (giống studio-web) |
| `src/markdown.ts` | Markdown tối giản → DOM (không HTML thô) |
| `src/storage.ts` | Visitor token + hội thoại trong localStorage, an toàn khi storage bị chặn |

## Chạy & kiểm tra

```bash
npm install
npm run typecheck && npm run lint && npm test && npm run build   # → dist/widget/widget.js
```

Thử thật: dựng stack (`chatbot-infra`, profile `app`), tạo widget với origin `http://localhost:8089`, thay khoá trong
`demo/index.html` rồi `python -m http.server 8089 --directory demo`. Trang demo cố tình có CSS "hung hăng" để kiểm tra
Shadow DOM cách ly style.

## Triển khai

Image Caddy (`Dockerfile`) phục vụ `/widget/widget.js` (cache 5 phút, `Cross-Origin-Resource-Policy: cross-origin`).
Không publish cổng: studio-web chuyển `/widget/*` tới container `chat-widget`, nên widget.js và API cùng origin.
CI: `.github/workflows/ci-chat-widget.yml` → image `ghcr.io/<owner>/chat-widget`.
