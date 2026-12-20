import type { ApiKey } from './api/types'

/** Đường dẫn chat công khai (CF-60) — cùng origin với Studio. */
export const PUBLIC_CHAT_PATH = '/api/public/v1/chat'

/** Ví dụ gọi API cho hộp "khoá vừa tạo". `-N` để curl in từng event SSE ngay khi tới. */
export function curlExample(origin: string, secret: string): string {
  const base = origin.replace(/\/+$/, '')
  return [
    `curl -N ${base}${PUBLIC_CHAT_PATH} \\`,
    `  -H "Authorization: Bearer ${secret}" \\`,
    `  -H "Content-Type: application/json" \\`,
    `  -d '{"message": "Xin chào"}'`,
  ].join('\n')
}

/** Phần hiển thị được của khoá (không bao giờ có bí mật). */
export function maskedKey(key: Pick<ApiKey, 'prefix'>): string {
  return `tcb_${key.prefix}_…`
}

export type ApiKeyStatus = 'active' | 'unused' | 'revoked'

export function keyStatus(key: Pick<ApiKey, 'revokedAt' | 'lastUsedAt'>): ApiKeyStatus {
  if (key.revokedAt) return 'revoked'
  return key.lastUsedAt ? 'active' : 'unused'
}
