# chatbot-docs

Thư mục tập trung **business, kiến trúc, quyết định (ADR), kế hoạch và quy ước** của hệ thống Tuna Chatbot.
Thư mục code chỉ giữ source + `README.md` + `CLAUDE.md`; mọi thiết kế/kế hoạch nằm ở đây.

> Quy tắc vàng: **code mâu thuẫn docs → docs đúng**. Muốn làm khác docs → sửa docs trước (hoặc cùng PR),
> ghi lý do vào ADR mới.

## Mục lục

| Thư mục | Nội dung | Đọc khi |
|---|---|---|
| [business/](business/) | Tầm nhìn sản phẩm, persona, yêu cầu chức năng/phi chức năng, mô hình chi phí, thuật ngữ | Bắt đầu dự án, viết tính năng mới |
| [architecture/](architecture/) | Tổng quan, ranh giới service, dữ liệu, pipeline RAG, provider LLM, bảo mật, hợp đồng API | Trước khi code bất kỳ service nào |
| [adr/](adr/) | Architecture Decision Records — vì sao chọn như vậy | Khi muốn đổi một quyết định |
| [plan/](plan/) | Roadmap theo milestone, backlog (epic → task), definition of done | Lập kế hoạch sprint, chọn việc tiếp theo |
| [quality/](quality/) | Chiến lược test, đánh giá chất lượng RAG (eval) | Trước khi tối ưu retrieval/prompt |
| [operations/](operations/) | Chạy local, triển khai, quan sát (observability), backup | Vận hành |
| [rules/](rules/) | Quy ước git/commit, quy ước code từng service | Trước khi commit |

## Bản đồ repo

Một repo GitHub duy nhất (monorepo, [ADR-0009](adr/0009-monorepo-on-github.md) — thay ADR-0001). CI, E2E và
`renovate.json` nằm ở thư mục gốc.

| Thư mục | Vai trò | CI (`.github/workflows/`) |
|---|---|---|
| `platform-api/` | Java/Spring Boot — API public, system of record, giữ secret | `ci-platform-api.yml` → image `ghcr.io/<owner>/platform-api` |
| `knowledge-engine/` | Python/FastAPI — ingest + retrieval + LLM gateway (stateless về secret) | `ci-knowledge-engine.yml` → image `ghcr.io/<owner>/knowledge-engine` |
| `studio-web/` | React — quản trị + chat | `ci-studio-web.yml` → image `ghcr.io/<owner>/studio-web` |
| `chat-widget/` | TS — widget chat nhúng website (`widget.js`) | `ci-chat-widget.yml` → image `ghcr.io/<owner>/chat-widget` |
| `chatbot-infra/` | Docker Compose, env, script vận hành | `e2e.yml` (compose + smoke test, mỗi PR + hằng đêm) |
| `chatbot-docs/` | Thư mục này | — |

## Trạng thái hiện tại

Milestone **M0 — Bộ khung (skeleton)** đã dựng: luồng dọc chạy được end-to-end
(đăng ký → thêm provider → tạo KB → upload → ingest → tạo trợ lý → chat stream có trích dẫn).
Xem [plan/roadmap.md](plan/roadmap.md) và [plan/backlog.md](plan/backlog.md) cho bước tiếp theo.
