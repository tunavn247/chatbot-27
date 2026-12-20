import type { PromptVersionStats } from './api/types'

/** Tỉ lệ 👍 trên tổng đánh giá, null khi chưa có đánh giá nào. */
export function satisfaction(stats: Pick<PromptVersionStats, 'thumbsUp' | 'thumbsDown'>): number | null {
  const rated = stats.thumbsUp + stats.thumbsDown
  return rated === 0 ? null : stats.thumbsUp / rated
}

/** "12%" — hoặc "—" khi không có mẫu. */
export function formatRate(value: number | null): string {
  return value === null ? '—' : `${Math.round(value * 100)}%`
}

/** Tỉ lệ câu trả lời fallback / lỗi trên tổng câu trả lời của phiên bản. */
export function failureRate(stats: Pick<PromptVersionStats, 'replies' | 'fallbacks' | 'failures'>): number | null {
  return stats.replies === 0 ? null : (stats.fallbacks + stats.failures) / stats.replies
}

/** Một dòng xem trước của prompt (gộp khoảng trắng, cắt theo số ký tự). */
export function promptPreview(prompt: string, max = 90): string {
  const flat = prompt.replace(/\s+/g, ' ').trim()
  if (!flat) return '(trống)'
  return flat.length > max ? `${flat.slice(0, max - 1)}…` : flat
}

/**
 * Cảnh báo mẫu nhỏ khi so A/B: dưới {@link MIN_RATED} đánh giá ở một bên thì chênh lệch chưa nói lên gì.
 */
export const MIN_RATED = 30

export function sampleTooSmall(...sides: Pick<PromptVersionStats, 'thumbsUp' | 'thumbsDown'>[]): boolean {
  return sides.some((s) => s.thumbsUp + s.thumbsDown < MIN_RATED)
}

/** Tỉ lệ hợp lệ cho thử nghiệm A/B: số nguyên 1–99. */
export function validPercent(value: string): number | null {
  if (!/^\d{1,2}$/.test(value.trim())) return null
  const n = Number(value)
  return n >= 1 && n <= 99 ? n : null
}
