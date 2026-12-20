#!/usr/bin/env bash
# In ra bộ secret ngẫu nhiên cho .env (production / staging).
set -euo pipefail
rand() { openssl rand -base64 "$1" | tr -d '\n'; }
echo "POSTGRES_PASSWORD=$(rand 24)"
echo "PLATFORM_DB_PASSWORD=$(rand 24)"
echo "KNOWLEDGE_DB_PASSWORD=$(rand 24)"
echo "JWT_SECRET=$(rand 48)"
echo "PLATFORM_ENCRYPTION_KEY=$(rand 32)"
echo "SERVICE_TOKEN=$(rand 32)"
echo "COOKIE_SECURE=true"
