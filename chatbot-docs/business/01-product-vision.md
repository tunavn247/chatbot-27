# 01 — Tầm nhìn sản phẩm

## Vấn đề

Tổ chức và cá nhân có nhiều tài liệu (quy chế, văn bản pháp luật, tài liệu sản phẩm, SOP, hợp đồng, FAQ…)
nhưng việc tra cứu chậm và dễ sai. Chatbot LLM thông thường "bịa" khi không biết, không dẫn nguồn, và khoá
người dùng vào một nhà cung cấp AI duy nhất.

## Giải pháp

**Tuna Chatbot** — nền tảng chatbot trả lời **dựa trên tài liệu đã nạp**, luôn **trích dẫn nguồn**
(tài liệu, trang, mục), **từ chối có kiểm soát** khi tài liệu không đủ thông tin, và **không phụ thuộc
nhà cung cấp LLM** — người dùng tự mang API key của OpenAI, Claude, DeepSeek, Gemini, Groq, OpenRouter,
Mistral, xAI, Qwen, Ollama (self-host)…

## Nguyên tắc sản phẩm (không thương lượng)

1. **Đúng hơn nhanh.** Không có ngữ cảnh đủ tốt → trả `fallback_message`, không suy đoán (chế độ `strict`).
2. **Mọi câu trả lời có nguồn.** Câu khẳng định phải gắn `[n]` trỏ về đoạn tài liệu cụ thể.
3. **Trung lập nhà cung cấp.** Đổi LLM/embedding là đổi cấu hình, không đổi code.
4. **Secret không bao giờ rời server dạng rõ** về phía trình duyệt; lưu mã hoá AES-GCM.
5. **Đo được chất lượng.** Mọi thay đổi retrieval/prompt phải qua bộ eval (xem `quality/rag-evaluation.md`).

## Persona

| Persona | Mục tiêu | Tính năng cốt lõi |
|---|---|---|
| **Chủ workspace / Admin** | Dựng chatbot cho tổ chức | Thêm provider key, tạo knowledge base, upload tài liệu, cấu hình trợ lý |
| **Người dùng cuối** | Hỏi nhanh, tin được câu trả lời | Chat, xem nguồn trích dẫn, đánh giá câu trả lời |
| **Người phụ trách nội dung** | Giữ tài liệu luôn đúng | Upload phiên bản mới, xoá/reindex, xem trạng thái ingest |
| **Dev tích hợp** (M4+) | Nhúng chatbot vào web/app khác | API key công khai, widget nhúng, webhook |

## Use case chính

- Hỏi đáp quy chế nội bộ / văn bản pháp luật có trích dẫn điều khoản.
- Trợ lý hỗ trợ khách hàng dựa trên tài liệu sản phẩm, FAQ.
- Tra cứu bảng số liệu (CSV/XLSX) đơn giản.
- So sánh nhiều tài liệu (multi-hop — M3).

## Phạm vi ngoài (hiện tại)

Fine-tuning model, agent tự hành tác động hệ thống ngoài, voice, GraphRAG đầy đủ. Ghi nhận ở roadmap dài hạn.

## Chỉ số thành công (North-star & guardrail)

| Chỉ số | Mục tiêu M2 | Đo ở đâu |
|---|---|---|
| Answer accuracy (golden set) | ≥ 85% | eval runner |
| Citation precision (câu trích đúng nguồn) | ≥ 90% | eval runner |
| Unanswerable → fallback đúng | ≥ 95% | eval runner |
| Time-to-first-token p95 | ≤ 3 s | trace `chat_runs` |
| Tỷ lệ 👍 / (👍+👎) | ≥ 80% | feedback |
| Ingest 50 trang PDF | ≤ 60 s (embedding API) | ingestion status |
