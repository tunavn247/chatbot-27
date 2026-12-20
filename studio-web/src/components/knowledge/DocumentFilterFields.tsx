import { useQueries } from '@tanstack/react-query'
import { Plus, X } from 'lucide-react'
import { useId, useState, type KeyboardEvent } from 'react'
import { Button, ErrorNote, Input } from '@/components/ui'
import { knowledgeApi } from '@/lib/api/endpoints'
import type { DocumentFilter } from '@/lib/api/types'
import { cleanLabel, MAX_LABEL_LENGTH, MAX_LABELS, mergeFacets, uniqueDocTypes } from '@/lib/metadata'
import { queryKeys } from '@/lib/queries'

/**
 * CF-24: mục "Lọc tài liệu" trong form trợ lý. Gợi ý = loại/tag đang dùng trong các kho đã chọn; nhập thêm được
 * (tài liệu tải lên sau có thể dùng nhãn mới).
 */
export function DocumentFilterFields({
  value,
  onChange,
  knowledgeBaseIds,
}: {
  value: DocumentFilter
  onChange: (next: DocumentFilter) => void
  knowledgeBaseIds: string[]
}) {
  const facetQueries = useQueries({
    queries: knowledgeBaseIds.map((id) => ({
      queryKey: queryKeys.documentFacets(id),
      queryFn: () => knowledgeApi.facets(id),
    })),
  })
  const facets = mergeFacets(facetQueries.map((q) => q.data))
  const loading = facetQueries.some((q) => q.isPending)
  const error = facetQueries.find((q) => q.error)?.error

  return (
    <fieldset className="space-y-3 sm:col-span-2">
      <legend className="mb-1 text-sm font-medium text-slate-700">Lọc tài liệu khi truy xuất</legend>
      <p className="text-xs text-slate-500">
        Chỉ tìm trong tài liệu khớp mọi điều kiện đã đặt (trong mỗi nhóm: khớp một giá trị là đủ). Để trống = dùng mọi tài liệu
        của các kho đã chọn.
      </p>
      <LabelPicker
        label="Loại văn bản"
        selected={value.docTypes}
        suggestions={facets.docTypes}
        normalize={cleanLabel}
        dedupe={uniqueDocTypes}
        onChange={(docTypes) => onChange({ ...value, docTypes })}
      />
      <LabelPicker
        label="Tag"
        selected={value.tags}
        suggestions={facets.tags}
        normalize={(v) => cleanLabel(v).toLowerCase()}
        dedupe={(list) => [...new Set(list)]}
        forbidComma
        onChange={(tags) => onChange({ ...value, tags })}
      />
      <label className="flex items-center gap-2 text-sm">
        <input
          type="checkbox"
          checked={value.effectiveOnly}
          onChange={(e) => onChange({ ...value, effectiveOnly: e.target.checked })}
        />
        Chỉ tài liệu còn hiệu lực
        <span className="text-xs text-slate-500">(tài liệu không đặt ngày hiệu lực luôn được dùng)</span>
      </label>
      {loading && knowledgeBaseIds.length > 0 && <p className="text-xs text-slate-400">Đang tải gợi ý…</p>}
      {!loading && knowledgeBaseIds.length > 0 && facets.tags.length === 0 && facets.docTypes.length === 0 && (
        <p className="text-xs text-slate-500">Các kho đã chọn chưa có tài liệu nào được phân loại.</p>
      )}
      <ErrorNote error={error} />
    </fieldset>
  )
}

function LabelPicker({
  label,
  selected,
  suggestions,
  normalize,
  dedupe,
  forbidComma = false,
  onChange,
}: {
  label: string
  selected: string[]
  suggestions: string[]
  normalize: (value: string) => string
  dedupe: (values: string[]) => string[]
  forbidComma?: boolean
  onChange: (next: string[]) => void
}) {
  const id = useId()
  const [draft, setDraft] = useState('')
  const [problem, setProblem] = useState<string | null>(null)
  const chosenKeys = new Set(selected.map((s) => s.toLowerCase()))
  const remaining = suggestions.filter((s) => !chosenKeys.has(s.toLowerCase()))

  function add(raw: string) {
    const value = normalize(raw)
    if (!value) return
    if (forbidComma && value.includes(',')) return setProblem(`${label} không được chứa dấu phẩy.`)
    if (value.length > MAX_LABEL_LENGTH) return setProblem(`${label} tối đa ${MAX_LABEL_LENGTH} ký tự.`)
    const next = dedupe([...selected, value])
    if (next.length > MAX_LABELS) return setProblem(`Tối đa ${MAX_LABELS} giá trị.`)
    setProblem(null)
    setDraft('')
    onChange(next)
  }

  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'Enter') {
      e.preventDefault() // không gửi cả form trợ lý
      add(draft)
    }
  }

  return (
    <div className="space-y-1">
      <label htmlFor={id} className="block text-sm text-slate-700">
        {label}
      </label>
      <div className="flex flex-wrap items-center gap-1">
        {selected.map((s) => (
          <span key={s} className="inline-flex items-center gap-1 rounded-md bg-sky-50 px-2 py-0.5 text-xs font-medium text-sky-800 ring-1 ring-sky-600/20 ring-inset">
            {s}
            <button
              type="button"
              aria-label={`Bỏ ${s}`}
              className="rounded text-sky-700 hover:text-sky-950"
              onClick={() => onChange(selected.filter((x) => x !== s))}
            >
              <X className="size-3" />
            </button>
          </span>
        ))}
        {selected.length === 0 && <span className="text-xs text-slate-400">Không lọc</span>}
      </div>
      <div className="flex gap-2">
        <Input
          id={id}
          value={draft}
          placeholder="Nhập rồi nhấn Enter"
          onChange={(e) => {
            setProblem(null)
            setDraft(e.target.value)
          }}
          onKeyDown={onKeyDown}
        />
        <Button variant="secondary" onClick={() => add(draft)} disabled={!draft.trim()}>
          Thêm
        </Button>
      </div>
      {problem && <p className="text-xs text-red-600">{problem}</p>}
      {remaining.length > 0 && (
        <div className="flex flex-wrap gap-1" aria-label={`${label} gợi ý`}>
          {remaining.slice(0, 20).map((s) => (
            <button
              key={s}
              type="button"
              className="inline-flex items-center gap-1 rounded-md border border-slate-200 px-2 py-0.5 text-xs text-slate-600 hover:bg-slate-50"
              onClick={() => add(s)}
            >
              <Plus className="size-3" aria-hidden /> {s}
            </button>
          ))}
        </div>
      )}
    </div>
  )
}
