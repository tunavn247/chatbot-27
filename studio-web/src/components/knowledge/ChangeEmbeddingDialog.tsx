import { useMutation, useQueryClient } from '@tanstack/react-query'
import { BookOpen } from 'lucide-react'
import { useMemo, useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { EmbeddingFields } from '@/components/knowledge/EmbeddingFields'
import { Button, EmptyState, ErrorNote, Modal, Spinner } from '@/components/ui'
import { knowledgeApi } from '@/lib/api/endpoints'
import type { KnowledgeBase } from '@/lib/api/types'
import { confirmAction } from '@/lib/confirm'
import {
  describeEmbeddingChange,
  embeddingCapable,
  embeddingChangePlan,
  resolveEmbedding,
  type EmbeddingDraft,
} from '@/lib/embedding'
import { queryKeys, useCatalog, useConnections } from '@/lib/queries'

/** CF-23: đổi model embedding của kho — chuyển ngay hoặc nhúng lại toàn bộ (zero-downtime). */
export function ChangeEmbeddingDialog({ kb, onClose }: { kb: KnowledgeBase; onClose: () => void }) {
  const connections = useConnections()
  const catalog = useCatalog()
  const queryClient = useQueryClient()
  const usable = useMemo(() => embeddingCapable(connections.data), [connections.data])
  const [draft, setDraft] = useState<EmbeddingDraft>({
    connectionId: kb.embeddingConnectionId,
    model: kb.embeddingModel,
    dimensions: String(kb.embeddingDimensions),
  })
  const resolved = resolveEmbedding(draft, usable, catalog.data)
  const plan = embeddingChangePlan(kb, resolved)

  const change = useMutation({
    mutationFn: () =>
      knowledgeApi.changeEmbedding(kb.id, {
        embeddingConnectionId: resolved.connectionId,
        embeddingModel: resolved.model.trim(),
        embeddingDimensions: Number(resolved.dimensions),
      }),
    onSuccess: (updated) => {
      queryClient.setQueryData(queryKeys.knowledgeBase(kb.id), updated)
      void queryClient.invalidateQueries({ queryKey: queryKeys.knowledgeBases })
      onClose()
    },
  })

  const onSubmit = (e: FormEvent) => {
    e.preventDefault()
    if (plan === 'reembed' && !confirmAction(`${describeEmbeddingChange(kb, resolved)}\n\nTiếp tục?`)) return
    change.mutate()
  }

  return (
    <Modal open title="Đổi model embedding" onClose={onClose}>
      {connections.isPending ? (
        <Spinner />
      ) : usable.length === 0 ? (
        <EmptyState icon={<BookOpen className="size-8" />} title="Cần một kết nối hỗ trợ embedding">
          Vào <Link className="text-brand-700 underline" to="/providers">Nhà cung cấp AI</Link> để thêm kết nối.
        </EmptyState>
      ) : (
        <form className="space-y-4" onSubmit={onSubmit}>
          <p className="text-sm text-slate-600">
            Hiện tại: <span className="font-medium">{kb.embeddingModel}</span> · {kb.embeddingDimensions} chiều
          </p>
          <EmbeddingFields draft={draft} onChange={setDraft} usable={usable} presets={catalog.data} />
          <p
            className={`rounded-lg p-3 text-sm ${plan === 'reembed' ? 'bg-amber-50 text-amber-900' : 'bg-slate-50 text-slate-600'}`}
            role="status"
          >
            {describeEmbeddingChange(kb, resolved)}
          </p>
          <ErrorNote error={change.error} />
          <div className="flex justify-end gap-2">
            <Button variant="secondary" onClick={onClose}>
              Huỷ
            </Button>
            <Button type="submit" loading={change.isPending} disabled={plan === 'unchanged'}>
              {plan === 'reembed' ? `Nhúng lại ${kb.documents.ready} tài liệu` : 'Chuyển ngay'}
            </Button>
          </div>
        </form>
      )}
    </Modal>
  )
}
