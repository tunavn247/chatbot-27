#!/usr/bin/env bash
# Sao lưu toàn bộ dữ liệu của stack compose (CF-54):
#   - Postgres: pg_dump định dạng custom cho 2 DB `platform`, `knowledge` (giữ owner để restore đúng quyền).
#   - Tệp gốc người dùng tải lên (volume platform-files) — cần để "lập chỉ mục lại".
#     STORAGE_TYPE=s3: tệp nằm ở bucket, script KHÔNG sao lưu — dùng versioning/replication của nhà cung cấp.
#   - Qdrant: sao lưu NGUỘI volume storage (dừng qdrant vài giây–phút; chat tạm không truy xuất được).
#     Bỏ qua bằng SKIP_QDRANT=1 — khi đó khôi phục xong phải lập chỉ mục lại tài liệu (bảng chunks không lưu vector).
#   - Redis KHÔNG sao lưu: chỉ chứa hàng đợi/rate limit; tài liệu QUEUED/PROCESSING được platform-api tự đẩy lại.
#
#   ./scripts/backup.sh                     # → backups/<UTC timestamp>/
#   BACKUP_DIR=/mnt/backup BACKUP_KEEP=14 ./scripts/backup.sh
#
# Cron gợi ý (02:30 hằng đêm):  30 2 * * *  cd /opt/chatbot-infra && ./scripts/backup.sh >> backups/backup.log 2>&1
# Sau đó đồng bộ thư mục backup ra nơi khác máy chủ (S3/R2, rclone…). PLATFORM_ENCRYPTION_KEY KHÔNG nằm trong
# backup — phải lưu riêng, mất khoá = mất mọi API key đã lưu.
set -euo pipefail
export MSYS_NO_PATHCONV=1 # Git Bash trên Windows: không đổi /data/... thành C:/...

cd "$(dirname "$0")/.."
OUT_ROOT="${BACKUP_DIR:-./backups}"
KEEP="${BACKUP_KEEP:-7}"
HELPER_IMAGE="${BACKUP_HELPER_IMAGE:-alpine:3.22}"
TS="$(date -u +%Y%m%dT%H%M%SZ)"
OUT="$OUT_ROOT/$TS"

dc() { docker compose --profile app "$@"; }
step() { printf '[%s] %s\n' "$(date -u +%H:%M:%S)" "$*"; }
fail() { printf '✗ %s\n' "$*" >&2; exit 1; }
container() { # id container của service (kể cả đang dừng)
  local id; id="$(dc ps -aq "$1" | head -n1)"
  [[ -n "$id" ]] || fail "không tìm thấy container của service '$1' — stack đã được tạo chưa?"
  printf '%s' "$id"
}
tar_volume() { # tar_volume SERVICE PATH FILE — đọc volume qua container helper, không cần bind mount
  docker run --rm --volumes-from "$(container "$1")" "$HELPER_IMAGE" tar czf - -C "$2" . >"$OUT/$3"
}

mkdir -p "$OUT"
step "Sao lưu vào $OUT"

for db in platform knowledge; do
  step "pg_dump $db"
  dc exec -T postgres pg_dump -U postgres --format=custom "$db" >"$OUT/$db.dump"
  [[ -s "$OUT/$db.dump" ]] || fail "dump $db rỗng"
done

step "Tệp tài liệu gốc (platform-files)"
tar_volume platform-api /data/files files.tgz

if [[ "${SKIP_QDRANT:-0}" == "1" ]]; then
  step "Bỏ qua Qdrant (SKIP_QDRANT=1)"
else
  step "Qdrant: dừng → sao lưu volume → chạy lại"
  dc stop qdrant >/dev/null
  trap 'dc start qdrant >/dev/null || true' EXIT
  tar_volume qdrant /qdrant/storage qdrant.tgz
  dc start qdrant >/dev/null
  trap - EXIT
fi

(
  cd "$OUT"
  sha256sum -- * >SHA256SUMS
  printf 'created_at=%s\nqdrant=%s\n' "$TS" "$([[ -f qdrant.tgz ]] && echo yes || echo no)" >MANIFEST
)
step "Xong: $(du -sh "$OUT" | cut -f1)"

if [[ "$KEEP" =~ ^[0-9]+$ && "$KEEP" -gt 0 ]]; then
  mapfile -t old < <(find "$OUT_ROOT" -mindepth 1 -maxdepth 1 -type d -name '20*T*Z' | sort | head -n -"$KEEP")
  for dir in "${old[@]}"; do
    step "Xoá bản cũ $dir"
    rm -rf -- "$dir"
  done
fi
