# Chiến lược kiểm thử

| Tầng | platform-api | knowledge-engine | studio-web |
|---|---|---|---|
| Unit (nhanh, không I/O) | JUnit 5 + AssertJ: crypto, token, rule nghiệp vụ | pytest: chunker, parser, sparse, RRF, context builder, SSE, adapter (respx) | Vitest: SSE parser, util |
| Kiến trúc | Spring Modulith `ApplicationModules.verify()` | import-linter (M1) | ESLint import rules |
| Integration | Testcontainers (Postgres 18, Redis) + MockMvc (M1) | pytest + Postgres/Qdrant container, marker `integration` (M1) | MSW (M1) |
| Contract | — | respx mock cho OpenAI-compatible/Anthropic | — |
| E2E | — | — | Playwright: đăng ký → upload → chat với provider Mock (M1) |
| Eval | — | golden set (xem rag-evaluation.md) | — |

Nguyên tắc:
- Test chạy offline mặc định; test cần hạ tầng/Internet được đánh dấu và tách lệnh.
- Provider `MOCK` là xương sống cho E2E/CI: deterministic, không tốn tiền.
- Mỗi bug fix có test tái hiện lỗi.
