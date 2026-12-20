# ADR-0007 — Chính sách phiên bản thư viện

**Trạng thái:** Accepted · 2026-12-04

## Quyết định
- Dùng **bản ổn định mới nhất** tại thời điểm dựng (kiểm tra trực tiếp từ npm, PyPI, Maven Central, Docker Hub),
  **trừ khi** bản mới nhất làm vỡ toolchain:
  - TypeScript 7.0 (bản Go) — `typescript-eslint` 8.x chỉ hỗ trợ `<6.1` → giữ **TypeScript 6.0.x**.
  - PostgreSQL 19.0 vừa ra bản `.0` → dùng **18.x** (đã có `uuidv7()`, ổn định).
- Không dùng SDK chỉ để "gọn" khi giao thức HTTP ổn định hơn SDK (OpenAI-compatible). Ngoại lệ: Anthropic
  dùng SDK chính thức.
- Pin chính xác ở web (`package.json` không `^`), khoảng tương thích major ở Python (`>=x.y,<x+1`) + `uv.lock`,
  BOM Spring quản lý Java.
- Cập nhật: Renovate hàng tuần (M1), gom PR minor/patch; major → task riêng có kiểm thử.

## Bảng phiên bản chốt (2026-12-04)

| Thành phần | Phiên bản |
|---|---|
| Java / Spring Boot / Modulith / springdoc | 25 / 4.2.0 / 2.2.0 / 3.2.1 |
| Python / FastAPI / Pydantic / SQLAlchemy | 3.14 / 0.165 / 2.14 / 2.1 |
| anthropic / httpx / qdrant-client / redis-py | 2.17 / 0.29 / 1.20 / 8.2 |
| Node / React / Vite / TypeScript / Tailwind | 26 LTS / 19.3 / 8.4 / 6.0.3 / 4.3 |
| PostgreSQL / Qdrant / Redis / Caddy | 18.7 / 1.20.3 / 8.8 / 2.11 |
