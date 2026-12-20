# Definition of Done & quy trình làm việc

## Quy trình một task

1. Chọn task trong [backlog.md](backlog.md), đổi status → `doing`.
2. Task M/L: viết `plan/tasks/CF-xx-<slug>.md` (bối cảnh · thiết kế · tiêu chí chấp nhận · test) → review.
3. Đổi hợp đồng API? Sửa `architecture/07-api-contracts.md` **trước**.
4. Code theo quy ước repo (`rules/`), branch `feat/CF-xx-<slug>`.
5. Kiểm tra cục bộ (lệnh trong CLAUDE.md của repo) → commit theo `rules/git.md`.
6. Task chạm retrieval/prompt: chạy eval trước/sau, dán kết quả vào PR (từ M1).
7. Cập nhật status → `done`, cập nhật `business/02-requirements.md` nếu đổi trạng thái FR.

## Definition of Done

- [ ] Tiêu chí chấp nhận đạt; có test (unit cho logic thuần, integration cho repository/endpoint).
- [ ] Lint, type-check, test xanh ở mọi repo bị chạm.
- [ ] Mọi truy vấn mới lọc theo `workspace_id` (NFR-02).
- [ ] Không log secret; không lộ chi tiết lỗi nội bộ ra client.
- [ ] Endpoint/env/lệnh mới → cập nhật README repo + docs liên quan.
- [ ] Migration DB tương thích ngược (expand → migrate → contract), không sửa migration đã phát hành.
- [ ] UI: có trạng thái loading/empty/error; text tiếng Việt.
