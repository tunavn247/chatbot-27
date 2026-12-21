# 02 — Yêu cầu

Mã yêu cầu dùng trong backlog/commit: `FR-xx` (chức năng), `NFR-xx` (phi chức năng).
Trạng thái: ✅ có trong skeleton M0 · 🟡 một phần · ⏳ chưa làm.

## Yêu cầu chức năng

### Tài khoản & workspace
| Mã | Yêu cầu | Trạng thái |
|---|---|---|
| FR-01 | Đăng ký, đăng nhập email/mật khẩu; access token ngắn hạn + refresh token HttpOnly cookie có rotation | ✅ |
| FR-02 | Mỗi user có workspace cá nhân khi đăng ký; mọi dữ liệu thuộc về một workspace | ✅ |
| FR-03 | Mời thành viên, vai trò OWNER / ADMIN / MEMBER (MEMBER chỉ chat) | ✅ M2 (CF-01, CF-02) |
| FR-04 | Đăng nhập SSO (OIDC: Google, Microsoft) | ⏳ M4 |

### Provider (nhà cung cấp AI)
| Mã | Yêu cầu | Trạng thái |
|---|---|---|
| FR-10 | Thêm "provider connection": chọn preset (OpenAI, Anthropic, DeepSeek, Gemini, Groq, OpenRouter, Mistral, xAI, Qwen, Ollama, Custom OpenAI-compatible, Mock) → base URL tự điền, nhập API key | ✅ |
| FR-11 | API key lưu mã hoá AES-256-GCM, chỉ hiển thị dạng che (`sk-…abcd`), không bao giờ trả về client | ✅ |
| FR-12 | Nút "Kiểm tra kết nối" (gọi thử chat hoặc embedding) và "Lấy danh sách model" từ provider | ✅ |
| FR-13 | Tách provider **chat** và provider **embedding** (DeepSeek/Claude không có embedding API) | ✅ |
| FR-14 | Fallback provider: lỗi/timeout → tự chuyển sang provider dự phòng của trợ lý | ✅ M2 (CF-13) |
| FR-15 | Hạn mức chi phí theo workspace / provider (token budget theo tháng) | 🟡 M3 (CF-16: hạn mức token theo workspace/tháng; chưa tách theo provider, chưa đếm embedding/tiêu đề) |

### Knowledge base & tài liệu
| Mã | Yêu cầu | Trạng thái |
|---|---|---|
| FR-20 | Tạo knowledge base (KB) gắn với một provider embedding + model + số chiều | ✅ |
| FR-21 | Upload PDF, DOCX, TXT, MD, HTML, CSV, XLSX (≤ 50 MB/tệp, cấu hình được) | ✅ |
| FR-22 | Ingest bất đồng bộ: `QUEUED → PROCESSING → READY / FAILED`, hiển thị số chunk, lỗi | ✅ |
| FR-23 | Chống trùng tài liệu theo SHA-256 trong cùng KB | ✅ |
| FR-24 | Xoá tài liệu → xoá chunk + vector; reindex một tài liệu | ✅ |
| FR-25 | Đổi model embedding của KB → re-embed toàn bộ (zero-downtime: collection mới rồi chuyển) | ✅ M2 (CF-23) |
| FR-26 | OCR PDF scan, parser bố cục nâng cao (Docling) | ⏳ M3 |
| FR-27 | Đồng bộ nguồn ngoài (URL/sitemap, Google Drive, Notion, crawler) | ⏳ M4 |
| FR-28 | Metadata tài liệu (loại, ngày hiệu lực, tag) và lọc theo metadata khi hỏi | ✅ M3 (CF-24) |

### Trợ lý (assistant)
| Mã | Yêu cầu | Trạng thái |
|---|---|---|
| FR-30 | Tạo trợ lý: tên, system prompt, provider chat + model, temperature, max tokens, KB gắn kèm | ✅ |
| FR-31 | Cấu hình retrieval: top_k, ngưỡng điểm, cửa sổ chunk lân cận, reranker (tuỳ chọn) | ✅ |
| FR-32 | Chế độ trả lời: `strict` (chỉ từ tài liệu, không đủ → fallback) / `balanced` (được dùng kiến thức chung, có cảnh báo) | ✅ |
| FR-33 | Câu fallback tuỳ chỉnh | ✅ |
| FR-34 | Prompt template có version, A/B | ✅ |

### Chat
| Mã | Yêu cầu | Trạng thái |
|---|---|---|
| FR-40 | Chat streaming (SSE) với trạng thái tiến trình (đang tìm tài liệu → đang trả lời) | ✅ |
| FR-41 | Hiển thị trích dẫn `[n]` → bấm xem đoạn nguồn (tên tài liệu, trang, mục) | ✅ |
| FR-42 | Hội thoại nhiều lượt: viết lại câu hỏi phụ thuộc ngữ cảnh (history-aware rewrite) | ✅ |
| FR-43 | Lưu lịch sử hội thoại, đổi tên/xoá hội thoại | ✅ M2 (CF-14: thêm tìm kiếm, xuất Markdown/JSON) |
| FR-44 | Đánh giá 👍/👎 + bình luận cho từng câu trả lời | ✅ |
| FR-45 | Dừng sinh câu trả lời giữa chừng | ✅ M1 (CF-12: huỷ upstream, lưu `CANCELLED`) |
| FR-46 | Widget nhúng + public API key cho website khác | ✅ M4 — API key + `/api/public/v1/chat` (CF-60); widget nhúng `chat-widget` theo origin (CF-61) |
| FR-47 | Kênh Zalo OA / Messenger / Telegram | ⏳ M5 |

### Quan sát & chất lượng
| Mã | Yêu cầu | Trạng thái |
|---|---|---|
| FR-50 | Ghi token in/out, model, độ trễ cho mỗi câu trả lời | ✅ |
| FR-51 | Trace chi tiết từng bước pipeline (rewrite, retrieval, rerank, generate) | ✅ M1 (CF-34) |
| FR-52 | Bộ eval (golden set) + chạy so sánh trước/sau thay đổi | ✅ M1 (CF-30 → CF-33) |
| FR-53 | Dashboard usage/chi phí theo workspace, provider, trợ lý | 🟡 M3 (CF-15: theo workspace, model, trợ lý, thành viên; chưa tách theo provider, chưa tính embedding và tiêu đề LLM) |

## Yêu cầu phi chức năng

| Mã | Yêu cầu |
|---|---|
| NFR-01 **Bảo mật** | OWASP ASVS L2 cơ bản; bcrypt/argon2 cho mật khẩu; JWT ký RS256 + JWKS (CF-44; HS256 tới M3); service-to-service bằng token nội bộ (M0) → mTLS (M4) |
| NFR-02 **Cô lập dữ liệu** | Mọi truy vấn Postgres/Qdrant lọc theo `workspace_id`; test bắt buộc cho từng endpoint |
| NFR-03 **Hiệu năng** | TTFT p95 ≤ 3 s; API CRUD p95 ≤ 200 ms; ingest song song theo worker |
| NFR-04 **Khả dụng** | Mất Qdrant → rebuild được từ bảng `chunks` (Qdrant không phải nguồn sự thật) |
| NFR-05 **Khả năng mở rộng** | `platform-api`, `knowledge-engine` stateless → scale ngang; worker scale theo hàng đợi |
| NFR-06 **Quan sát** | Log JSON có `trace_id`; OpenTelemetry (M1); health/readiness cho mọi service |
| NFR-07 **i18n** | UI tiếng Việt mặc định; câu trả lời theo ngôn ngữ câu hỏi |
| NFR-08 **Tuân thủ** | Xoá workspace → xoá toàn bộ dữ liệu (tài liệu, chunk, vector, hội thoại) |
| NFR-09 **Phụ thuộc** | Thư viện phiên bản ổn định mới nhất, pin version, cập nhật định kỳ (Renovate — M1) |
