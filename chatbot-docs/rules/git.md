# Quy ước Git

## Branch
`main` luôn chạy được. Nhánh: `feat/CF-xx-slug`, `fix/CF-xx-slug`, `chore/…`, `docs/…`. Merge bằng squash.

## Commit — Conventional Commits
```
<type>(<scope>): [CF-xx] <mô tả ngắn, mệnh lệnh, tiếng Anh>

<thân: vì sao, không phải cái gì — tuỳ chọn>
```
- `type`: feat · fix · refactor · perf · test · docs · build · ci · chore
- `scope` theo module: `auth`, `provider`, `knowledge`, `assistant`, `chat`, `ingestion`, `retrieval`, `ui`, `infra`…
- Không có task: `[#no_task]`.
- Thay đổi hợp đồng API xuyên service: sửa docs + code các bên trong cùng PR, cùng mã `CF-xx` (monorepo, ADR-0009).

Ví dụ: `feat(retrieval): [CF-35] calibrate score threshold per embedding model`

## Tag & release
SemVer từng service, tag có tiền tố thư mục (monorepo, ADR-0009): `platform-api/v0.1.0`, `studio-web/v0.1.0` … `v0.1.0` = M0.
Breaking change API public → tăng major của platform-api.
