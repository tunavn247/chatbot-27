# CF-37 — Phiên bản system prompt + thử nghiệm A/B

FR-34 · M3 · P3 · size M · repo: `platform-api`, `studio-web`, `chatbot-docs` (engine không đổi: prompt đi trong `ChatRequest`).

## Bối cảnh

Sửa system prompt của trợ lý hiện ghi đè mất bản cũ: không biết ai đổi gì, không quay lại được, không so được bản mới có
tốt hơn không. Cần lịch sử phiên bản + khôi phục, và thử nghiệm A/B hai phiên bản trên lưu lượng thật, so bằng đánh giá
👍/👎, tỉ lệ fallback và token.

## Thiết kế

### Phiên bản (module `assistant`, Flyway `V13__prompt_versions.sql`)

- `assistant_prompt_versions`: id, workspace_id, assistant_id (FK CASCADE), version (1, 2, … theo trợ lý, UNIQUE),
  system_prompt, created_by (không FK), created_at. Backfill: mỗi trợ lý hiện có ⇒ phiên bản 1 = prompt hiện tại.
- Tạo trợ lý ⇒ phiên bản 1. Lưu trợ lý mà system prompt **đổi** ⇒ phiên bản mới (không đổi thì không tạo).
- `assistants.prompt_version_id` trỏ phiên bản đang dùng (`system_prompt` giữ bản sao để snapshot chat và form sửa
  không đổi). Khôi phục phiên bản cũ / chọn B = **chỉ đổi con trỏ**, không tạo phiên bản mới: phiên bản là ảnh chụp
  bất biến, nên thống kê của một nội dung prompt không bị tách làm hai (quyết định khi làm — bản nháp ban đầu định tạo
  phiên bản mới khi khôi phục). Lịch sử vẫn chỉ thêm; ai khôi phục, lúc nào nằm ở nhật ký (CF-45).

### A/B

- `assistants.experiment_version_id` (nullable) + `experiment_percent` (1–99): phiên bản B và % hội thoại **mới** nhận B.
- Gán biến thể khi tạo hội thoại (ngẫu nhiên theo %), lưu `conversations.prompt_version_id` ⇒ cả hội thoại dùng một
  prompt (nhất quán khi hỏi tiếp, kể cả khi đổi %). Hội thoại cũ (trước V13), hoặc đã gắn phiên bản không còn là A/B
  sau khi kết thúc thử nghiệm ⇒ dùng phiên bản hiện tại. Áp dụng cả chat qua API công khai (CF-60).
- `messages.prompt_version_id` ghi phiên bản đã sinh câu trả lời (để so sánh, kể cả sau khi kết thúc thử nghiệm).
- Kết thúc: "Chọn B" (B thành phiên bản đang dùng) hoặc "Giữ A" (bỏ thử nghiệm). Sửa prompt khi đang thử nghiệm ⇒ 409
  `experiment_running` (tránh so sánh lệch).

### API (OWNER/ADMIN; trợ lý khác workspace ⇒ 404)

- `GET /assistants/{id}/prompt-versions` → `{currentVersionId, experiment, versions: [...]}` (mới nhất trước).
- `POST /assistants/{id}/prompt-versions/{versionId}/restore` → đổi phiên bản đang dùng.
- `PUT /assistants/{id}/experiment` `{versionId, percent}` → bắt đầu/đổi %; `DELETE /assistants/{id}/experiment?adopt=true|false`
  (mặc định giữ A).
- `GET /assistants/{id}/prompt-versions/stats` → theo phiên bản: câu trả lời, 👍, 👎, fallback, lỗi, token vào/ra.
  Chưa lọc theo khoảng thời gian: một phiên bản chỉ chạy trong khoảng nó được dùng nên tổng từ đầu đã đúng nghĩa.
- Hợp đồng chi tiết: `architecture/07-api-contracts.md`.
- Nhật ký (CF-45): `assistant.prompt_restored`, `assistant.experiment_started`, `assistant.experiment_ended`.

### UI

Trang Trợ lý: nút "Phiên bản prompt" trên mỗi trợ lý mở hộp thoại gồm danh sách phiên bản (xem nội dung, số liệu từng
phiên bản, "Dùng lại", "Thử A/B" với ô %) và khung thử nghiệm đang chạy (bảng A/B: % hội thoại mới, câu trả lời, tỉ lệ
hài lòng, fallback/lỗi; cảnh báo khi mỗi nhánh < 30 đánh giá; "Chọn B", "Giữ A", đổi tỉ lệ). Chưa có xem khác biệt
(diff) giữa hai phiên bản.

## Tiêu chí chấp nhận

- [x] 1. Mỗi lần đổi system prompt tạo đúng một phiên bản; khôi phục đổi phiên bản đang dùng; trợ lý cũ có phiên bản 1
  sau migrate.
- [x] 2. Khi thử nghiệm: hội thoại mới chia theo %, hỏi tiếp giữ nguyên biến thể; engine nhận đúng prompt của biến thể.
- [x] 3. Thống kê theo phiên bản khớp dữ liệu; kết thúc thử nghiệm theo cả hai hướng.
- [x] 4. Cô lập workspace, chỉ OWNER/ADMIN, ghi nhật ký; UI loading/empty/error, tiếng Việt.

## Kết quả kiểm tra

- `PromptVersionIntegrationTest` (2 test): phiên bản chỉ tạo khi prompt đổi, khôi phục, phiên bản trợ lý khác → 404;
  A/B 99% / 1%, hội thoại giữ biến thể khi đổi %, prompt engine nhận khớp phiên bản đã gắn, 409 khi sửa/khôi phục lúc
  thử nghiệm, thống kê 👍/👎/token khớp DB, kết thúc theo hai hướng, nhật ký không chứa nội dung prompt.
  `WorkspaceIsolationIntegrationTest`, `RoleAccessIntegrationTest`, `AuditLogIntegrationTest` tự quét endpoint mới.
  `./mvnw verify`: 124 test, 0 lỗi. Web: 84 test, typecheck, lint, build xanh.
- Stack compose thật: V13 backfill phiên bản 1 cho 15 trợ lý; sửa prompt trong Studio ⇒ v2; A/B 50% với 8 hội thoại
  mới ⇒ 5 vào v1, 3 vào v2, thống kê trong hộp thoại khớp DB; "Chọn B" ⇒ v1 thành phiên bản đang dùng; nhật ký hiện
  "Thử nghiệm A/B — A v2 · B v1 nhận 50% hội thoại mới" và "Kết thúc A/B — chọn B v1".
