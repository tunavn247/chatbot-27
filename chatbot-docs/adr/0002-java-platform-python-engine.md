# ADR-0002 — Java cho platform, Python cho RAG engine

**Trạng thái:** Accepted · 2026-12-04

## Bối cảnh
Cần: (a) phần nghiệp vụ/quản trị chặt chẽ — auth, phân quyền, CRUD, giao dịch, migration;
(b) phần AI — parse tài liệu, chunk, embedding, vector search, gọi LLM, thử nghiệm nhanh.

## Quyết định
- **platform-api — Java 25 + Spring Boot 4.2**: Spring Security, JPA/Flyway, validation, Modulith để giữ
  ranh giới module. Là cổng public duy nhất và system of record.
- **knowledge-engine — Python 3.14 + FastAPI**: hệ sinh thái parse/AI mạnh nhất, SDK nhà cung cấp ra
  Python đầu tiên, dễ chạy eval/notebook. Stateless về secret, có thể scale ngang.

## Hệ quả
- (+) Mỗi phần dùng ngôn ngữ mạnh nhất cho việc của nó; engine thay thế/viết lại được mà không đụng nghiệp vụ.
- (+) Platform-api kiểm soát toàn bộ quyền → engine không cần biết user.
- (−) Thêm một bước mạng cho chat (platform → engine); SSE được chuyển tiếp — chi phí ~vài ms.
- (−) Hai stack để bảo trì → giảm bằng hợp đồng API rõ ràng + CLAUDE.md từng repo.

## Phương án đã loại
- **Toàn Python** (như dự án cũ): nhanh khởi động nhưng phần nghiệp vụ lớn dần khó giữ ranh giới.
- **Toàn Java (Spring AI)**: thiếu parser/eval tooling; thử nghiệm RAG chậm hơn.
