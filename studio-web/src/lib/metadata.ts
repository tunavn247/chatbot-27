/**
 * CF-24 — metadata tài liệu ở phía web. Chuẩn hoá giống `DocumentLabels` của platform-api (máy chủ vẫn là nơi quyết
 * định; ở đây chỉ để hiển thị, bỏ trùng và báo lỗi sớm): NFC → bỏ ký tự điều khiển → gộp khoảng trắng → trim.
 */
import type { DocumentFilter, DocumentMetadataInput, KnowledgeDocument } from './api/types'

export const MAX_LABEL_LENGTH = 50
export const MAX_LABELS = 20

/** Chuẩn hoá chung; `''` nếu rỗng. */
export function cleanLabel(value: string): string {
  return value
    .normalize('NFC')
    .replace(/[\u0000-\u001f\u007f]/g, ' ') // eslint-disable-line no-control-regex
    .replace(/[ \t\n\v\f\r]+/g, ' ')
    .trim()
}

/** Khoá so khớp không phân biệt hoa thường (loại văn bản). */
export const labelKey = (value: string) => cleanLabel(value).toLowerCase()

/** Tag nhập cách nhau bằng dấu phẩy → lowercase, bỏ rỗng/trùng, giữ thứ tự. */
export function parseTags(input: string): string[] {
  return uniqueBy(
    input.split(',').map((t) => cleanLabel(t).toLowerCase()).filter(Boolean),
    (t) => t,
  )
}

/** Danh sách loại văn bản: bỏ rỗng, bỏ trùng không phân biệt hoa thường, giữ cách viết đầu tiên. */
export function uniqueDocTypes(values: string[]): string[] {
  return uniqueBy(values.map(cleanLabel).filter(Boolean), (v) => v.toLowerCase())
}

function uniqueBy(values: string[], key: (v: string) => string): string[] {
  const seen = new Set<string>()
  return values.filter((v) => {
    const k = key(v)
    if (seen.has(k)) return false
    seen.add(k)
    return true
  })
}

export interface MetadataForm {
  docType: string
  tags: string
  effectiveFrom: string
  effectiveTo: string
}

export const metadataFormOf = (d: KnowledgeDocument): MetadataForm => ({
  docType: d.docType ?? '',
  tags: d.tags.join(', '),
  effectiveFrom: d.effectiveFrom ?? '',
  effectiveTo: d.effectiveTo ?? '',
})

/** Form → body PUT; trả thông báo lỗi tiếng Việt nếu sai (cùng giới hạn với máy chủ). */
export function toMetadataInput(form: MetadataForm): { input: DocumentMetadataInput } | { error: string } {
  const docType = cleanLabel(form.docType)
  const tags = parseTags(form.tags)
  if (docType.length > MAX_LABEL_LENGTH) return { error: `Loại văn bản tối đa ${MAX_LABEL_LENGTH} ký tự.` }
  const longTag = tags.find((t) => t.length > MAX_LABEL_LENGTH)
  if (longTag) return { error: `Tag tối đa ${MAX_LABEL_LENGTH} ký tự: "${longTag}".` }
  if (tags.length > MAX_LABELS) return { error: `Tối đa ${MAX_LABELS} tag.` }
  if (form.effectiveFrom && form.effectiveTo && form.effectiveFrom > form.effectiveTo) {
    return { error: 'Ngày bắt đầu hiệu lực phải trước hoặc bằng ngày hết hiệu lực.' }
  }
  return {
    input: { docType: docType || null, tags, effectiveFrom: form.effectiveFrom || null, effectiveTo: form.effectiveTo || null },
  }
}

export type Effectiveness = 'always' | 'active' | 'upcoming' | 'expired'

/** Trạng thái hiệu lực tại ngày `today` (`YYYY-MM-DD`); hai đầu tính cả ngày biên, không có ngày = luôn hiệu lực. */
export function effectiveness(d: Pick<KnowledgeDocument, 'effectiveFrom' | 'effectiveTo'>, today: string): Effectiveness {
  if (!d.effectiveFrom && !d.effectiveTo) return 'always'
  if (d.effectiveFrom && today < d.effectiveFrom) return 'upcoming'
  if (d.effectiveTo && today > d.effectiveTo) return 'expired'
  return 'active'
}

/** Ngày hôm nay theo giờ máy người dùng, dạng `YYYY-MM-DD`. */
export function localToday(now = new Date()): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`
}

/** `2026-01-31` → `31/01/2026`. */
export const formatIsoDate = (iso: string) => iso.split('-').reverse().join('/')

/** Mô tả khoảng hiệu lực ngắn gọn, hoặc null nếu không giới hạn. */
export function describeEffectiveRange(d: Pick<KnowledgeDocument, 'effectiveFrom' | 'effectiveTo'>): string | null {
  if (d.effectiveFrom && d.effectiveTo) return `${formatIsoDate(d.effectiveFrom)} – ${formatIsoDate(d.effectiveTo)}`
  if (d.effectiveFrom) return `từ ${formatIsoDate(d.effectiveFrom)}`
  if (d.effectiveTo) return `đến ${formatIsoDate(d.effectiveTo)}`
  return null
}

export interface DocumentListFilter {
  tag: string
  docType: string
}

/** Lọc danh sách tài liệu phía client: tag khớp chính xác (đã chuẩn hoá), loại văn bản không phân biệt hoa thường. */
export function filterDocuments<T extends Pick<KnowledgeDocument, 'tags' | 'docType'>>(docs: T[], f: DocumentListFilter): T[] {
  const tag = f.tag ? cleanLabel(f.tag).toLowerCase() : ''
  const type = f.docType ? labelKey(f.docType) : ''
  return docs.filter((d) => (!tag || d.tags.includes(tag)) && (!type || (d.docType !== null && labelKey(d.docType) === type)))
}

/** Gợi ý cho bộ lọc danh sách, lấy từ chính các tài liệu đang hiển thị. */
export function listFacets(docs: Pick<KnowledgeDocument, 'tags' | 'docType'>[]): { tags: string[]; docTypes: string[] } {
  const collator = new Intl.Collator('vi')
  return {
    tags: [...new Set(docs.flatMap((d) => d.tags))].sort(collator.compare),
    docTypes: uniqueDocTypes(docs.flatMap((d) => (d.docType ? [d.docType] : []))).sort(collator.compare),
  }
}

export const EMPTY_FILTER: DocumentFilter = { tags: [], docTypes: [], effectiveOnly: false }

export const isFilterActive = (f: DocumentFilter | null | undefined) =>
  !!f && (f.tags.length > 0 || f.docTypes.length > 0 || f.effectiveOnly)

/** Mô tả bộ lọc của trợ lý để hiện trên thẻ, null nếu không lọc. */
export function describeFilter(f: DocumentFilter | null | undefined): string | null {
  if (!f || !isFilterActive(f)) return null
  const parts: string[] = []
  if (f.docTypes.length) parts.push(`loại: ${f.docTypes.join(', ')}`)
  if (f.tags.length) parts.push(`tag: ${f.tags.join(', ')}`)
  if (f.effectiveOnly) parts.push('còn hiệu lực')
  return parts.join(' · ')
}

/** Gộp facets của nhiều kho (gợi ý cho form trợ lý). */
export function mergeFacets(list: ({ tags: string[]; docTypes: string[] } | undefined)[]): { tags: string[]; docTypes: string[] } {
  const present = list.filter((f): f is { tags: string[]; docTypes: string[] } => !!f)
  const collator = new Intl.Collator('vi')
  return {
    tags: [...new Set(present.flatMap((f) => f.tags))].sort(collator.compare),
    docTypes: uniqueDocTypes(present.flatMap((f) => f.docTypes)).sort(collator.compare),
  }
}
