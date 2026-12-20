#!/usr/bin/env bash
# Khôi phục một bản sao lưu tạo bởi scripts/backup.sh (CF-54). GHI ĐÈ dữ liệu hiện tại.
#   ./scripts/restore.sh backups/20261205T023000Z [--yes]
#
# Yêu cầu: stack đã được tạo (`docker compose --profile app up -d` ít nhất một lần, kể cả trên máy mới) và
# .env dùng ĐÚNG PLATFORM_ENCRYPTION_KEY của lúc sao lưu (nếu khác, API key đã lưu không giải mã được).
# Diễn tập khôi phục định kỳ trên máy khác — backup chưa từng khôi phục thử thì chưa phải backup.
set -euo pipefail
export MSYS_NO_PATHCONV=1

cd "$(dirname "$0")/.."
SRC="${1:-}"
[[ -n "$SRC" && -d "$SRC" ]] || { echo "Cách dùng: $0 <thư-mục-backup> [--yes]" >&2; exit 2; }
SRC="$(cd "$SRC" && pwd)"
HELPER_IMAGE="${BACKUP_HELPER_IMAGE:-alpine:3.22}"
APP_SERVICES=(studio-web platform-api knowledge-engine-api knowledge-engine-worker)

dc() { docker compose --profile app "$@"; }
step() { printf '[%s] %s\n' "$(date -u +%H:%M:%S)" "$*"; }
fail() { printf '✗ %s\n' "$*" >&2; exit 1; }
container() {
  local id; id="$(dc ps -aq "$1" | head -n1)"
  [[ -n "$id" ]] || fail "không tìm thấy container '$1' — chạy 'docker compose --profile app up -d' trước"
  printf '%s' "$id"
}
untar_volume() { # untar_volume SERVICE PATH FILE — xoá sạch PATH rồi giải nén
  docker run --rm -i --volumes-from "$(container "$1")" "$HELPER_IMAGE" \
    sh -c "find '$2' -mindepth 1 -delete && tar xzf - -C '$2'" <"$SRC/$3"
}

for f in platform.dump knowledge.dump files.tgz; do
  [[ -s "$SRC/$f" ]] || fail "thiếu $f trong $SRC"
done
step "Kiểm tra checksum"
(cd "$SRC" && sha256sum --check --quiet SHA256SUMS) || fail "checksum không khớp — bản sao lưu hỏng"

if [[ "${2:-}" != "--yes" ]]; then
  read -r -p "Khôi phục $SRC sẽ GHI ĐÈ Postgres, tệp tài liệu và Qdrant hiện tại. Gõ 'restore' để tiếp tục: " answer
  [[ "$answer" == "restore" ]] || fail "đã huỷ"
fi

step "Dừng service ứng dụng (tránh ghi trong lúc khôi phục)"
dc stop "${APP_SERVICES[@]}" >/dev/null
dc up -d --wait postgres redis qdrant >/dev/null

for db in platform knowledge; do
  step "pg_restore $db"
  dc exec -T postgres pg_restore -U postgres --clean --if-exists --exit-on-error -d "$db" <"$SRC/$db.dump"
done

step "Tệp tài liệu gốc"
untar_volume platform-api /data/files files.tgz

if [[ -s "$SRC/qdrant.tgz" ]]; then
  step "Qdrant"
  dc stop qdrant >/dev/null
  untar_volume qdrant /qdrant/storage qdrant.tgz
  dc up -d --wait qdrant >/dev/null
else
  step "⚠ Bản sao lưu không có Qdrant: sau khi khởi động, lập chỉ mục lại tài liệu (UI → Kho tài liệu → "Lập chỉ mục lại tất cả", hoặc POST /api/v1/knowledge-bases/reindex)"
fi

step "Khởi động lại ứng dụng"
dc up -d "${APP_SERVICES[@]}" >/dev/null
step "Xong. Kiểm tra: ./scripts/smoke-test.sh"
