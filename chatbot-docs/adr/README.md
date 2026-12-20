# Architecture Decision Records

Mẫu: Bối cảnh → Quyết định → Hệ quả → Phương án đã loại. Trạng thái: `Accepted` · `Superseded by ADR-xxxx`.
Muốn đổi quyết định: viết ADR mới, đánh dấu ADR cũ `Superseded`, không sửa nội dung ADR cũ.

| ADR | Tiêu đề | Trạng thái |
|---|---|---|
| [0001](0001-polyrepo-workspace.md) | Workspace nhiều repo + repo tài liệu riêng | Superseded by ADR-0009 |
| [0002](0002-java-platform-python-engine.md) | Java cho platform, Python cho RAG engine | Accepted |
| [0003](0003-qdrant-hybrid-search.md) | Qdrant + hybrid dense/sparse, Postgres là nguồn sự thật của chunk | Accepted |
| [0004](0004-provider-abstraction.md) | Adapter provider tự viết (OpenAI-compatible + Anthropic SDK), không LiteLLM/LangChain | Accepted |
| [0005](0005-secrets-handling.md) | Secret chỉ ở platform-api, engine nhận theo yêu cầu | Accepted |
| [0006](0006-async-ingestion-redis-streams.md) | Ingest bất đồng bộ qua Redis Streams | Accepted |
| [0007](0007-version-policy.md) | Chính sách phiên bản thư viện | Accepted |
| [0009](0009-monorepo-on-github.md) | Monorepo trên GitHub (CI, E2E, Renovate ở thư mục gốc) | Accepted |
