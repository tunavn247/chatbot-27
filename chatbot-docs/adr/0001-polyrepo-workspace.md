# ADR-0001 — Workspace nhiều repo + repo tài liệu riêng

**Trạng thái:** Superseded by [ADR-0009](0009-monorepo-on-github.md) · 2026-12-20 (Accepted · 2026-12-04)

## Bối cảnh
Hệ thống có 3 service khác ngôn ngữ (Java, Python, TypeScript) + hạ tầng + tài liệu. Dự án trước
(`tuna-chatbot-*`) đã dùng mô hình repo riêng cho từng phần và gom docs về một repo, vận hành ổn.
Yêu cầu: tên service rõ ràng (không đặt `backend`/`frontend`), có repo riêng quản lý plan/business.

## Quyết định
Thư mục `chatbot-final/` là workspace (không phải repo) chứa 5 repo:
`chatbot-docs`, `chatbot-infra`, `platform-api`, `knowledge-engine`, `studio-web`.
`chatbot-infra/compose.yaml` build image từ thư mục anh em (`../platform-api` …).

## Hệ quả
- (+) Mỗi service có CI, version, quyền truy cập, lịch release riêng; tooling theo ngôn ngữ không lẫn nhau.
- (+) Docs độc lập, không bị "chìm" trong một repo code.
- (−) Thay đổi hợp đồng API chạm nhiều repo → quy tắc: cập nhật `architecture/07-api-contracts.md` trước,
  ghi cùng mã task (`[CF-xx]`) trong commit của mọi repo liên quan.
- (−) Phải giữ đúng cấu trúc thư mục anh em khi clone (ghi trong README gốc).

## Phương án đã loại
- **Monorepo** (một git, nhiều thư mục): thuận tiện thay đổi xuyên service, nhưng trộn 3 hệ tooling và
  khác thói quen hiện có. Có thể chuyển sau bằng `git subtree` nếu team lớn lên.
