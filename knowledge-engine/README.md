# knowledge-engine

Động cơ RAG của Tuna Chatbot: **ingest tài liệu** (parse → chunk → quét prompt injection → embed → index) và **trả lời có trích dẫn**
(hybrid retrieval dense + sparse, RRF, rerank tuỳ chọn, cổng fallback chống bịa) qua nhiều nhà cung cấp LLM.

Chỉ phục vụ `platform-api` qua API nội bộ (`X-Service-Token`). Không lưu secret, không biết người dùng.

## Stack
Python 3.14 · FastAPI · Pydantic 2 · SQLAlchemy 2.1 async + asyncpg · Alembic · Qdrant · Redis Streams ·
httpx (OpenAI-compatible) · `anthropic` SDK (Claude) · pypdf · python-docx · openpyxl · selectolax · structlog · uv

## Chạy local

```bash
cp .env.example .env
uv sync
uv run alembic upgrade head                                     # tạo bảng ở DB knowledge
uv run uvicorn knowledge_engine.main:app --port 8090 --reload   # API  → http://localhost:8090/docs
uv run python -m knowledge_engine.worker                        # worker ingest (terminal khác)
```

## Kiểm tra

```bash
uv run pytest            # ~90 unit test, offline
uv run ruff check . && uv run ruff format --check .
uv run mypy              # strict
```

## Eval chất lượng RAG

Spec: `chatbot-docs/quality/rag-evaluation.md`. Golden set ở `evals/*.yaml`, corpus ở `evals/corpus/<kb>/`.
`run`/`sweep` dùng **đúng code production** (ingestion → hybrid retrieval → `run_chat`) trong một workspace eval
riêng (id cố định), chỉ bỏ qua platform-api — cần Postgres knowledge + Qdrant đang chạy (`chatbot-infra`) và
`uv run alembic upgrade head`.

```bash
uv run python -m knowledge_engine.evals validate                 # offline: cấu trúc + snippet có nguyên văn trong corpus
uv run python -m knowledge_engine.evals run --label baseline     # mặc định Mock (không tốn tiền, kiểm tra đường ống)

# Model thật — key đọc từ biến môi trường (OPENAI_API_KEY, ANTHROPIC_API_KEY, DEEPSEEK_API_KEY, …)
uv run python -m knowledge_engine.evals run \
  --chat openai:gpt-5.4-mini --embedding openai:text-embedding-3-small --embedding-dims 1536 \
  --judge anthropic:claude-opus-5-5 --label gpt54mini --baseline evals/results/<lần-trước>.json

uv run python -m knowledge_engine.evals sweep --embedding openai:text-embedding-3-small --embedding-dims 1536
uv run python -m knowledge_engine.evals compare evals/results/a.json evals/results/b.json   # exit 2 nếu hồi quy > 2pp
```

- Model ref: `preset:model` (tách ở dấu `:` đầu tiên → `ollama:qwen3:8b` hợp lệ). Preset: `mock`, `openai`,
  `anthropic`, `deepseek`, `gemini`, `groq`, `openrouter`, `mistral`, `jina`, `cohere`, `ollama`
  (`OLLAMA_BASE_URL`), `custom` (`CUSTOM_BASE_URL`, `CUSTOM_API_KEY`).
- Kết quả: `evals/results/<thời điểm>-<kb>-<label>.{json,md}` (gitignore). Muốn giữ baseline thì copy vào
  `evals/baselines/` và commit.
- `evals/baselines/quy-che-noi-bo-mock.json` — baseline đường ống với Mock (hit@k 95%, MRR 92.5%, fallback 94%):
  dùng `--baseline` để bắt hồi quy logic retrieval/fallback; chất lượng thật cần baseline với model thật.
- Corpus chỉ index lại khi checksum đổi (hoặc `--reindex`); KB eval tách theo embedding + chunk size/overlap.
- `sweep` chỉ chạy retrieval một lần (threshold 0) rồi mô phỏng cổng fallback cho từng ngưỡng 0.15–0.5.
- Mock embedding chỉ đo được khớp từ vựng — số liệu chất lượng thật phải chạy với model thật.

## API nội bộ

| Method | Path | Mô tả |
|---|---|---|
| GET | `/health`, `/ready` | liveness / readiness (Postgres, Qdrant, Redis) |
| POST | `/internal/v1/chat/stream` | chạy pipeline RAG, trả SSE |
| POST | `/internal/v1/providers/test` | thử kết nối chat/embedding |
| POST | `/internal/v1/providers/models` | liệt kê model của provider |
| DELETE | `/internal/v1/documents/{id}` | xoá chunk + vector của tài liệu |

Worker (`python -m knowledge_engine.worker`) đọc `ingestion:jobs`: job ingest (`documentId`), và CF-23 `reembed`
(nhúng lại chunk đã lưu của kho sang model mới rồi để platform hoán đổi) / `purge_embedding` (dọn point của kho ở
collection không còn dùng). Xem `chatbot-docs/architecture/04-rag-pipeline.md` § Đổi model embedding.

Hợp đồng chi tiết: `chatbot-docs/architecture/07-api-contracts.md`.

## Cấu trúc

```
src/knowledge_engine/
├── api/          health, internal (chat, providers, documents)
├── chat/         intent, rewrite, prompts, pipeline (điều phối + event), sse
├── retrieval/    sparse, fusion (RRF), vector_store (Qdrant), retriever, context (expansion, cổng fallback)
├── ingestion/    parsers, chunker, injection (quét prompt injection, CF-41), pipeline, reembed (đổi model embedding, CF-23),
│                 platform_client, consumer (Redis Streams: job ingest / reembed / purge_embedding)
├── providers/    base (interface), openai_compatible, anthropic_chat, rerank, mock, factory
├── evals/        golden set, metrics, judge, runner, report, CLI (`python -m knowledge_engine.evals`)
├── config.py · deps.py · db.py · models.py · schemas.py · security.py · logging.py
├── main.py       FastAPI app
└── worker.py     entrypoint worker
```

## Thêm nhà cung cấp
- OpenAI-compatible (đa số): không cần code — thêm preset ở `platform-api` (`provider-catalog.json`).
- Giao thức mới: thêm adapter trong `providers/` implement `ChatModel`/`EmbeddingModel`, đăng ký ở `factory.py`,
  thêm giá trị `ProviderType` (đồng bộ enum ở platform-api), viết test với `respx`.
