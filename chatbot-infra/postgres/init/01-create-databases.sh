#!/bin/bash
# Tạo 2 database tách biệt theo ownership: platform (platform-api) và knowledge (knowledge-engine).
# Chỉ chạy lần đầu khi volume postgres còn trống.
set -euo pipefail

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<-EOSQL
  CREATE ROLE platform LOGIN PASSWORD '${PLATFORM_DB_PASSWORD}';
  CREATE DATABASE platform OWNER platform ENCODING 'UTF8';
  CREATE ROLE knowledge LOGIN PASSWORD '${KNOWLEDGE_DB_PASSWORD}';
  CREATE DATABASE knowledge OWNER knowledge ENCODING 'UTF8';
EOSQL
