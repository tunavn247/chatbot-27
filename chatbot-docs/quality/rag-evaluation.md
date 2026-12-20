# Đánh giá chất lượng RAG

"Trả lời đúng nhất theo tài liệu" phải **đo được**. Không tối ưu retrieval/prompt khi chưa có eval (M1).

## Golden set

Tệp YAML trong `knowledge-engine/evals/<kb-slug>.yaml`, corpus đi kèm ở `evals/corpus/<kb-slug>/`
(trường `corpus`, đường dẫn tương đối với tệp YAML). Bộ mẫu đầu tiên: `quy-che-noi-bo.yaml` — 50 câu trên 3 văn bản
giả định (quy chế nhân sự, công tác phí, bảo mật thông tin).

```yaml
knowledge_base: quy-che-noi-bo
corpus: corpus/quy-che-noi-bo
cases:
  - id: A-001
    group: fact_lookup            # fact_lookup · definition · numeric · multi_hop · comparison · follow_up · unanswerable · smalltalk
    question: "Thời gian thử việc tối đa với vị trí kỹ sư là bao lâu?"
    expected_answer: "Tối đa 60 ngày."
    expected_documents: ["quy-che-nhan-su-2026.pdf"]
    expected_snippets: ["không quá 60 ngày"]
    expect_fallback: false
  - id: U-001
    group: unanswerable
    question: "Công ty có phụ cấp gửi xe không?"
    expect_fallback: true
  - id: H-001
    group: follow_up
    history:                      # phải kết thúc bằng lượt assistant
      - {role: user, content: "Thử việc với kỹ sư bao lâu?"}
      - {role: assistant, content: "Không quá 60 ngày [1]."}
    question: "Còn các vị trí khác thì sao?"
    expected_answer: "Không quá 30 ngày."
    expected_documents: ["quy-che-nhan-su.md"]
    expected_snippets: ["không quá 30 ngày đối với các vị trí còn lại"]
```

Ràng buộc (kiểm bằng `python -m knowledge_engine.evals validate`, chạy offline):
- `expected_snippets` phải có **nguyên văn** trong `expected_documents` sau khi qua parser ingestion
  (so khớp sau chuẩn hoá NFC + chữ thường + gộp khoảng trắng). Snippet ngắn, đúng đoạn chứa đáp án.
- Câu có đáp án cần `expected_answer`, `expected_documents`, `expected_snippets`; `unanswerable` bắt buộc
  `expect_fallback: true` và không có snippet; `follow_up` bắt buộc `history`.
- id không trùng; ≥ 50 câu; tỷ lệ nhóm lệch mục tiêu quá 5 điểm → cảnh báo.

Phân bổ tối thiểu 50 câu: 40% tra cứu sự kiện, 15% số liệu/bảng, 15% đa bước/so sánh,
10% hội thoại nối tiếp, **15% không trả lời được**, 5% smalltalk.

## Chỉ số

| Nhóm | Chỉ số | Cách tính |
|---|---|---|
| Retrieval | `hit@k` | có `expected_snippet` trong top-k nguồn |
| Retrieval | `doc_hit@k` | có `expected_document` trong top-k |
| Retrieval | `MRR` | 1/rank của nguồn đúng đầu tiên |
| Retrieval | `snippet_recall` | tỷ lệ `expected_snippets` xuất hiện trong top-k (quan trọng với câu đa bước) |
| Hành vi | `fallback_accuracy` | `expect_fallback` khớp `status == FALLBACK` |
| Câu trả lời | `correctness` | LLM-judge so với `expected_answer` (0/0.5/1) |
| Câu trả lời | `faithfulness` | LLM-judge: mọi khẳng định có trong nguồn được trích |
| Trích dẫn | `citation_precision` | tỷ lệ `[n]` trỏ tới đoạn chứa một `expected_snippet` |
| Vận hành | `ttft_p95`, `latency_p95`, `tokens/câu` | từ trace |

Chi tiết cách tính:
- "Nguồn" = passage đánh số `[n]` gửi cho LLM (sau neighbor expansion); so khớp trên **toàn văn** passage,
  không phải `snippet` 280 ký tự hiển thị ở UI. k = `topK` của cấu hình chạy.
- Chỉ số retrieval chỉ tính trên câu có `expected_snippets`; `unanswerable`/`smalltalk` chỉ đóng góp
  `fallback_accuracy` (smalltalk kỳ vọng `COMPLETED`). Câu bị `ERROR` tính là sai fallback.
- Judge: câu có đáp án mà bot trả `FALLBACK` → correctness 0, không gọi judge. Judge nhận câu hỏi, đáp án chuẩn,
  câu trả lời và **chỉ các nguồn được trích dẫn**; trả JSON, correctness làm tròn về 0/0.5/1.
- Latency/TTFT đo phía runner (gồm rewrite + retrieval), là p95 nearest-rank.

## Chạy

```bash
cd knowledge-engine
uv run python -m knowledge_engine.evals validate
uv run python -m knowledge_engine.evals run --chat openai:gpt-5.4-mini \
  --embedding openai:text-embedding-3-small --embedding-dims 1536 --judge anthropic:claude-opus-5-5 \
  --label pr-123 --baseline evals/baselines/<baseline>.json      # exit 2 nếu hồi quy > 2pp
uv run python -m knowledge_engine.evals sweep ...                 # quét score_threshold
uv run python -m knowledge_engine.evals compare base.json head.json
```

`run`/`sweep` gọi đúng code production (ingestion, `HybridRetriever`, `run_chat`) trên một workspace eval riêng,
cần Postgres knowledge + Qdrant. Kết quả ghi `evals/results/*.json|md`. Chi tiết tham số: README knowledge-engine.

`sweep` retrieval mỗi câu **một lần** với ngưỡng 0, rồi mô phỏng lại cổng fallback (`decide_fallback`) cho từng
ngưỡng từ điểm cosine/rerank/lexical đã ghi — rẻ và tất định. Đề xuất ngưỡng có `balanced` cao nhất
(trung bình của tỷ lệ chặn đúng câu `unanswerable` và tỷ lệ câu có đáp án vẫn lấy được snippet đúng).

## Quy tắc

- Mọi PR đổi chunking/retrieval/prompt/model: chạy eval, **không hồi quy** quá 2 điểm % ở bất kỳ nhóm nào.
- Đổi model embedding/reranker → hiệu chỉnh lại `score_threshold` (quét 0.15–0.5, chọn điểm cân bằng
  `fallback_accuracy` nhóm unanswerable và `hit@k` nhóm còn lại).
- Feedback 👎 từ production → review hàng tuần → bổ sung vào golden set.
- LLM-judge dùng model khác với model sinh câu trả lời để giảm thiên lệch.
