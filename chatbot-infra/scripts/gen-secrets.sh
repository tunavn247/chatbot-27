#!/usr/bin/env bash
# In ra bộ secret ngẫu nhiên cho .env (production / staging).
set -euo pipefail
rand() { openssl rand -base64 "$1" | tr -d '\n'; }
echo "POSTGRES_PASSWORD=$(rand 24)"
echo "PLATFORM_DB_PASSWORD=$(rand 24)"
echo "KNOWLEDGE_DB_PASSWORD=$(rand 24)"
# CF-44: khoá ký access token RS256 (PKCS#8 DER, base64 một dòng). Xoay khoá: xem operations/deployment.md.
# genpkey -outform DER cho RSA ra PKCS#1 ⇒ đi qua PEM rồi `pkcs8 -topk8` để chắc chắn là PKCS#8.
jwt_dir=$(mktemp -d)
trap 'rm -rf "$jwt_dir"' EXIT
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$jwt_dir/key.pem" 2>/dev/null
openssl pkcs8 -topk8 -nocrypt -in "$jwt_dir/key.pem" -outform DER -out "$jwt_dir/key.der"
echo "JWT_PRIVATE_KEY=$(openssl base64 -A -in "$jwt_dir/key.der")"
echo "PLATFORM_ENCRYPTION_KEY=$(rand 32)"
echo "SERVICE_TOKEN=$(rand 32)"
echo "COOKIE_SECURE=true"
