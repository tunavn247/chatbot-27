# 04 — Thuật ngữ

| Thuật ngữ | Nghĩa trong dự án |
|---|---|
| **Workspace** | Đơn vị cô lập dữ liệu (tenant). Mọi bản ghi nghiệp vụ có `workspace_id`. |
| **Provider connection** | Một cấu hình kết nối tới nhà cung cấp AI: loại giao thức, base URL, API key (mã hoá). |
| **Provider type** | Giao thức adapter: `OPENAI_COMPATIBLE`, `ANTHROPIC`, `MOCK`. Phần lớn nhà cung cấp dùng `OPENAI_COMPATIBLE`. |
| **Preset** | Mẫu điền sẵn cho một nhà cung cấp cụ thể (OpenAI, DeepSeek, Groq…): base URL + model gợi ý. |
| **Knowledge base (KB)** | Tập tài liệu dùng chung một model embedding. Một trợ lý gắn nhiều KB. |
| **Document** | Một tệp đã upload vào KB. Trạng thái ingest: `QUEUED`, `PROCESSING`, `READY`, `FAILED`. |
| **Chunk** | Đoạn tài liệu sau khi cắt (~500 token), có `heading_path`, `page`, `ordinal`. Lưu ở Postgres (`knowledge` DB). |
| **Embedding collection** | Collection Qdrant theo *không gian embedding* (model + số chiều). Nhiều KB cùng model dùng chung, lọc bằng payload. |
| **Dense / Sparse retrieval** | Tìm theo vector ngữ nghĩa / theo từ khoá (BM25-style, IDF tính phía Qdrant). |
| **RRF** | Reciprocal Rank Fusion — gộp nhiều danh sách xếp hạng: `score = Σ 1/(k + rank)`. |
| **Rerank** | Chấm lại độ liên quan (query, chunk) bằng cross-encoder (Cohere/Jina/Voyage…). |
| **Neighbor expansion** | Lấy thêm chunk liền trước/sau của chunk trúng để đủ ngữ cảnh. |
| **Fallback** | Trả câu từ chối cấu hình sẵn khi không có ngữ cảnh đủ tin cậy. |
| **Answer mode** | `strict`: chỉ trả lời từ tài liệu. `balanced`: được dùng kiến thức chung kèm cảnh báo. |
| **Chat run** | Một lần chạy pipeline cho một câu hỏi; có `run_id` để trace. |
| **Service token** | Bí mật dùng chung giữa `platform-api` và `knowledge-engine` cho API `/internal/**`. |
| **Golden set** | Bộ câu hỏi + đáp án/nguồn chuẩn dùng để đo chất lượng RAG. |
