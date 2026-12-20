# CF-15 — Dashboard usage & chi phí (bảng giá model cấu hình được)

FR-53 · M3 · P2 · size M · repo: `platform-api`, `studio-web`, `chatbot-docs`

## Bối cảnh

Mỗi câu trả lời của trợ lý đã ghi `model`, `input_tokens`, `output_tokens`, `latency_ms`, `status` (FR-50) — đủ để
tổng hợp usage. Chi phí phụ thuộc bảng giá của nhà cung cấp, vốn hay đổi và khác nhau theo kênh (trực tiếp, OpenRouter,
khuyến mãi…) ⇒ **không hard-code giá**: quản trị viên tự nhập giá theo model cho workspace của mình. Workspace dùng
BYOK nên con số ở đây là **ước tính** để theo dõi, không phải hoá đơn.

Phạm vi dữ liệu (nói rõ trên UI, không giả vờ đầy đủ):

| Nguồn token | Có trong dashboard? |
|---|---|
| Sinh câu trả lời chat | ✅ (`messages` role `ASSISTANT`) |
| Viết lại câu hỏi (rewrite, FR-42) | ✅ — engine cộng vào usage của câu trả lời, tính theo model của câu trả lời |
| Provider dự phòng (CF-13) | ✅ — `messages.model` là model thực sự đã trả lời |
| Tiêu đề hội thoại bằng LLM (CF-18) | ❌ chưa ghi nhận |
| Embedding lúc ingest / nhúng lại (CF-23) / embedding câu hỏi / rerank | ❌ chưa ghi nhận |
| Hội thoại đã xoá | ❌ tin nhắn bị xoá theo (cascade) ⇒ usage của nó mất |

Theo dõi các nguồn còn thiếu = follow-up (bảng sổ cái `usage_events` ghi mọi lần gọi provider, nền cho CF-16).

## Thiết kế

### Module `usage` (Spring Modulith, `com.tuna.chatbot.platform.usage`)

- Sở hữu bảng `model_prices`; `UsageService` (package gốc) tổng hợp + tính tiền; `UsagePeriod` kiểm tra khoảng
  ngày/múi giờ; `CostCalculator` tính tiền thuần (unit test).
- **Đọc usage qua API public của `conversation`:** lớp mới `conversation/ConversationUsageQueries` (package gốc) chạy SQL
  tổng hợp chỉ-đọc trên `messages` ⨝ `conversations` và trả `UsageRow(key, model, assistantMessages, inputTokens,
  outputTokens)`. Lý do: bảng `messages` thuộc `conversation` — module đó giữ quyền biết schema của mình; `usage` không
  chạm bảng của module khác (SQL trực tiếp sẽ qua mặt `ModularityTests` nhưng vẫn là phụ thuộc ngầm). Tên trợ lý lấy qua
  `AssistantService.list`, tên/email người dùng qua `IdentityService.users`.
- Mọi truy vấn lọc `m.workspace_id = :ws AND c.workspace_id = :ws`; chỉ đếm `role = 'ASSISTANT'` (mọi `status`;
  token NULL ⇒ 0). Nhóm theo ngày bằng `(created_at AT TIME ZONE :tz)::date` ở Postgres.
- Index mới `ix_messages_ws_created ON messages (workspace_id, created_at) WHERE role = 'ASSISTANT'` (V8) — trước đó
  `messages` chỉ có index theo `conversation_id`.

### Khoảng thời gian

`from`, `to` = ngày `yyyy-MM-dd` (**bao gồm** cả hai đầu) theo múi giờ `tz` (IANA, mặc định `UTC`; offset kiểu `+07:00`
bị từ chối vì Postgres hiểu ngược dấu POSIX). Mặc định `to` = hôm nay theo `tz`, `from` = `to − 29 ngày`. Ranh giới =
`from 00:00 tz` → `(to + 1) 00:00 tz` (đúng cả ngày đổi giờ DST). Lỗi: `from > to` → 400 `invalid_range`; > 366 ngày →
400 `range_too_long`; `tz` lạ → 400 `invalid_time_zone`.

### Công thức chi phí

`cost = input_tokens / 1 000 000 × input_per_mtok + output_tokens / 1 000 000 × output_per_mtok` — `BigDecimal`, cộng dồn
không làm tròn, làm tròn **một lần** khi trả về (6 chữ số thập phân, HALF_UP). Tổng theo **từng đơn vị tiền** (không quy
đổi). Model có token mà chưa có giá ⇒ không tính vào chi phí, liệt kê trong `unpricedModels` ("chưa có giá"). Giá khớp
theo **tên model chính xác** (`messages.model`), không theo provider (tin nhắn chưa lưu connection).

### API (OWNER/ADMIN — mặc định của `SecurityConfig`, MEMBER 403)

Query chung `from`, `to`, `tz`. Chi tiết: `architecture/07-api-contracts.md`.

- `GET /usage/summary` → `{from, to, timeZone, assistantMessages, inputTokens, outputTokens, costs: [{currency, amount}], unpricedModels: [model]}`
- `GET /usage/daily` → `{from, to, timeZone, days: [{date, assistantMessages, inputTokens, outputTokens, costs}]}` — đủ mọi ngày (ngày trống = 0)
- `GET /usage/breakdown?by=model|assistant|user&limit=20` → `{by, from, to, timeZone, items: [{key, label, detail, assistantMessages, inputTokens, outputTokens, costs, unpricedModels}]}` — xếp theo tổng token giảm dần; `limit` 1–100
- `GET /usage/prices` · `PUT /usage/prices` `{model, inputPerMtok, outputPerMtok, currency?}` (upsert) · `DELETE /usage/prices?model=`

Tên model nằm ở body/query thay vì path: model có thể chứa `/` (`openai/gpt-4o-mini` của OpenRouter) — Spring chặn `%2F`
trên path.

Giá: `0 ≤ giá ≤ 1 000 000`, tối đa 6 chữ số thập phân; `currency` 3 chữ in hoa (mặc định `USD`); `model` 1–200 ký tự (đã
trim); tối đa 500 dòng giá/workspace (400 `price_limit_reached`). DELETE model chưa có giá → 404.

### UI `studio-web` — trang "Sử dụng & chi phí" (`/usage`, chỉ quản trị)

- Chọn kỳ: 7 / 30 / 90 ngày, tháng này (múi giờ trình duyệt).
- Thẻ KPI: số câu trả lời, token vào, token ra, chi phí ước tính (mỗi đơn vị tiền một dòng) + cảnh báo model chưa có giá.
- Biểu đồ theo ngày: SVG tự vẽ (không thêm thư viện — chỉ cần cột), chuyển "Token" (cột chồng vào/ra) / "Chi phí"
  (một chuỗi, đơn vị tiền chính); một trục; tooltip khi rê/focus; bảng dữ liệu xem được ("Xem dạng bảng").
- Bảng phân tích theo model / trợ lý / thành viên.
- Bảng giá: sửa/xoá giá; gợi ý model = model đã có usage chưa có giá + model chat trong catalog preset.
- Ghi chú phạm vi: tiêu đề LLM & embedding chưa được tính; số liệu là ước tính.

## Tiêu chí chấp nhận

1. Tổng/ngày/phân tích chỉ gồm tin nhắn `ASSISTANT` của workspace trong JWT, trong khoảng `[from, to]` theo `tz`.
2. Ngày được chia đúng theo múi giờ (tin 23:30 và 00:30 giờ VN rơi vào hai ngày khác nhau dù cùng ngày UTC).
3. Chi phí đúng công thức, theo đơn vị tiền; model chưa có giá không bị tính và được liệt kê.
4. CRUD giá kiểm tra đầu vào; giá của workspace khác không ảnh hưởng.
5. MEMBER nhận 403 ở mọi endpoint `/usage/**`; workspace khác không bao giờ được đếm.
6. UI có loading/empty/error, số định dạng vi-VN, ghi chú dữ liệu chưa đầy đủ.

## Kế hoạch test

- Unit: `UsagePeriodTest` (mặc định, từ chối khoảng sai, tz lạ/offset, ranh giới DST), `CostCalculatorTest`.
- Tích hợp `UsageIntegrationTest`: seed 2 workspace × nhiều ngày/model/trợ lý/thành viên (chèn SQL với `created_at` cố
  định) + 1 lượt chat thật qua engine mock; kiểm tra summary, daily ở `Asia/Ho_Chi_Minh` và `UTC`, breakdown 3 chiều,
  chi phí (USD + VND, model chưa giá), CRUD + validation giá, cô lập, MEMBER 403, lỗi khoảng/tz.
- `WorkspaceIsolationIntegrationTest`/`RoleAccessIntegrationTest` tự phát hiện endpoint mới (GET không tham số phải 200,
  không lộ dữ liệu; MEMBER 403).
- Web: `lib/usage.test.ts` (kỳ, định dạng, thang biểu đồ, parse giá).
- Mutation: bỏ lọc `workspace_id` / bỏ quy đổi múi giờ ⇒ test đỏ.
