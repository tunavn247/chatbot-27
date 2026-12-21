#!/usr/bin/env bash
# Smoke test end-to-end qua studio-web (Caddy → platform-api → knowledge-engine), dùng provider MOCK (không cần API key).
#   ./scripts/smoke-test.sh [BASE_URL]      (mặc định http://localhost:3000)
# Yêu cầu: curl, python3 (hoặc python). Stack đã chạy: docker compose --profile app up -d
set -euo pipefail

BASE="${1:-http://localhost:3000}"
# Trên Windows, `python3` có thể là stub Microsoft Store (tồn tại nhưng không chạy được) → thử chạy thật.
PY=""
for candidate in python3 python; do
  if "$candidate" -c 'import sys' >/dev/null 2>&1; then PY="$candidate"; break; fi
done
[ -n "$PY" ] || { echo "Cần python3 hoặc python" >&2; exit 1; }
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
JAR="$WORK/cookies"

json() { "$PY" -c "import sys,json; d=json.load(sys.stdin); print($1)"; }
step() { printf '\n▶ %s\n' "$*"; }
fail() { printf '✗ %s\n' "$*" >&2; exit 1; }

api() { # api METHOD PATH [JSON]
  local method="$1" path="$2" body="${3:-}"
  local args=(-sS -X "$method" -b "$JAR" -c "$JAR" -w '\n%{http_code}')
  [[ -n "${TOKEN:-}" ]] && args+=(-H "Authorization: Bearer $TOKEN")
  # Body qua stdin: curl.exe (Git Bash/Windows) đọc đối số theo code page ANSI → làm hỏng UTF-8 tiếng Việt.
  [[ -n "$body" ]] && args+=(-H 'Content-Type: application/json' --data-binary @-)
  local out; out="$(printf '%s' "$body" | curl "${args[@]}" "$BASE$path")"
  STATUS="${out##*$'\n'}"; BODY="${out%$'\n'*}"
}

step "Chờ platform-api sẵn sàng qua $BASE"
for _ in $(seq 1 60); do
  code="$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/api/v1/auth/refresh" || true)"
  [[ "$code" == "401" ]] && break
  sleep 2
done
[[ "$code" == "401" ]] || fail "platform-api chưa phản hồi (HTTP $code)"

EMAIL="smoke-$(date +%s)-$RANDOM@example.com"
step "Đăng ký $EMAIL"
api POST /api/v1/auth/register "{\"email\":\"$EMAIL\",\"password\":\"smoke-password-1\",\"displayName\":\"Smoke\"}"
[[ "$STATUS" == 201 ]] || fail "register HTTP $STATUS: $BODY"
TOKEN="$(json "d['accessToken']" <<<"$BODY")"
grep -q refresh_token "$JAR" || fail "không nhận cookie refresh_token"

step "Refresh token (cookie HttpOnly)"
api POST /api/v1/auth/refresh
[[ "$STATUS" == 200 ]] || fail "refresh HTTP $STATUS"
TOKEN="$(json "d['accessToken']" <<<"$BODY")"

step "Tạo kết nối Mock"
api POST /api/v1/provider-connections '{"name":"Mock","preset":"mock","type":"MOCK"}'
[[ "$STATUS" == 201 ]] || fail "provider HTTP $STATUS: $BODY"
PROVIDER="$(json "d['id']" <<<"$BODY")"

step "Kiểm tra kết nối (chat + embedding qua knowledge-engine — chờ engine chạy xong migration)"
for _ in $(seq 1 45); do
  api POST "/api/v1/provider-connections/$PROVIDER/test" '{"kind":"embedding","model":"mock-embedding","dimensions":256}'
  [[ "$STATUS" == 200 && "$(json "d['ok']" <<<"$BODY")" == True ]] && break
  sleep 2
done
[[ "$STATUS" == 200 && "$(json "d['ok']" <<<"$BODY")" == True ]] || fail "test embedding: $STATUS $BODY"

step "Tạo kho tài liệu"
api POST /api/v1/knowledge-bases "{\"name\":\"Smoke KB\",\"embeddingConnectionId\":\"$PROVIDER\",\"embeddingModel\":\"mock-embedding\",\"embeddingDimensions\":256}"
[[ "$STATUS" == 201 ]] || fail "kb HTTP $STATUS: $BODY"
KB="$(json "d['id']" <<<"$BODY")"

step "Tải tài liệu"
cat >"$WORK/quy-che.md" <<'DOC'
# Quy chế nhân sự

## Điều 5. Thời gian thử việc
Thời gian thử việc tối đa là 60 ngày đối với vị trí chuyên môn kỹ thuật và 30 ngày đối với các vị trí khác.

## Điều 6. Nghỉ phép năm
Người lao động làm đủ 12 tháng được nghỉ 12 ngày phép năm hưởng nguyên lương.
DOC
out="$(curl -sS -w '\n%{http_code}' -H "Authorization: Bearer $TOKEN" -F "file=@-;filename=quy-che.md;type=text/markdown" "$BASE/api/v1/knowledge-bases/$KB/documents" <"$WORK/quy-che.md")"
[[ "${out##*$'\n'}" == 201 ]] || fail "upload: $out"

step "Chờ worker index (READY)"
for _ in $(seq 1 60); do
  api GET "/api/v1/knowledge-bases/$KB/documents"
  DOC_STATUS="$(json "d[0]['status']" <<<"$BODY")"
  [[ "$DOC_STATUS" == READY || "$DOC_STATUS" == FAILED ]] && break
  sleep 2
done
[[ "$DOC_STATUS" == READY ]] || fail "tài liệu $DOC_STATUS: $BODY"
echo "  chunks: $(json "d[0]['chunkCount']" <<<"$BODY")"

step "Tạo trợ lý"
api POST /api/v1/assistants "{\"name\":\"Smoke\",\"chatConnectionId\":\"$PROVIDER\",\"chatModel\":\"mock-chat\",\"knowledgeBaseIds\":[\"$KB\"],\"scoreThreshold\":0.1}"
[[ "$STATUS" == 201 ]] || fail "assistant HTTP $STATUS: $BODY"
ASSISTANT="$(json "d['id']" <<<"$BODY")"

step "Chat SSE"
printf '%s' "{\"assistantId\":\"$ASSISTANT\",\"message\":\"Thời gian thử việc tối đa là bao lâu?\"}" |
  curl -sS -N --max-time 60 -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
    -H 'Accept: text/event-stream' --data-binary @- "$BASE/api/v1/chat/stream" >"$WORK/sse.txt"
{ grep -oE '^event: ?[a-z_]+' "$WORK/sse.txt" || true; } | sed -E 's/event: ?//' | uniq -c | sed 's/^/  /'
grep -qE '^event: ?done' "$WORK/sse.txt" || fail "không có event done: $(cat "$WORK/sse.txt")"
DONE="$(grep -A1 -E '^event: ?done' "$WORK/sse.txt" | grep -E '^data:' | sed -E 's/^data: ?//')"
echo "  status: $(json "d['status']" <<<"$DONE")"
echo "  answer: $(json "d['answer'][:160]" <<<"$DONE")"
[[ "$(json "'messageId' in d" <<<"$DONE")" == True ]] || fail "done thiếu messageId"
[[ "$(json "d['status']" <<<"$DONE")" == COMPLETED ]] || fail "status không phải COMPLETED"
grep -q '60' <<<"$DONE" || fail "câu trả lời không chứa thông tin '60 ngày'"

step "Lịch sử hội thoại"
CONV="$(json "d['conversationId']" <<<"$DONE")"
api GET "/api/v1/conversations/$CONV/messages"
[[ "$STATUS" == 200 && "$(json "len(d)" <<<"$BODY")" == 2 ]] || fail "messages: $STATUS $BODY"

step "Widget nhúng web (CF-61)"
WIDGET_ORIGIN="https://smoke.example.com"
api POST /api/v1/widgets "{\"name\":\"Smoke widget\",\"assistantId\":\"$ASSISTANT\",\"allowedOrigins\":[\"$WIDGET_ORIGIN\"]}"
[[ "$STATUS" == 201 ]] || fail "widget HTTP $STATUS: $BODY"
WKEY="$(json "d['publicKey']" <<<"$BODY")"
code="$(curl -s -o "$WORK/widget.js" -w '%{http_code}' "$BASE/widget/widget.js")"
[[ "$code" == 200 && -s "$WORK/widget.js" ]] || fail "widget.js HTTP $code"
code="$(curl -s -o /dev/null -w '%{http_code}' -H 'Origin: https://evil.example.com' "$BASE/api/public/v1/widgets/$WKEY/config")"
[[ "$code" == 403 ]] || fail "origin lạ phải bị chặn (403), nhận $code"
VISITOR="$(curl -sS -X POST -H "Origin: $WIDGET_ORIGIN" "$BASE/api/public/v1/widgets/$WKEY/sessions" | json "d['visitorToken']")"
printf '%s' '{"message":"Thời gian thử việc tối đa là bao lâu?"}' |
  curl -sS -N --max-time 60 -H "Origin: $WIDGET_ORIGIN" -H "Authorization: Bearer $VISITOR" \
    -H 'Content-Type: application/json' -H 'Accept: text/event-stream' --data-binary @- \
    "$BASE/api/public/v1/widgets/$WKEY/chat" >"$WORK/widget-sse.txt"
grep -qE '^event: ?done' "$WORK/widget-sse.txt" || fail "widget chat không có event done: $(cat "$WORK/widget-sse.txt")"
echo "  widget.js $(wc -c <"$WORK/widget.js") byte · origin lạ 403 · chat khách OK"

printf '\n✓ Smoke test thành công\n'
