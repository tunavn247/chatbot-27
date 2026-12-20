# ADR-0004 — Adapter provider tự viết, không LiteLLM/LangChain

**Trạng thái:** Accepted · 2026-12-04

## Bối cảnh
Yêu cầu tích hợp linh hoạt OpenAI, DeepSeek, Claude, Gemini… Các gateway đa năng (LiteLLM, LangChain)
có sẵn nhưng kéo theo rất nhiều phụ thuộc, đổi API thường xuyên, và che mất chi tiết quan trọng cho RAG
(usage khi stream, xử lý `refusal`, tham số bị từ chối theo model).

## Quyết định
Ba adapter nhỏ, có test riêng:
1. `OPENAI_COMPATIBLE` — gọi HTTP trực tiếp bằng `httpx` (chat stream, embeddings, models). Phần lớn nhà
   cung cấp tuân theo giao thức này → một adapter phủ hơn 15 nhà cung cấp; dễ kiểm soát header, timeout, retry.
2. `ANTHROPIC` — **SDK chính thức `anthropic`** (khuyến nghị của Anthropic; SDK tự xử lý retry, phiên bản API,
   kiểu sự kiện stream).
3. `MOCK` — chạy offline cho dev/CI.

Interface trong engine: `ChatModel.stream(messages, params) -> AsyncIterator[ChatChunk]`,
`EmbeddingModel.embed(texts) -> list[list[float]]`, `RerankModel.rerank(query, docs) -> list[(idx, score)]`.

## Hệ quả
- (+) Ít phụ thuộc, bề mặt supply-chain nhỏ, hành vi minh bạch.
- (+) Thêm nhà cung cấp OpenAI-compatible = thêm preset JSON.
- (−) Tự bảo trì adapter khi nhà cung cấp đổi API (giảm rủi ro bằng contract test với `respx`).
- (−) Tính năng riêng của từng hãng (tool use, vision) phải tự thêm khi cần.

## Phương án đã loại
- **LiteLLM**: phủ rộng nhất, nhưng nặng và thay đổi nhanh; có thể dùng *LiteLLM proxy* như một provider
  OpenAI-compatible bên ngoài nếu cần — không cần nhúng vào code.
- **Spring AI ở platform-api**: đặt LLM ở Java sẽ tách đôi logic RAG giữa 2 service.
