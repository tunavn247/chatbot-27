#!/usr/bin/env bash
# CF-44: in khoá công khai (X.509 DER, base64 một dòng) của JWT_PRIVATE_KEY — dùng khi xoay khoá: đưa giá trị này vào
# JWT_PREVIOUS_PUBLIC_KEYS trước khi thay JWT_PRIVATE_KEY, để token đang còn hạn vẫn được chấp nhận.
# Dùng: JWT_PRIVATE_KEY=... ./scripts/jwt-public-key.sh   (hoặc để script đọc từ .env)
set -euo pipefail
cd "$(dirname "$0")/.."
key="${JWT_PRIVATE_KEY:-}"
if [[ -z "$key" && -f .env ]]; then
  key=$(grep -E '^JWT_PRIVATE_KEY=' .env | head -1 | cut -d= -f2- || true)
fi
if [[ -z "$key" ]]; then
  echo "Thiếu JWT_PRIVATE_KEY (môi trường hoặc .env)" >&2
  exit 1
fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
# File tạm thay vì pipe: tránh lỗi dữ liệu nhị phân qua stdin trên Git Bash/Windows.
printf '%s\n' "$key" | openssl base64 -d -A -out "$tmp/key.der"
openssl pkey -inform DER -in "$tmp/key.der" -pubout -outform DER -out "$tmp/pub.der"
openssl base64 -A -in "$tmp/pub.der"
echo
