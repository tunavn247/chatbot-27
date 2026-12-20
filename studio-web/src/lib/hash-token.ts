/**
 * Token trong link email nằm ở fragment (`/invite#token=…` — CF-01, `/reset-password#token=…` — CF-03): trình duyệt
 * không gửi fragment lên máy chủ nên token không vào log truy cập.
 */
export function tokenFromHash(hash: string): string | null {
  const token = new URLSearchParams(hash.replace(/^#/, '')).get('token')?.trim()
  return token ? token : null
}
