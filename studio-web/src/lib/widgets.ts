import type { ChatWidget } from './api/types'

export const DEFAULT_WIDGET_COLOR = '#2563eb'

/** Đoạn mã dán vào website: widget.js do chính Studio (cùng origin với API) phục vụ. */
export function embedSnippet(studioOrigin: string, publicKey: string): string {
  const base = studioOrigin.replace(/\/+$/, '')
  return `<script src="${base}/widget/widget.js" data-widget-key="${publicKey}" async></script>`
}

/**
 * Origin từ ô nhập (mỗi dòng / dấu phẩy một cái): chuẩn hoá `scheme://host[:port]`, bỏ trùng. Kiểm tra cuối cùng ở
 * server — đây chỉ để báo lỗi sớm.
 */
export function parseOrigins(text: string): { origins: string[]; invalid: string[] } {
  const origins: string[] = []
  const invalid: string[] = []
  for (const raw of text.split(/[\n,]/)) {
    const value = raw.trim()
    if (!value) continue
    const origin = normalizeOrigin(value)
    if (origin === null) invalid.push(value)
    else if (!origins.includes(origin)) origins.push(origin)
  }
  return { origins, invalid }
}

export function normalizeOrigin(value: string): string | null {
  const trimmed = value.trim().replace(/\/$/, '')
  if (!/^https?:\/\/[^/?#@*\s]+$/i.test(trimmed)) return null
  try {
    const url = new URL(trimmed)
    return url.origin === 'null' ? null : url.origin
  } catch {
    return null
  }
}

export function isValidColor(value: string): boolean {
  return /^#[0-9a-f]{6}$/i.test(value.trim())
}

export type WidgetStatus = 'active' | 'disabled'

export function widgetStatus(widget: Pick<ChatWidget, 'disabledAt'>): WidgetStatus {
  return widget.disabledAt ? 'disabled' : 'active'
}
