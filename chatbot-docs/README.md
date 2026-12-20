# chatbot-docs

Repo tập trung **business, kiến trúc, quyết định (ADR), kế hoạch và quy ước** của hệ thống Tuna Chatbot.
Repo code chỉ giữ source + `README.md` + `CLAUDE.md`; mọi thiết kế/kế hoạch nằm ở đây.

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

| Repo | Vai trò |
|---|---|
| `platform-api` | Java/Spring Boot — API public, system of record, giữ secret |
| `knowledge-engine` | Python/FastAPI — ingest + retrieval + LLM gateway (stateless về secret) |
| `studio-web` | React — quản trị + chat |
| `chatbot-infra` | Docker Compose, env, script vận hành |
| `chatbot-docs` | Repo này |

## Trạng thái hiện tại

Milestone **M0 — Bộ khung (skeleton)** đã dựng: luồng dọc chạy được end-to-end
(đăng ký → thêm provider → tạo KB → upload → ingest → tạo trợ lý → chat stream có trích dẫn).
Xem [plan/roadmap.md](plan/roadmap.md) và [plan/backlog.md](plan/backlog.md) cho bước tiếp theo.
