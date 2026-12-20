/** Tiền tố href cho trích dẫn để renderer markdown nhận ra: `[1]` → `[[1]](#cite-1)`. */
export const CITE_PREFIX = '#cite-'

/**
 * Biến marker trích dẫn `[n]` / `[n, m]` trong câu trả lời thành link markdown, bỏ qua code (``` và `inline`)
 * và các link sẵn có `[text](url)`. Chỉ nhận số có trong `valid` (nếu truyền) để không tạo chip giả.
 */
export function linkCitations(markdown: string, valid?: ReadonlySet<number>): string {
  const parts = markdown.split(/(```[\s\S]*?(?:```|$)|`[^`\n]*`)/g)
  return parts
    .map((part, i) => {
      if (i % 2 === 1) return part // code
      return part.replace(/\[(\d{1,3}(?:\s*,\s*\d{1,3})*)\](?!\()/g, (whole, list: string) => {
        const numbers = list.split(',').map((n) => Number.parseInt(n.trim(), 10))
        if (valid && numbers.some((n) => !valid.has(n))) return whole
        return numbers.map((n) => `[[${n}]](${CITE_PREFIX}${n})`).join('')
      })
    })
    .join('')
}

export function citationIndex(href: string | undefined): number | null {
  if (!href?.startsWith(CITE_PREFIX)) return null
  const n = Number.parseInt(href.slice(CITE_PREFIX.length), 10)
  return Number.isFinite(n) ? n : null
}
