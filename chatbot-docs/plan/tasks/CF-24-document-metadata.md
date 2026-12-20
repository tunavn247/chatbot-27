# CF-24 — Metadata tài liệu + lọc khi truy vấn

Repo: P K W · Milestone M3 · Roadmap: "Metadata tài liệu + lọc (loại, hiệu lực, tag)".

## Bối cảnh

Kho tài liệu nội bộ thường lẫn nhiều loại văn bản (quy chế, biểu mẫu, thông báo…) và nhiều phiên bản theo thời gian.
Hiện mọi tài liệu của các kho gắn với trợ lý đều được truy xuất như nhau → trợ lý "Biểu mẫu" vẫn trích quy chế, quy chế
đã hết hiệu lực vẫn được trích. Cần: gắn metadata cho tài liệu (loại, tag, ngày hiệu lực) và cho trợ lý cấu hình bộ lọc
áp vào **retrieval** (không phải lọc sau khi sinh câu trả lời).

## Thiết kế

### Dữ liệu (platform — Flyway `V9__document_metadata.sql`)

| Bảng | Cột mới |
|---|---|
| `documents` | `doc_type TEXT` (≤ 50 ký tự, giữ cách viết hiển thị) · `tags TEXT[] NOT NULL DEFAULT '{}'` (≤ 20, mỗi tag ≤ 50, đã chuẩn hoá) · `effective_from DATE`, `effective_to DATE` (CHECK from ≤ to) · `metadata_version INT NOT NULL DEFAULT 0` (tăng mỗi lần sửa) |
| `assistants` | `filter_tags TEXT[]`, `filter_doc_types TEXT[]` (NOT NULL DEFAULT `'{}'`) · `filter_effective_only BOOLEAN NOT NULL DEFAULT FALSE` |

`TEXT[]` thay vì JSON: kiểu mảng gốc của Postgres, Hibernate 7 ánh xạ trực tiếp, truy vấn `unnest` cho danh sách gợi ý.

**Chuẩn hoá** (`knowledge/DocumentLabels`, dùng chung platform; engine làm lại y hệt — idempotent): NFC → bỏ ký tự điều
khiển → gộp khoảng trắng → trim. Tag: thêm lowercase (`Locale.ROOT`), không chứa dấu phẩy, bỏ trùng. Loại văn bản: giữ
cách viết, so khớp không phân biệt hoa thường qua *khoá* = lowercase. Rỗng sau chuẩn hoá ⇒ coi như không có.

### Public API (`/api/v1`, OWNER/ADMIN)

- `Document` thêm `docType: string|null`, `tags: string[]`, `effectiveFrom`, `effectiveTo` (`YYYY-MM-DD`|null).
- `PUT /documents/{id}/metadata` `{docType?, tags?, effectiveFrom?, effectiveTo?}` → `Document`. **Ghi đè toàn bộ**
  (thiếu/null = xoá) — dùng PUT trên tài nguyên con thay cho PATCH `/documents/{id}` vì ngữ nghĩa là thay thế. Lỗi 400:
  `invalid_doc_type`, `invalid_tag`, `too_many_tags`, `invalid_effective_range`; 409 `reembed_in_progress` (như mọi thay
  đổi nội dung kho trong lúc CF-23 chạy).
- `POST /knowledge-bases/{id}/documents` multipart nhận thêm field tuỳ chọn `docType`, `tags` (lặp lại),
  `effectiveFrom`, `effectiveTo` (`invalid_date` nếu sai định dạng).
- `GET /knowledge-bases/{id}/document-facets` → `{docTypes: string[], tags: string[]}` (giá trị đang dùng trong kho,
  sắp xếp; loại văn bản bỏ trùng không phân biệt hoa thường) — cho ô chọn ở UI.
- `AssistantRequest.documentFilter`: `null` hoặc `{tags: string[], docTypes: string[], effectiveOnly: boolean}`
  (≤ 20 phần tử mỗi danh sách; chuẩn hoá như trên). PUT ghi đè: `null` = bỏ lọc. `Assistant.documentFilter` luôn là
  object (danh sách rỗng + `false` = không lọc).

### Hợp đồng platform ↔ engine

- `IngestionSpec.metadata`: `{docType, tags, effectiveFrom, effectiveTo, version}` (engine cũ bỏ qua; thiếu ⇒ rỗng, v0).
- `POST /internal/v1/documents/{id}/ingestion-status` thêm `metadataVersion?` (engine gửi kèm `READY` = version của spec
  đã dùng).
- `GET /internal/v1/documents/{id}/metadata` → `DocumentMetadataSpec {documentId, workspaceId, knowledgeBaseId, docType,
  tags, effectiveFrom, effectiveTo, version}` · 404 = tài liệu đã xoá.
- Job Redis `type=document_metadata`, `documentId`, `knowledgeBaseId` (chỉ id).
- `ChatRequest.retrieval.documentFilter`: `null` hoặc `{tags: string[], docTypes: string[], effectiveOn: "YYYY-MM-DD"|null}`
  — `docTypes` đã là khoá lowercase; `effectiveOn` do platform tính = **ngày hiện tại theo UTC** khi trợ lý bật
  "chỉ tài liệu còn hiệu lực" (một chỗ quyết định múi giờ; engine tất định, dễ test). Hạn chế: với UTC+7, văn bản hiệu
  lực từ ngày D được tính từ 07:00 giờ VN ngày D — follow-up: múi giờ theo workspace.

### Engine (Alembic `0003_document_metadata`)

- `indexed_documents` thêm `doc_type` (khoá lowercase), `tags TEXT[]`, `effective_from`, `effective_to`,
  `metadata_version`. Bản gốc ở Postgres; Qdrant chỉ là bản sao để lọc (dựng lại được — đúng bất biến).
- Payload Qdrant mỗi point thêm `doc_type` (keyword), `tags` (keyword[]), `effective_from`, `effective_to` (integer
  `YYYYMMDD`, null khi không có). Payload index tạo khi tạo collection và bổ sung cho collection cũ ở lần
  `ensure_collection` đầu tiên (thiếu index vẫn lọc đúng, chỉ chậm hơn).
- Ingest ghi metadata từ spec vào `indexed_documents` + payload; **re-embed (CF-23)** đọc metadata từ
  `indexed_documents` và ghi cùng payload vào collection đích.
- Lọc khi truy vấn (chỉ khi `documentFilter` có ít nhất một điều kiện — ngược lại **không thêm điều kiện nào**, hành vi
  y hệt trước):
  - Qdrant, áp cho **cả dense lẫn sparse** (cùng `_scope`): `tags` MatchAny (any-of) ∧ `doc_type` MatchAny ∧
    (`effective_from` rỗng ∨ ≤ ngày) ∧ (`effective_to` rỗng ∨ ≥ ngày) — hai đầu tính cả ngày biên; không có ngày = luôn hiệu lực.
  - Postgres: cùng điều kiện trên `indexed_documents` khi nạp chunk ứng viên **và** khi neighbor expansion → không bao giờ
    mở rộng vào tài liệu bị loại (kể cả khi payload Qdrant còn trễ).
  - Trace bước `retrieve` thêm `documentFilter` (chỉ khi có lọc).

### Mô hình nhất quán khi sửa metadata

Nguồn sự thật: `documents` (platform). Engine giữ bản sao có `metadata_version`.

1. `PUT …/metadata` commit (version + 1) → **sau commit** XADD `document_metadata`.
2. Worker: giữ khoá advisory theo kho (cùng khoá CF-23 ⇒ tuần tự với nhúng lại/dọn point) → `GET …/metadata` bản
   **mới nhất** (404 ⇒ bỏ) → `SELECT … FOR UPDATE` hàng `indexed_documents`:
   chưa có ⇒ tài liệu chưa index xong, bỏ qua (ingest mang metadata theo spec); version đã lưu > version vừa đọc ⇒ bỏ
   (job cũ); ngược lại cập nhật hàng + `set_payload` (lọc `workspace_id` + `knowledge_base_id` + `document_id`) **trước
   khi commit** ⇒ hai job chồng nhau không thể ghi payload cũ đè payload mới.
3. Ingest đọc spec (metadata version v) rồi mới ghi point; nếu metadata bị sửa giữa chừng, `READY` gửi
   `metadataVersion = v` < version hiện tại ⇒ platform XADD `document_metadata` sau commit ⇒ hội tụ.
4. Engine tắt: job nằm chờ trong stream (at-least-once, reclaim/dead-letter như ADR-0006; dead-letter chỉ ghi log).
   Redis lỗi đúng lúc commit: job mất (log `warn`) — sửa lại metadata hoặc lập chỉ mục lại tài liệu để đồng bộ
   (hạn chế đã biết, giống job purge).
5. Trong lúc nhúng lại (CF-23): platform trả 409; job đến trước đó chờ khoá kho → chạy sau khi nhúng lại xong, ghi vào
   collection hiện tại.

Chat có thể dùng metadata cũ vài giây sau khi sửa (eventual consistency).

### UI (studio-web)

- Trang kho: cột "Phân loại" (badge loại, tag, hiệu lực — "Hết hiệu lực"/"Chưa hiệu lực" theo ngày hôm nay), lọc danh
  sách theo tag/loại (phía client), nút sửa metadata mở dialog (loại có gợi ý từ facets, tag nhập cách nhau dấu phẩy,
  hai ô ngày). Tài liệu đang khoá (nhúng lại) ⇒ nút sửa bị vô hiệu.
- Form trợ lý: mục "Lọc tài liệu" — chọn tag/loại (gợi ý từ facets của các kho đã chọn, nhập thêm được), checkbox
  "Chỉ tài liệu còn hiệu lực". Loading/empty/error.

## Tiêu chí chấp nhận

Đối chiếu 2026-12-20 (`./mvnw verify`, `pytest`, eval mock, chạy thử UI trên stack compose với provider Mock): đạt hết.

- [x] OWNER/ADMIN đặt/sửa/xoá metadata (khi tải lên và sau đó); MEMBER 403; workspace khác 404; dữ liệu sai → 400 có mã.
- [x] Ingestion spec mang metadata; READY với version cũ ⇒ có job đồng bộ.
- [x] Sửa metadata ⇒ job `document_metadata` sau commit; engine cập nhật `indexed_documents` + payload Qdrant.
- [x] Re-embed ghi cùng payload metadata.
- [x] Trợ lý có bộ lọc ⇒ `ChatRequest.retrieval.documentFilter` đúng; không có ⇒ `null`.
- [x] Engine áp bộ lọc cho dense, sparse, nạp chunk và neighbor expansion; không lọc ⇒ không đổi truy vấn.
  (2026-12-20: retriever truyền `None` cho nhánh sparse — test retriever đỏ — đã sửa.)
- [x] Eval mock trước/sau không đổi (2026-12-20: bằng baseline `quy-che-noi-bo-mock.json`, 0pp mọi nhóm).
- [x] UI sửa metadata, hiển thị badge, lọc danh sách; form trợ lý có mục lọc. (Form tải lên chưa có ô metadata — API nhận
  được, UI gắn sau khi tải; chưa cần cho tiêu chí.)

## Kế hoạch test

- platform (`./mvnw verify`): `DocumentMetadataIntegrationTest` — CRUD + chuẩn hoá + validation, tải lên kèm metadata,
  facets, ingestion-spec mang metadata, job Redis khi sửa, READY lệch version ⇒ job, 409 khi nhúng lại, endpoint
  internal metadata; bộ lọc trợ lý (chuẩn hoá/giới hạn) + `ChatRequest` bắt được bằng mock `EngineClient`;
  `DocumentLabelsTest` (unit). Cô lập/RBAC qua `WorkspaceIsolationIntegrationTest` (body mẫu) + `RoleAccessIntegrationTest`
  (tự phát hiện).
- engine (`pytest tests/unit`): dịch filter → Qdrant (any-of, khoảng ngày mở), dense + sparse cùng filter, SQL nạp
  chunk/neighbor có điều kiện, không filter ⇒ y hệt; payload lúc ingest + re-embed; job metadata (chưa index / job cũ /
  cập nhật + set_payload); consumer định tuyến job.
- web: `vitest` cho hàm thuần (chuẩn hoá tag, trạng thái hiệu lực, lọc danh sách), lint/typecheck/build.
- Mutation: bỏ filter khỏi nhánh sparse ⇒ test engine phải đỏ.
- Eval mock `cf24-before` / `cf24-after` với baseline `quy-che-noi-bo-mock.json`.
