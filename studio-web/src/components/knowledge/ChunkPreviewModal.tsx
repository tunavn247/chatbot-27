import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Badge, Button, ErrorNote, Modal, Spinner } from '@/components/ui'
import { knowledgeApi } from '@/lib/api/endpoints'
import type { InjectionStatus, KnowledgeDocument } from '@/lib/api/types'
import { queryKeys } from '@/lib/queries'

const PAGE_SIZE = 20

/** CF-28: xem các đoạn (chunk) đã lập chỉ mục — kiểm tra parse/chia đoạn khi bot trả lời sai. */
export function ChunkPreviewModal({ document, onClose }: { document: KnowledgeDocument; onClose: () => void }) {
  const [offset, setOffset] = useState(0)
  const page = useQuery({
    queryKey: queryKeys.chunks(document.id, offset),
    queryFn: () => knowledgeApi.chunks(document.id, offset, PAGE_SIZE),
    placeholderData: keepPreviousData,
  })
  const total = page.data?.total ?? 0
  const last = Math.min(offset + PAGE_SIZE, total)

  return (
    <Modal open wide title={`Các đoạn của "${document.filename}"`} onClose={onClose}>
      <ErrorNote error={page.error} />
      {page.isPending ? (
        <Spinner />
      ) : total === 0 ? (
        <p className="text-sm text-slate-500">Tài liệu chưa có đoạn nào (chưa lập chỉ mục xong hoặc không trích được chữ).</p>
      ) : (
        <>
          {(page.data?.blockedCount ?? 0) > 0 && (
            <p className="mb-3 rounded-lg bg-red-50 p-3 text-sm text-red-800">
              {page.data?.blockedCount} đoạn bị chặn vì nghi chứa prompt injection — không được lập chỉ mục và không bao
              giờ đưa vào ngữ cảnh trả lời. Kiểm tra lại nội dung tệp nếu đây là nhầm lẫn.
            </p>
          )}
          <ol className="max-h-[60vh] space-y-3 overflow-y-auto pr-1">
            {page.data?.chunks.map((c) => (
              <li
                key={c.ordinal}
                className={c.injectionStatus === 'blocked' ? 'rounded-lg border border-red-200 bg-red-50/40 p-3' : 'rounded-lg border border-slate-200 p-3'}
              >
                <div className="mb-2 flex flex-wrap items-center gap-2 text-xs text-slate-500">
                  <Badge>#{c.ordinal + 1}</Badge>
                  <InjectionBadge status={c.injectionStatus} rules={c.injectionRules} />
                  {c.page != null && <span>Trang {c.page}</span>}
                  <span>{c.tokenCount} token</span>
                  {c.overlapChars > 0 && <span>chồng lấn {c.overlapChars} ký tự</span>}
                  {c.headingPath && (
                    <span className="truncate" title={c.headingPath}>
                      {c.headingPath}
                    </span>
                  )}
                </div>
                <p className="text-sm whitespace-pre-wrap">{c.content}</p>
              </li>
            ))}
          </ol>
          <div className="mt-4 flex items-center justify-between text-sm">
            <span className="text-slate-500">
              {offset + 1}–{last} / {total}
            </span>
            <div className="flex gap-2">
              <Button variant="ghost" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE_SIZE))}>
                Trước
              </Button>
              <Button variant="ghost" disabled={last >= total} onClick={() => setOffset(offset + PAGE_SIZE)}>
                Sau
              </Button>
            </div>
          </div>
        </>
      )}
    </Modal>
  )
}

/** CF-41: chỉ hiện khi có nghi vấn; tooltip là id luật đã khớp. */
function InjectionBadge({ status, rules }: { status: InjectionStatus; rules: string[] }) {
  if (status !== 'blocked' && status !== 'injection_risk') return null
  const title = rules.length ? `Luật khớp: ${rules.join(', ')}` : undefined
  return (
    <span title={title}>
      {status === 'blocked' ? (
        <Badge tone="red">Bị chặn — không lập chỉ mục</Badge>
      ) : (
        <Badge tone="yellow">Nghi prompt injection</Badge>
      )}
    </span>
  )
}
