import { useQuery } from '@tanstack/react-query'
import { clsx } from 'clsx'
import { Badge, ErrorNote, Modal, Spinner } from '@/components/ui'
import { ApiError } from '@/lib/api/client'
import { conversationApi } from '@/lib/api/endpoints'
import type { TraceCandidate } from '@/lib/api/types'
import { queryKeys } from '@/lib/queries'
import { stepDetails, stepLabel, totalMs } from '@/lib/trace'

/** CF-34: xem từng bước của một lượt trả lời — vì sao bot trả lời sai/không tìm thấy. */
export function TraceModal({ messageId, onClose }: { messageId: string; onClose: () => void }) {
  const trace = useQuery({
    queryKey: queryKeys.trace(messageId),
    queryFn: () => conversationApi.trace(messageId),
    retry: false,
    staleTime: Infinity, // trace không đổi sau khi lưu
  })
  const missing = trace.error instanceof ApiError && trace.error.status === 404
  const steps = trace.data?.steps ?? []
  const total = Math.max(1, totalMs(steps))

  return (
    <Modal open wide title="Trace lượt trả lời" onClose={onClose}>
      {trace.isPending ? (
        <Spinner />
      ) : missing ? (
        <p className="text-sm text-slate-500">
          Không có trace cho câu trả lời này (tin nhắn cũ hoặc bị dừng giữa chừng).
        </p>
      ) : (
        <>
          <ErrorNote error={trace.error} />
          <ol className="max-h-[65vh] space-y-3 overflow-y-auto pr-1">
            {steps.map((step, i) => (
              <li key={`${step.name}-${i}`} className="rounded-lg border border-slate-200 p-3">
                <div className="flex items-center justify-between gap-3">
                  <span className={clsx('font-medium', step.name === 'error' && 'text-red-600')}>
                    {stepLabel(step.name)}
                  </span>
                  <span className="text-xs text-slate-500">{step.ms} ms</span>
                </div>
                {step.name !== 'error' && (
                  <div className="mt-1.5 h-1.5 rounded bg-slate-100">
                    <div
                      className="h-1.5 rounded bg-brand-500"
                      style={{ width: `${Math.min(100, (step.ms / total) * 100)}%` }}
                    />
                  </div>
                )}
                <dl className="mt-2 grid grid-cols-[auto_1fr] gap-x-4 gap-y-0.5 text-xs">
                  {stepDetails(step).map((d) => (
                    <div key={d.label} className="contents">
                      <dt className="text-slate-500">{d.label}</dt>
                      <dd className="break-words">{d.value}</dd>
                    </div>
                  ))}
                </dl>
                {step.topCandidates && step.topCandidates.length > 0 && <Candidates items={step.topCandidates} />}
              </li>
            ))}
          </ol>
        </>
      )}
    </Modal>
  )
}

/** Ứng viên đứng đầu sau fusion/rerank; "dùng" = lọt vào top_k làm ngữ cảnh. Rê chuột để xem trích đoạn. */
function Candidates({ items }: { items: TraceCandidate[] }) {
  return (
    <table className="mt-3 w-full text-xs">
      <thead className="text-left text-slate-500">
        <tr>
          <th className="py-1 pr-2">#</th>
          <th className="py-1 pr-2">Tài liệu</th>
          <th className="py-1 pr-2">Điểm</th>
          <th className="py-1 pr-2">Dense</th>
          <th className="py-1" />
        </tr>
      </thead>
      <tbody className="divide-y divide-slate-100">
        {items.map((c) => (
          <tr key={`${c.documentId}-${c.ordinal}`} title={c.preview}>
            <td className="py-1 pr-2">{c.rank}</td>
            <td className="max-w-64 truncate py-1 pr-2">
              {c.documentName} · đoạn {c.ordinal + 1}
              {c.page != null && ` · tr.${c.page}`}
            </td>
            <td className="py-1 pr-2">{c.score.toFixed(3)}</td>
            <td className="py-1 pr-2">{c.dense == null ? '—' : c.dense.toFixed(3)}</td>
            <td className="py-1">{c.selected && <Badge tone="green">dùng</Badge>}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}
