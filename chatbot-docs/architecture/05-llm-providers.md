# 05 — Tích hợp nhà cung cấp LLM

## Mô hình

```
ProviderConnection (platform-api, mã hoá key)
  └─ ProviderSpec {type, base_url, api_key, extra_headers}   ← gửi nội bộ tới engine khi cần
        └─ factory (engine) → ChatModel | EmbeddingModel | RerankModel
```

Chỉ có **3 loại adapter** nhưng phủ gần như mọi nhà cung cấp:

| `type` | Adapter | Nhà cung cấp dùng được |
|---|---|---|
| `OPENAI_COMPATIBLE` | `httpx` trực tiếp tới `/chat/completions`, `/embeddings`, `/models` | OpenAI, DeepSeek, Google Gemini (endpoint OpenAI-compatible), Groq, OpenRouter, Mistral, xAI, Qwen (DashScope), Together, Fireworks, Perplexity, Azure OpenAI (v1), Ollama, vLLM, LM Studio, LiteLLM proxy… |
| `ANTHROPIC` | SDK chính thức `anthropic` (Messages API, streaming) | Claude (Anthropic API) |
| `MOCK` | Không gọi mạng: embedding băm, LLM trích câu từ ngữ cảnh | Dev/test, CI, demo không có key |

Vì sao không dùng LiteLLM/LangChain: [ADR-0004](../adr/0004-provider-abstraction.md).

## Preset (catalog)

`platform-api` phục vụ `GET /api/v1/provider-catalog` (file `provider-catalog.json` trong resources).
Mỗi preset: `id`, `label`, `type`, `baseUrl`, `supportsChat`, `supportsEmbedding`, `suggestedChatModels`,
`suggestedEmbeddingModels`, `docsUrl`. Model gợi ý chỉ để điền nhanh — **nguồn đúng là nút
"Lấy danh sách model"** (gọi `/models` của provider), vì danh sách model thay đổi liên tục.

Thêm nhà cung cấp OpenAI-compatible mới = thêm một preset JSON, **không cần code**.
Thêm giao thức mới (ví dụ Bedrock, Vertex native) = thêm adapter trong `knowledge_engine/providers/`
+ một giá trị enum `type`.

## Ghi chú theo nhà cung cấp

| Nhà cung cấp | Lưu ý |
|---|---|
| **Anthropic (Claude)** | Không có embedding API → KB cần provider embedding khác. API hiện hành **từ chối `temperature`** trên mọi model → adapter không gửi tham số này. Model mới (Opus 5.5…) luôn bật thinking; độ sâu điều khiển bằng `output_config.effort` (tuỳ chọn `reasoningEffort` của trợ lý). Bật server-side refusal fallback (`fallbacks: "default"`) cho các model hỗ trợ; `stop_reason = refusal` → trả fallback message |
| **DeepSeek** | Không có embedding. `deepseek-reasoner` trả `reasoning_content` — adapter bỏ qua, chỉ stream `content` |
| **OpenAI** | Model reasoning có thể không nhận `temperature` → để trống trong cấu hình trợ lý. Gửi `stream_options.include_usage` để lấy token usage khi stream |
| **Gemini** | Dùng base URL `https://generativelanguage.googleapis.com/v1beta/openai` (OpenAI-compatible), có embedding |
| **Ollama** | Base URL `http://host.docker.internal:11434/v1`, API key để trống; embedding `bge-m3` (1024 chiều) tốt cho tiếng Việt |
| **OpenRouter** | Có thể thêm header `HTTP-Referer`, `X-Title` qua `extraHeaders` |

## Xử lý lỗi & retry

- Lỗi 429/5xx/timeout → retry 2 lần, backoff mũ có jitter (`tenacity`); 4xx khác → không retry.
- Lỗi chuẩn hoá thành `ProviderError(code, message, retryable)` → SSE `error` với `code`
  (`provider_auth`, `provider_rate_limit`, `provider_unavailable`, `provider_bad_request`).
- Không log API key; log `provider_type`, `base_url` host, `model`, độ trễ, token.

## Lựa chọn model gợi ý (khởi điểm, cần eval)

| Mục đích | Gợi ý |
|---|---|
| Chat chất lượng cao | `claude-opus-5-5` (Anthropic), model flagship của OpenAI |
| Chat tiết kiệm | `deepseek-chat`, `claude-haiku-5-5`, model mini của OpenAI, Groq |
| Embedding đa ngữ (có tiếng Việt) | `text-embedding-3-small/large` (OpenAI), `gemini-embedding-001`, `bge-m3` (Ollama, self-host) |
| Rerank | Cohere `rerank-v3.5`, Jina `jina-reranker-v2-base-multilingual` |
