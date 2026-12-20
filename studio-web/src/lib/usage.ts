import type { CostAmount, ModelPrice, UsageRange } from './api/types'

/** CF-15: kỳ xem nhanh trên dashboard usage. */
export type UsagePeriodKey = '7d' | '30d' | '90d' | 'month'

export const USAGE_PERIODS: { key: UsagePeriodKey; label: string }[] = [
  { key: '7d', label: '7 ngày' },
  { key: '30d', label: '30 ngày' },
  { key: '90d', label: '90 ngày' },
  { key: 'month', label: 'Tháng này' },
]

/** Múi giờ IANA của trình duyệt (backend chia ngày theo múi giờ này). */
export function browserTimeZone(): string {
  return Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'
}

/** Ngày `yyyy-MM-dd` của thời điểm `now` tại múi giờ `tz`. */
export function localDate(now: Date, tz: string): string {
  // en-CA định dạng sẵn yyyy-MM-dd.
  return new Intl.DateTimeFormat('en-CA', { timeZone: tz, year: 'numeric', month: '2-digit', day: '2-digit' }).format(now)
}

/** Cộng/trừ ngày trên chuỗi `yyyy-MM-dd` (tính theo lịch, không phụ thuộc múi giờ máy). */
export function addDays(date: string, days: number): string {
  const [y = 1970, m = 1, d = 1] = date.split('-').map(Number)
  return new Date(Date.UTC(y, m - 1, d + days)).toISOString().slice(0, 10)
}

/** Khoảng `[from, to]` (bao gồm) của kỳ, kết thúc hôm nay theo `tz`. */
export function periodRange(period: UsagePeriodKey, now: Date, tz: string): UsageRange {
  const to = localDate(now, tz)
  const from =
    period === 'month' ? `${to.slice(0, 8)}01` : addDays(to, -({ '7d': 7, '30d': 30, '90d': 90 }[period] - 1))
  return { from, to, tz }
}

// ---------------------------------------------------------------- định dạng (vi-VN)

const integer = new Intl.NumberFormat('vi-VN')
const compact = new Intl.NumberFormat('vi-VN', { notation: 'compact', maximumFractionDigits: 1 })

export function formatNumber(value: number): string {
  return integer.format(value)
}

/** Số gọn cho trục biểu đồ (vd. 1,2 Tr). */
export function formatCompact(value: number): string {
  return compact.format(value)
}

/**
 * Số tiền theo đơn vị tiền. Số rất nhỏ (< 1) giữ 3 chữ số có nghĩa — chi phí một ngày có thể chỉ vài phần nghìn USD.
 * Mã tiền tệ lạ với Intl → "1,5 ABC".
 */
export function formatCost(amount: number, currency: string): string {
  const small = amount !== 0 && Math.abs(amount) < 1
  try {
    return new Intl.NumberFormat('vi-VN', {
      style: 'currency',
      currency,
      ...(small ? { maximumSignificantDigits: 3 } : {}),
    }).format(amount)
  } catch {
    const number = new Intl.NumberFormat('vi-VN', small ? { maximumSignificantDigits: 3 } : { maximumFractionDigits: 2 })
    return `${number.format(amount)} ${currency}`
  }
}

/** Nhiều đơn vị tiền → nối bằng " + " (không quy đổi). Rỗng → "—". */
export function formatCosts(costs: CostAmount[]): string {
  return costs.length === 0 ? '—' : costs.map((c) => formatCost(c.amount, c.currency)).join(' + ')
}

/** Ngày `yyyy-MM-dd` → `dd/MM`. */
export function formatShortDate(date: string): string {
  return `${date.slice(8, 10)}/${date.slice(5, 7)}`
}

/** Ngày `yyyy-MM-dd` → `dd/MM/yyyy`. */
export function formatDate(date: string): string {
  return `${formatShortDate(date)}/${date.slice(0, 4)}`
}

export function costIn(costs: CostAmount[], currency: string): number {
  return costs.find((c) => c.currency === currency)?.amount ?? 0
}

// ---------------------------------------------------------------- biểu đồ

/** Cận trên "đẹp" (1 · 2 · 2,5 · 5 · 10 × 10^k) ≥ `max`; 0 → 1 để trục không suy biến. */
export function niceMax(max: number): number {
  if (!Number.isFinite(max) || max <= 0) return 1
  const magnitude = 10 ** Math.floor(Math.log10(max))
  for (const step of [1, 2, 2.5, 5, 10]) {
    if (step * magnitude >= max) return step * magnitude
  }
  return 10 * magnitude
}

/** Vạch chia đều từ 0 tới `niceMax(max)`. */
export function axisTicks(max: number, count = 4): number[] {
  const top = niceMax(max)
  return Array.from({ length: count + 1 }, (_, i) => (top * i) / count)
}

/** Chỉ số các nhãn trục X được hiển thị (tối đa `maxLabels`, luôn gồm nhãn đầu). */
export function labelIndexes(length: number, maxLabels = 8): number[] {
  if (length <= 0) return []
  const step = Math.max(1, Math.ceil(length / maxLabels))
  const indexes: number[] = []
  for (let i = 0; i < length; i += step) indexes.push(i)
  return indexes
}

// ---------------------------------------------------------------- bảng giá

/** Giá mỗi 1 triệu token: số ≥ 0, ≤ 1.000.000, tối đa 6 chữ số thập phân; chấp nhận dấu phẩy thập phân. */
export function parsePrice(text: string): { value: number } | { error: string } {
  const normalized = text.trim().replace(',', '.')
  if (!/^\d+(\.\d+)?$/.test(normalized)) return { error: 'Nhập số không âm (vd. 2.5)' }
  const decimals = normalized.split('.')[1]?.length ?? 0
  if (decimals > 6) return { error: 'Tối đa 6 chữ số thập phân' }
  const value = Number(normalized)
  if (value > 1_000_000) return { error: 'Tối đa 1.000.000' }
  return { value }
}

/**
 * Gợi ý model cho bảng giá: model đã dùng mà chưa có giá trước, rồi model chat của catalog preset; bỏ model đã có giá
 * và trùng lặp.
 */
export function priceSuggestions(usedModels: string[], prices: ModelPrice[], catalogModels: string[]): string[] {
  const priced = new Set(prices.map((p) => p.model))
  const seen = new Set<string>()
  const result: string[] = []
  for (const model of [...usedModels, ...catalogModels]) {
    if (!model || priced.has(model) || seen.has(model)) continue
    seen.add(model)
    result.push(model)
  }
  return result
}

// ---------------------------------------------------------------- hạn mức token (CF-16)

export const MAX_TOKEN_LIMIT = 1_000_000_000_000

export const TOKEN_LIMIT_PRESETS = [1_000_000, 5_000_000, 20_000_000]

/** Số nguyên dương ≤ 10¹²; chấp nhận dấu chấm/phẩy/khoảng trắng phân tách hàng nghìn (vd. "5.000.000"). */
export function parseTokenLimit(text: string): { value: number } | { error: string } {
  const digits = text.trim().replace(/[.,\s]/g, '')
  if (!/^\d+$/.test(digits)) return { error: 'Nhập số token nguyên dương (vd. 5.000.000)' }
  const value = Number(digits)
  if (value < 1) return { error: 'Tối thiểu 1 token' }
  if (value > MAX_TOKEN_LIMIT) return { error: 'Tối đa 1.000.000.000.000 token' }
  return { value }
}

export type QuotaLevel = 'ok' | 'warning' | 'exceeded'

/** Phần trăm đã dùng (0–100, làm tròn xuống để 99,9 % không hiện thành 100 %). */
export function quotaPercent(used: number, limit: number): number {
  if (limit <= 0) return 100
  return Math.min(100, Math.floor((used / limit) * 100))
}

/** ≥ 100 % đỏ (lượt chat mới bị chặn), ≥ 80 % vàng. */
export function quotaLevel(used: number, limit: number): QuotaLevel {
  if (used >= limit) return 'exceeded'
  return used >= limit * 0.8 ? 'warning' : 'ok'
}
