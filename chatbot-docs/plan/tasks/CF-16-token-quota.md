# CF-16 — Hạn mức token theo workspace / tháng

FR-15 · M3 · P2 · size M · repo: `platform-api`, `studio-web`, `chatbot-docs`

## Bối cảnh

CF-15 cho xem usage và chi phí nhưng không chặn được gì: một workspace (BYOK) có thể đốt hết ngân sách API trong vài
giờ nếu ai đó spam câu hỏi. Cần một hạn mức **token trả lời mỗi tháng** do quản trị viên đặt; khi chạm hạn mức, lượt chat
mới bị từ chối với thông báo rõ ràng cho đến đầu tháng sau (hoặc tới khi nâng hạn mức).

Hai vấn đề của việc đếm thẳng từ `messages` như CF-15:

1. **Xoá hội thoại làm mất usage** (cascade) ⇒ xoá hội thoại là "reset" được hạn mức.
2. Tổng hợp `messages` mỗi lượt chat tốn một truy vấn quét theo tháng.

⇒ Thêm **bộ đếm theo tháng** (`usage_counters`) tăng nguyên tử cùng transaction lưu câu trả lời; không bị ảnh hưởng khi
xoá hội thoại. Đây là bước đầu của sổ cái `usage_events` mà CF-15 nêu (chỉ tổng theo tháng, chưa ghi từng lần gọi).

Phạm vi đếm = phạm vi của CF-15: token vào + ra của câu trả lời trợ lý (gồm rewrite câu hỏi và provider dự phòng),
**chưa** gồm embedding lúc ingest/nhúng lại/câu hỏi, rerank, tiêu đề LLM (CF-18).

## Thiết kế

### Dữ liệu (module `usage`, Flyway `V10__usage_quota.sql`)

| Bảng | Cột |
|---|---|
| `usage_counters` | `workspace_id` (FK CASCADE), `period DATE` (ngày 1 của tháng **UTC**), `assistant_messages`, `input_tokens`, `output_tokens` (`BIGINT ≥ 0`) · PK (`workspace_id`, `period`) |
| `token_quotas` | `workspace_id` PK (FK CASCADE), `monthly_token_limit BIGINT` (1 – 10¹²), `updated_at` · không có hàng = không giới hạn |

Migration backfill `usage_counters` từ `messages` hiện có (gộp theo tháng UTC) ⇒ tháng hiện tại đúng ngay khi triển khai.

### Ghi nhận (conversation → usage qua event, không tạo phụ thuộc vòng)

- `conversation` phát `AssistantReplySaved(workspaceId, messageId, inputTokens, outputTokens)` (record ở package gốc — API public
  của module) trong `ConversationService.saveAssistantMessage` (mọi `status`, token NULL ⇒ 0).
- `usage` nghe bằng `@EventListener` **đồng bộ** ⇒ upsert `usage_counters` (`ON CONFLICT … DO UPDATE SET x = x + …`)
  trong **cùng transaction** với tin nhắn: có tin nhắn ⇔ đã cộng bộ đếm. Kỳ = `date_trunc('month', now() AT TIME ZONE 'UTC')`.

### Chặn (SPI do `conversation` định nghĩa, `usage` cài đặt)

- `conversation/ChatAdmission` (interface public): `void admit(UUID workspaceId)` — ném `ApiException` để từ chối.
  `ConversationService.prepare` gọi mọi `ChatAdmission` **trước** khi tạo hội thoại/lưu câu hỏi (câu bị từ chối không
  được lưu). `usage/TokenQuotaService` cài đặt: có hạn mức và `input + output` của tháng hiện tại ≥ hạn mức ⇒
  **429 `token_quota_exceeded`**, thông báo nêu hạn mức và ngày đặt lại.
- Hạn mức **mềm**: kiểm tra trước mỗi lượt; lượt đang chạy không bị cắt, nhiều lượt song song có thể vượt một chút.
  Chấp nhận — số token của một lượt chỉ biết sau khi xong.
- Áp cho mọi vai trò (MEMBER cũng bị chặn). Rate limit CF-40 (429 + `Retry-After`) vẫn chạy trước, độc lập.

### API (OWNER/ADMIN — mặc định của `SecurityConfig`)

- `GET /usage/quota` → `TokenQuota {period: "YYYY-MM", periodStart, resetsAt (ISO instant, 00:00 UTC ngày 1 tháng sau),
  monthlyTokenLimit: number|null, assistantMessages, inputTokens, outputTokens, usedTokens, remainingTokens: number|null,
  exceeded: boolean}`.
- `PUT /usage/quota` `{monthlyTokenLimit: number|null}` → `TokenQuota`. `null` = bỏ hạn mức; ngoài 1 – 10¹² ⇒ 400
  `validation_failed`.

### UI `studio-web` — trang "Sử dụng & chi phí"

- Thẻ "Hạn mức token tháng này" (luôn theo tháng UTC, độc lập với bộ chọn kỳ của dashboard): thanh tiến độ (≥ 80 %
  vàng, ≥ 100 % đỏ), "đã dùng / hạn mức", còn lại, thời điểm đặt lại (giờ máy). Không có hạn mức ⇒ hiện số đã dùng + nút đặt.
- Sửa hạn mức: ô số (gợi ý 1 triệu, 5 triệu, 20 triệu), Lưu, "Bỏ hạn mức". Ghi chú phạm vi đếm + hạn mức mềm.
- Chat: 429 hiển thị `detail` như mọi lỗi API khác.

## Tiêu chí chấp nhận

Đối chiếu 2026-12-20: `./mvnw verify` (111 test), web 71 test, chạy thử trên stack compose — đạt cả 6.

- [x] Mỗi câu trả lời lưu xong ⇒ bộ đếm tháng của đúng workspace tăng đúng số token, cùng transaction.
- [x] Xoá hội thoại không làm giảm số đã dùng trong `GET /usage/quota`.
- [x] Đặt hạn mức ≤ số đã dùng ⇒ lượt chat mới (mọi vai trò) nhận 429 `token_quota_exceeded`, không tạo hội thoại/tin nhắn;
  workspace khác không bị ảnh hưởng. Bỏ hạn mức ⇒ chat lại được.
- [x] `PUT` kiểm tra đầu vào; MEMBER 403 ở `/usage/quota`; cô lập workspace (test tự phát hiện endpoint).
- [x] Backfill: tin nhắn có sẵn trước migration được tính vào tháng của chúng. (Stack dev: 12 workspace, 21 câu
  trả lời, 2.893 + 408 token — khớp tổng `messages` trước V10.)
- [x] UI có loading/error, số định dạng vi-VN.

## Kế hoạch test

- Unit `QuotaPeriodTest`: đầu/cuối tháng UTC, chuyển năm, kỳ `YYYY-MM`.
- Tích hợp `TokenQuotaIntegrationTest` (engine mock): lượt chat ⇒ bộ đếm; xoá hội thoại không giảm; hạn mức chặn
  (OWNER + MEMBER), câu hỏi không được lưu; workspace khác vẫn chat được; bỏ hạn mức; validation `PUT`; MEMBER 403.
- `WorkspaceIsolationIntegrationTest` / `RoleAccessIntegrationTest` tự phát hiện endpoint mới (thêm body mẫu cho PUT).
- `ModularityTests`: không phụ thuộc vòng (`usage` → `conversation` một chiều).
- Web: `lib/usage.test.ts` thêm hàm thuần (phần trăm, mức cảnh báo, parse hạn mức).
