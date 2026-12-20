import { clsx } from 'clsx'
import { FileText } from 'lucide-react'
import { useEffect, useRef } from 'react'
import type { Source } from '@/lib/api/types'

export function SourcesPanel({ sources, highlighted }: { sources: Source[]; highlighted: number | null }) {
  const refs = useRef(new Map<number, HTMLLIElement>())

  useEffect(() => {
    if (highlighted !== null) refs.current.get(highlighted)?.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
  }, [highlighted])

  return (
    <aside className="hidden w-80 shrink-0 flex-col border-l border-slate-200 bg-white lg:flex">
      <div className="border-b border-slate-200 px-4 py-3">
        <h2 className="text-sm font-semibold">Nguồn tham khảo</h2>
        <p className="text-xs text-slate-500">Đoạn tài liệu được dùng để trả lời</p>
      </div>
      {sources.length === 0 ? (
        <p className="p-4 text-sm text-slate-500">Chưa có nguồn cho câu trả lời đang chọn.</p>
      ) : (
        <ol className="flex-1 space-y-2 overflow-y-auto p-3">
          {sources.map((s) => (
            <li
              key={s.index}
              ref={(el) => {
                if (el) refs.current.set(s.index, el)
                else refs.current.delete(s.index)
              }}
              className={clsx(
                'rounded-lg border p-3 text-sm transition-colors',
                highlighted === s.index ? 'border-brand-500 bg-brand-50' : 'border-slate-200',
              )}
            >
              <div className="mb-1 flex items-start gap-2">
                <span className="inline-flex size-5 shrink-0 items-center justify-center rounded-md bg-brand-100 text-[11px] font-semibold text-brand-700">
                  {s.index}
                </span>
                <div className="min-w-0">
                  <p className="flex items-center gap-1 truncate font-medium" title={s.documentName}>
                    <FileText className="size-3.5 shrink-0 text-slate-400" /> {s.documentName}
                  </p>
                  <p className="truncate text-xs text-slate-500">
                    {[s.page != null ? `Trang ${s.page}` : null, s.heading].filter(Boolean).join(' · ') || ' '}
                  </p>
                </div>
              </div>
              <p className="line-clamp-6 text-xs whitespace-pre-line text-slate-600">{s.snippet}</p>
              <p className="mt-1 text-[11px] text-slate-400">độ liên quan {s.score.toFixed(2)}</p>
            </li>
          ))}
        </ol>
      )}
    </aside>
  )
}
