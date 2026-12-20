# ADR-0009 — Monorepo trên GitHub

**Trạng thái:** Accepted · 2026-12-20 · Thay thế [ADR-0001](0001-polyrepo-workspace.md)

## Bối cảnh
ADR-0001 chọn workspace `chatbot-final/` chứa 5 repo độc lập. Thực tế cả 5 thư mục đã được push thành **một** repo
GitHub (`tunavn247/chatbot-27`, commit `a66926c` ngày 2026-12-20); lịch sử git riêng của từng repo không lên GitHub.
Hệ quả khi giữ bố cục cũ:

- GitHub chỉ chạy workflow trong `.github/workflows/` ở **thư mục gốc** ⇒ 3 workflow CI (`<service>/.github/workflows/ci.yml`)
  và E2E (`chatbot-infra/.github/workflows/e2e.yml`) không bao giờ chạy; không có image GHCR (CF-51 kẹt ở `doing`).
- Renovate chỉ đọc `renovate.json` ở gốc ⇒ 4 file trong thư mục con bị bỏ qua (CF-52).
- E2E được viết để checkout 4 repo anh em bằng secret `REPOS_TOKEN` — không còn repo anh em nào để checkout.

Ngày 2026-12-20 chủ dự án chọn **giữ một repo** thay vì tách lại thành 5 repo.

## Quyết định
`chatbot-final/` là **một git repo (monorepo)** trên GitHub. Các thư mục con giữ nguyên tên, vai trò và tooling riêng:
`chatbot-docs`, `chatbot-infra`, `platform-api`, `knowledge-engine`, `studio-web`.

- **CI ở gốc**, mỗi service một workflow có tên riêng (`ci-platform-api.yml`, `ci-knowledge-engine.yml`,
  `ci-studio-web.yml`; `name:` khác nhau để nhóm `concurrency` không huỷ lẫn nhau). Mỗi workflow lọc `paths:` theo thư
  mục service + chính file workflow, chạy với `defaults.run.working-directory` là thư mục service, cache phụ thuộc và
  context build image trỏ vào thư mục đó. Image vẫn là `ghcr.io/<owner>/<service>`.
- **E2E ở gốc** (`e2e.yml`): một lần checkout có đủ mọi thư mục; `chatbot-infra/compose.yaml` vẫn `build: ../platform-api` …
  Chạy cho mọi push vào `main`, mọi PR và hằng đêm. Không còn `REPOS_TOKEN`.
- **Một `renovate.json` ở gốc** (lịch, nhóm PR như cũ; luật riêng của từng service khoanh bằng `matchFileNames`).
- Không còn thư mục `.github/` hay `renovate.json` trong thư mục con.
- Phạm vi tài liệu không đổi: `chatbot-docs` vẫn là nguồn sự thật, code mâu thuẫn docs ⇒ docs đúng.

## Hệ quả
- (+) CI, E2E và Renovate chạy được; một PR có thể sửa hợp đồng API, code hai phía và docs **cùng lúc** — E2E kiểm tra
  đúng tổ hợp đó thay vì `main` của các repo khác.
- (+) Bỏ được PAT `REPOS_TOKEN` (ít secret phải xoay vòng); clone một lần là đủ cấu trúc thư mục cho compose.
- (−) Quyền truy cập và lịch sử là chung cho cả repo; không phân quyền theo service được nữa (chấp nhận: 1 người phát triển).
- (−) Tag/release: một không gian tag ⇒ đặt tiền tố service, vd. `platform-api/v0.2.0`, `studio-web/v0.2.0`
  (thay cho "SemVer từng repo" trong `rules/git.md`).
- (−) `paths:` ở `on:` khiến workflow không chạy khi PR không đụng service đó. Nếu sau này bật branch protection bắt
  buộc các check này, PR sẽ chờ mãi ⇒ khi đó thêm một job tổng hợp luôn chạy, hoặc lọc đường dẫn bên trong job.
- (−) Repo private: phút Actions tính vào hạn mức của gói. Nếu sắp chạm hạn mức, chuyển E2E từ hằng đêm sang chỉ PR + `main`.
- Quy tắc cũ của ADR-0001 về thay đổi hợp đồng API vẫn giữ: cập nhật `architecture/07-api-contracts.md` trước (hoặc
  cùng PR), commit ghi mã `[CF-xx]`.

## Phương án đã loại
- **Tách lại 5 repo** đúng ADR-0001 (`git subtree split` từng thư mục, tạo 5 repo GitHub, dùng lại `REPOS_TOKEN`):
  giữ được CI/quyền riêng nhưng thêm 4 repo + 1 PAT phải quản lý cho một người làm, và E2E luôn kiểm tra `main` của
  repo khác thay vì thay đổi đang review. Lịch sử riêng của từng repo cũng đã không còn trên GitHub.
- **Giữ workflow trong thư mục con và thêm một workflow gốc gọi chúng** (`workflow_call`): GitHub không gọi được
  reusable workflow nằm ngoài `.github/workflows/` ⇒ vẫn phải chuyển file lên gốc.
- **Công cụ monorepo** (Nx, Turborepo, Bazel, Pants): 3 ngôn ngữ, 3 service độc lập — lọc `paths:` của GitHub Actions
  là đủ; thêm công cụ build là chi phí không cần.
