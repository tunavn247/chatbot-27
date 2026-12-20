# CLAUDE.md — knowledge-engine

RAG engine (Python 3.14, FastAPI) của Tuna Chatbot. Thiết kế & kế hoạch nằm ở thư mục anh em `../chatbot-docs` (cùng monorepo, ADR-0009)
— **docs thắng code**. Đọc trước khi làm: `architecture/04-rag-pipeline.md`, `05-llm-providers.md`,
`07-api-contracts.md`. Backlog: `plan/backlog.md` (mã `CF-xx`).

## Lệnh
```bash
uv sync                       # cài đặt
uv run pytest                 # unit test offline (bắt buộc xanh trước commit)
uv run ruff check . && uv run ruff format .
uv run mypy                   # strict
uv run alembic upgrade head   # migrate DB knowledge
uv run alembic revision -m "..."   # migration mới (viết tay, không autogenerate mù)
uv run uvicorn knowledge_engine.main:app --port 8090 --reload
uv run python -m knowledge_engine.worker
uv run python -m knowledge_engine.evals validate   # golden set (offline); run/sweep/compare: README § Eval
```

## Quy tắc bất biến
- **Không naive RAG**: mọi câu hỏi đi qua intent → rewrite → hybrid (dense+sparse) → RRF → (rerank) →
  cổng fallback → expansion → generate có trích dẫn. Cổng fallback so **cosine/rerank**, không bao giờ so điểm RRF.
- Mọi truy vấn Qdrant/Postgres lọc `workspace_id` + `knowledge_base_id`.
- Không lưu dữ liệu nguồn duy nhất trong Qdrant: payload chỉ là id/filter, nội dung ở bảng `chunks`.
  (Vector không lưu ở Postgres → dựng lại Qdrant = embed lại, xem CF-27.)
- Không lưu/log API key. Secret chỉ đến qua `ProviderSpec` từ platform-api (ngoại lệ duy nhất: CLI eval đọc từ biến môi trường).
- Business logic chỉ phụ thuộc `providers/base.py`, không import SDK nhà cung cấp.
- Claude: dùng SDK `anthropic`; không gửi `temperature`; độ sâu qua `output_config.effort`.
- JSON trên dây camelCase (`CamelModel`). Đổi hợp đồng → sửa `chatbot-docs/architecture/07-api-contracts.md`.
- Thay đổi prompt/chunking/retrieval → chạy eval (`python -m knowledge_engine.evals run --baseline …`,
  xem README § Eval) và dán bảng so sánh vào PR. Hồi quy > 2 điểm % ở bất kỳ nhóm nào = không merge.
- Sửa golden set/corpus → `python -m knowledge_engine.evals validate` phải xanh.
- Commit: `type(scope): [CF-xx] summary` — xem `chatbot-docs/rules/git.md`.
