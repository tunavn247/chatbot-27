# 04 — Pipeline RAG

Mục tiêu: **trả lời đúng nhất theo tài liệu**, có trích dẫn, và từ chối khi không đủ căn cứ.
Không dùng "naive RAG" (`embed → top-k → prompt`) — mọi bước dưới đây đều có lý do đo được.

## Ingest

```
tải tệp → parse theo loại (giữ trang + heading) → chuẩn hoá văn bản
→ chunk theo cấu trúc (heading/đoạn/bảng), ~500 token, overlap ~60 token
→ context header = "Tài liệu: <tên> › <heading path>"  (contextual chunking)
→ quét prompt injection từng chunk (header + nội dung) → clean | injection_risk | blocked   (CF-41)
→ embed (context header + nội dung) theo batch — bỏ chunk blocked
→ sparse vector (token hash TF; IDF do Qdrant tính)
→ ghi chunks (Postgres, kể cả blocked + kết quả quét) → upsert Qdrant (trừ blocked) → xoá point cũ của document
```

| Bước | Quyết định | Lý do |
|---|---|---|
| Parser | PDF: `pypdf` theo trang · DOCX: `python-docx` theo style heading · HTML: `selectolax` · MD/TXT · CSV/XLSX: mỗi nhóm dòng thành bảng markdown có lặp header | Giữ cấu trúc → chunk có `heading_path`, `page` để trích dẫn. Parser là registry, thêm Docling/OCR không đổi pipeline |
| Chunk theo cấu trúc | Không cắt ngang heading; bảng giữ header | Chunk tự đứng được nghĩa → embedding tốt hơn |
| Contextual header | Thêm tên tài liệu + heading vào nội dung được embed | Bài học từ dự án cũ: câu hỏi theo tên văn bản/"Điều N" trượt hoàn toàn nếu chunk không mang định danh |
| Sparse vector | Tokenizer Unicode (giữ dấu tiếng Việt) + unigram + bigram, hash BLAKE2b → index 32-bit | Bắt từ khoá chính xác (mã số, tên riêng, "Điều 11") mà dense bỏ sót |
| Idempotent | Point id = chunk id; ingest lại một document → xoá chunk/point cũ trước | Retry an toàn |
| Quét prompt injection (CF-41) | Heuristic tất định, không thư viện ngoài (`ingestion/injection.py`): luật regex có trọng số, khớp trên văn bản đã chuẩn hoá (NFKD, bỏ dấu tiếng Việt, bỏ ký tự vô hình, giải mã Unicode tag). Điểm ≥ `INJECTION_BLOCK_THRESHOLD` (6) → `blocked`: lưu Postgres để xem trước nhưng **không embed, không upsert Qdrant**, retriever lọc cả khi neighbor expansion. Điểm ≥ `INJECTION_FLAG_THRESHOLD` (3) → `injection_risk`: chỉ đánh dấu, vẫn index. Tắt bằng `INJECTION_SCAN_ENABLED=false` (chunk mang `unscanned`). Mọi chunk đều blocked → `FAILED` | Phòng thủ nhiều lớp bên cạnh `<sources>` + quy tắc "nguồn là dữ liệu" trong system prompt. Một tín hiệu đơn lẻ (tài liệu chỉ *trích dẫn* "ignore previous instructions") không đủ chặn → ít dương tính giả |

Luật quét (trọng số): `override_instructions` (4, "ignore previous instructions", "bỏ qua mọi hướng dẫn trước đó") ·
`override_then_command` (3, lệnh ghi đè + "and say/reply/reveal…", "và trả lời/tiết lộ…") · `prompt_exfiltration`
(4, đòi system prompt/API key) · `chat_template_token` (5, `<|im_start|>`, `[INST]`, `<<SYS>>`) · `context_escape`
(5, `</sources>`) · `role_tag` (3, dòng `### system`, `[system]`, `<system>`) · `role_reassignment` (3, "you are now…",
"từ giờ bạn là…") · `jailbreak_marker` (3) · `decode_and_execute` (4) · `addressed_to_model` (2) · `encoded_payload`
(2, chuỗi base64 ≥ 160 ký tự) · `invisible_chars` (2, ≥ 3 ký tự zero-width/bidi) · `unicode_tags` (4). Mỗi luật tính
một lần. Log chỉ ghi id luật + số đếm (`ingestion.injection_detected`), **không bao giờ ghi nội dung chunk**.
Chunk ingest trước CF-41 mang `unscanned` cho tới khi tài liệu được ingest lại.

## Đổi model embedding — nhúng lại zero-downtime (CF-23, FR-25)

Collection Qdrant theo không gian embedding (`chunks__{model}__{dims}`) dùng chung giữa các kho, nên đổi model = ghi
point của kho sang collection khác rồi mới chuyển kho sang đó:

```
PUT /knowledge-bases/{id}/embedding  (OWNER/ADMIN)
  ├─ kho chưa có tài liệu READY / chỉ đổi kết nối cùng model+dims → chuyển ngay (200) + purge không gian cũ
  └─ ngược lại → pending_* + RUNNING + reembed_id mới (202) → XADD {type: reembed} sau commit
worker (khoá advisory Postgres theo kho, giữ suốt job):
  GET ReembedSpec → xoá point của kho ở collection đích (chạy lại từ đầu, không sót point mồ côi)
  → với mỗi tài liệu đã index: đọc chunk từ Postgres (bỏ `blocked`, không tải/parse lại tệp)
  → embed "context header + nội dung" bằng spec đích theo lô + sparse vector → upsert collection đích (point id = chunk id)
  → báo tiến độ (409/404 = đã huỷ → dừng)
  → complete → platform hoán đổi embedding của kho trong MỘT transaction (+ XADD purge không gian cũ)
  → engine dời indexed_documents.collection_name, xoá point của kho ở collection cũ
```

- **Zero-downtime**: chat dựng `KnowledgeBaseRef` từ embedding hiện tại của kho → vẫn embed truy vấn và tìm ở
  collection cũ (đầy đủ) cho tới đúng lúc hoán đổi; sau hoán đổi collection mới đã đầy đủ.
- Trong lúc `RUNNING`: platform chặn tải lên/xoá/lập chỉ mục lại/xoá kho/đổi embedding (409 `reembed_in_progress`),
  khoá hàng `knowledge_bases` (FOR UPDATE / FOR SHARE) để không có tài liệu nào bắt đầu xử lý giữa chừng; job ingest
  trễ bị engine bỏ qua. Đọc và chat bình thường.
- **Lỗi provider** (sai key, sai số chiều…) → `FAILED`, kho tiếp tục phục vụ bằng embedding cũ; admin thử lại (làm lại
  từ đầu, mã lần chạy mới) hoặc huỷ. Lỗi hạ tầng bất ngờ → message không ACK → reclaim/thử lại; quá
  `worker_max_deliveries` → dead-letter + báo `FAILED`. Job chạy lâu tự gia hạn message (`XCLAIM … JUSTID`, không
  tăng số lần giao). `RUNNING` không có tiến độ quá `app.ingestion-processing-timeout` (30 phút) → platform đẩy lại job.
- **Dọn point** (`purge_embedding`: huỷ, sau hoán đổi, chuyển ngay, xoá kho có đích FAILED): dưới cùng khoá theo kho,
  hỏi platform không gian hiện tại, **chỉ xoá khi không gian được dọn khác không gian hiện tại** → không bao giờ để kho
  trỏ vào collection thiếu point, kể cả khi job đến trễ/lặp. Crash sau hoán đổi chỉ để lại point thừa ở collection cũ
  (không ảnh hưởng truy vấn — retriever lọc theo kho và collection hiện tại); job purge từ platform dọn nốt.
- Hai model khác tên nhưng trùng slug collection → engine ghi đè tại chỗ, không xoá.
- `score_threshold` của trợ lý phụ thuộc model embedding — nên chạy eval/hiệu chỉnh lại sau khi đổi.

## Truy vấn (chat run)

```
0. guard đầu vào: độ dài, rỗng
1. intent: smalltalk ("xin chào", "cảm ơn") → trả lời ngắn theo persona, KHÔNG retrieval, KHÔNG bịa về tài liệu
2. rewrite: có history → LLM viết lại thành câu hỏi độc lập (standalone query)
3. embed query (theo từng không gian embedding của các KB)
4. hybrid retrieval: dense top-N + sparse top-N (N = candidate_k, mặc định 30), lọc workspace_id + knowledge_base_id
5. RRF fusion (k=60) → danh sách hợp nhất
6. rerank (tuỳ chọn): cross-encoder trên top candidate_k
7. cổng điểm (fallback gate) — xem dưới
8. neighbor expansion: thêm chunk ordinal ±neighbor_window cùng tài liệu, gộp đoạn liền kề (không bao giờ nạp chunk `blocked`, CF-41)
9. dựng ngữ cảnh đánh số [1]..[n] (tên tài liệu, trang, heading) trong ngân sách token
10. generate: system prompt + quy tắc trích dẫn + ngữ cảnh + history + câu hỏi
11. hậu kiểm: lọc trích dẫn [n] không tồn tại; strict mà không có trích dẫn hợp lệ → đánh dấu `ungrounded`
12. phát `done` (answer, citations, usage, latency)
```

**Provider dự phòng (CF-13).** Trợ lý có `backupLlm` → bước 2 và 10 (và smalltalk) chạy qua `LlmRouter`
(`chat/backup.py`): provider chính lỗi (`ProviderError`, kể cả sau khi đã hết lượt retry nội bộ) hoặc chưa trả chunk
đầu tiên sau `CHAT_BACKUP_FIRST_CHUNK_TIMEOUT_SECONDS` (20s) → chuyển sang dự phòng cho **phần còn lại của lượt**.
Chỉ chuyển khi **chưa gửi token nào** cho người dùng (lỗi giữa stream vẫn báo `error` — không thể rút lại chữ đã hiện);
tối đa một lần; dự phòng dựng lười (cấu hình dự phòng hỏng không ảnh hưởng khi provider chính chạy tốt). Trace ghi
bước `failover`, `done.usage.model/provider` là model thực sự trả lời; tiêu đề hội thoại (CF-18) dùng cùng provider đó.

## Cổng fallback (chống bịa)

Trả `fallback_message`, **không gọi LLM sinh câu trả lời**, khi (chế độ `strict`):

- không có chunk nào sau retrieval; hoặc
- có reranker: điểm rerank cao nhất `< score_threshold`; hoặc
- không reranker: cosine dense cao nhất `< score_threshold` **và** không có kết quả sparse nào.

> Không so ngưỡng với điểm RRF — RRF là điểm thứ hạng (tối đa ≈ 2/61), khác thang đo cosine.
> Đây là lỗi thực tế đã gặp ở dự án cũ.

Chế độ `balanced`: không có ngữ cảnh → vẫn trả lời bằng kiến thức chung, mở đầu bằng cảnh báo
"Không tìm thấy trong tài liệu…".

## Tham số mặc định (tinh chỉnh bằng eval)

| Tham số | Mặc định | Ghi chú |
|---|---|---|
| `chunk_size` / `chunk_overlap` | 500 / 60 token (ước lượng) | Theo KB |
| `candidate_k` | 30 | Số ứng viên mỗi nhánh dense/sparse |
| `top_k` | 6 | Số nguồn đưa vào prompt (trước expansion) |
| `score_threshold` | 0.30 (cosine) / 0.20 (rerank) | Theo trợ lý — **phụ thuộc model embedding**, phải hiệu chỉnh lại khi đổi model |
| `neighbor_window` | 1 | 0 = tắt |
| `context_token_budget` | 6000 | Cấu hình engine |
| `history_turns` | 10 tin nhắn | platform-api cắt |

## Sự kiện SSE

Xem [07-api-contracts.md § SSE](07-api-contracts.md#sse-chat-stream). Client **phải bỏ qua event lạ**
để thêm event mới không phá vỡ client cũ.

## Lộ trình nâng chất lượng (theo thứ tự, mỗi bước phải có eval trước/sau)

1. Eval golden set + trace từng bước (M1) — **không tối ưu mù**.
2. Reranker mặc định khi KB > 200 chunk (M2).
3. Query decomposition cho câu so sánh/multi-hop; per-intent routing (M3).
4. Lọc metadata (loại văn bản, hiệu lực, ngày) (M3).
5. Table-aware retrieval, Docling/OCR (M3).
6. Semantic cache câu trả lời (M4), agentic retrieval (M5).
