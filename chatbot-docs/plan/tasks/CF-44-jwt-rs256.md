# CF-44 — JWT RS256 + JWKS

M4 · P2 · size M · repo: `platform-api`, `chatbot-infra`, `chatbot-docs`. Phần mTLS nội bộ tách sang **CF-64**.

## Bối cảnh

Access token ký HS256 bằng `JWT_SECRET`: chỉ ai giữ bí mật mới xác minh được, nên service mới (widget CF-61, channel
gateway CF-62, engine) không thể tự kiểm token người dùng mà không chia sẻ bí mật ký. Chuyển sang RS256: platform-api
giữ khoá riêng, công bố khoá công khai qua JWKS.

## Thiết kế

- `JwtKeys` (shared.security): nạp `JWT_PRIVATE_KEY` (RSA ≥ 2048 bit; PKCS#8 hoặc PKCS#1; PEM, base64 DER hoặc base64 của
  PEM), `kid` = JWK thumbprint SHA-256 (RFC 7638) — không cần cấu hình riêng, ổn định theo khoá.
- Encoder: một khoá (đang ký); header có `kid`. Decoder: chỉ RS256, chọn khoá theo `kid` trong {khoá đang ký +
  `JWT_PREVIOUS_PUBLIC_KEYS`}; `iss`/`exp`/`nbf` do validator Spring kiểm. HS256, `alg=none`, khoá lạ ⇒ 401.
- `GET /api/v1/auth/jwks` (công khai, cache 5 phút) — chỉ phần công khai.
- Không có khoá: `JWT_EPHEMERAL_KEY_ALLOWED=true` (profile dev, test, compose dev) ⇒ sinh khoá tạm + WARN;
  `compose.prod.yaml` đặt `false` ⇒ dừng khi khởi động với thông báo rõ.
- Chuyển tiếp: token HS256 đang có trong trình duyệt ⇒ 401 ⇒ client refresh bằng cookie (refresh token không phụ thuộc
  khoá ký) ⇒ không ai bị đăng xuất. `JWT_SECRET` không còn dùng.
- Hạ tầng: `gen-secrets.sh` sinh RSA 3072 PKCS#8; `jwt-public-key.sh` in khoá công khai để xoay khoá.

## Tiêu chí chấp nhận

Đối chiếu 2026-12-20: `./mvnw verify` (mới: `JwtKeysTest` ×4, `JwtIntegrationTest` ×2), chạy thử trên stack compose.

- [x] Access token là RS256 có `kid`; xác minh được chỉ bằng JWKS công khai; JWKS không chứa phần riêng tư.
- [x] Token HS256 cũ, `alg=none`, chữ ký khoá lạ (kể cả giả `kid`), sai `iss` ⇒ bị từ chối.
- [x] Xoay khoá không gián đoạn: token ký bằng khoá cũ còn hợp lệ khi khoá công khai cũ nằm trong
  `JWT_PREVIOUS_PUBLIC_KEYS`, 401 sau khi gỡ (thử thật: 200 → 200 → 401).
- [x] Production thiếu khoá ⇒ dừng khi khởi động; dev/CI chạy không cần cấu hình.
- [x] Phiên đang mở trong Studio không bị đăng xuất khi đổi thuật toán / khởi động lại với khoá mới.
- [x] Khoá từ `openssl genpkey` (PKCS#1) và PKCS#8 đều nạp được, cùng `kid`.

## Ghi chú

Thử thật bắt được một lỗi unit test không thấy: `openssl genpkey -outform DER` xuất **PKCS#1** — nay `JwtKeys` nhận cả
hai dạng và script chuyển sang PKCS#8.
