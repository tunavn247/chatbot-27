import { useMutation, useQueryClient } from '@tanstack/react-query'
import { BookOpen, Plus, RefreshCw } from 'lucide-react'
import { useMemo, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { EmbeddingFields } from '@/components/knowledge/EmbeddingFields'
import { Badge, Button, Card, EmptyState, ErrorNote, Field, Input, Modal, PageHeader, Spinner, Textarea } from '@/components/ui'
import { knowledgeApi } from '@/lib/api/endpoints'
import { confirmAction } from '@/lib/confirm'
import { EMPTY_EMBEDDING, embeddingCapable, resolveEmbedding, type EmbeddingDraft } from '@/lib/embedding'
import { formatDateTime } from '@/lib/format'
import { describeReindex } from '@/lib/reindex'
import { queryKeys, useCatalog, useConnections, useKnowledgeBases } from '@/lib/queries'

export function KnowledgeBasesPage() {
  const knowledgeBases = useKnowledgeBases()
  const [creating, setCreating] = useState(false)
  const queryClient = useQueryClient()
  const reindexAll = useMutation({
    mutationFn: knowledgeApi.reindexAll,
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: queryKeys.knowledgeBases }),
  })

  return (
    <div className="mx-auto max-w-5xl p-6">
      <PageHeader
        title="Kho tài liệu"
        description="Mỗi kho dùng một mô hình embedding. Tải tài liệu lên, hệ thống tự tách đoạn, nhúng và lập chỉ mục."
        actions={
          <>
            <Button
              variant="secondary"
              loading={reindexAll.isPending}
              disabled={!knowledgeBases.data?.length}
              title="Dựng lại toàn bộ chỉ mục (vd. sau khi mất/khôi phục Qdrant)"
              onClick={() =>
                confirmAction('Lập chỉ mục lại toàn bộ tài liệu của mọi kho? Việc này gọi lại API embedding (tốn phí).') &&
                reindexAll.mutate()
              }
            >
              <RefreshCw className="size-4" /> Lập chỉ mục lại tất cả
            </Button>
            <Button onClick={() => setCreating(true)}>
              <Plus className="size-4" /> Tạo kho
            </Button>
          </>
        }
      />
      <ErrorNote error={knowledgeBases.error ?? reindexAll.error} />
      {reindexAll.data && <p className="mb-3 text-sm text-slate-600">{describeReindex(reindexAll.data)}</p>}
      {knowledgeBases.isPending ? (
        <Spinner />
      ) : knowledgeBases.data?.length === 0 ? (
        <EmptyState icon={<BookOpen className="size-8" />} title="Chưa có kho tài liệu">
          Tạo kho đầu tiên rồi tải lên PDF, Word, Excel, Markdown, HTML, CSV…
        </EmptyState>
      ) : (
        <div className="grid gap-3 sm:grid-cols-2">
          {knowledgeBases.data?.map((kb) => (
            <Link key={kb.id} to={`/knowledge-bases/${kb.id}`}>
              <Card className="h-full p-4 transition-shadow hover:shadow-md">
                <p className="font-medium">{kb.name}</p>
                {kb.description && <p className="mt-1 line-clamp-2 text-sm text-slate-500">{kb.description}</p>}
                <div className="mt-3 flex flex-wrap gap-2">
                  <Badge tone="green">{kb.documents.ready} sẵn sàng</Badge>
                  {kb.documents.processing > 0 && <Badge tone="yellow">{kb.documents.processing} đang xử lý</Badge>}
                  {kb.documents.failed > 0 && <Badge tone="red">{kb.documents.failed} lỗi</Badge>}
                  <Badge>
                    {kb.embeddingModel} · {kb.embeddingDimensions}d
                  </Badge>
                  {kb.reembed?.status === 'RUNNING' && (
                    <Badge tone="blue">
                      Đang nhúng lại {kb.reembed.done}/{kb.reembed.total}
                    </Badge>
                  )}
                  {kb.reembed?.status === 'FAILED' && <Badge tone="red">Đổi model lỗi</Badge>}
                </div>
                <p className="mt-2 text-xs text-slate-400">Cập nhật {formatDateTime(kb.updatedAt)}</p>
              </Card>
            </Link>
          ))}
        </div>
      )}
      {creating && <CreateKnowledgeBaseDialog onClose={() => setCreating(false)} />}
    </div>
  )
}

function CreateKnowledgeBaseDialog({ onClose }: { onClose: () => void }) {
  const connections = useConnections()
  const catalog = useCatalog()
  const queryClient = useQueryClient()
  const navigate = useNavigate()
  const usable = useMemo(() => embeddingCapable(connections.data), [connections.data])
  const [form, setForm] = useState({ name: '', description: '', chunkSize: '500', chunkOverlap: '60' })
  const [embedding, setEmbedding] = useState<EmbeddingDraft>(EMPTY_EMBEDDING)
  const resolved = resolveEmbedding(embedding, usable, catalog.data)

  const create = useMutation({
    mutationFn: () =>
      knowledgeApi.create({
        name: form.name,
        description: form.description || null,
        embeddingConnectionId: resolved.connectionId,
        embeddingModel: resolved.model,
        embeddingDimensions: Number(resolved.dimensions || 0),
        chunkSize: Number(form.chunkSize),
        chunkOverlap: Number(form.chunkOverlap),
      }),
    onSuccess: async (kb) => {
      await queryClient.invalidateQueries({ queryKey: queryKeys.knowledgeBases })
      navigate(`/knowledge-bases/${kb.id}`)
    },
  })

  const onSubmit = (e: FormEvent) => {
    e.preventDefault()
    create.mutate()
  }
  const set = (key: keyof typeof form) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [key]: e.target.value }))

  return (
    <Modal open title="Tạo kho tài liệu" onClose={onClose}>
      {connections.isPending ? (
        <Spinner />
      ) : usable.length === 0 ? (
        <EmptyState icon={<BookOpen className="size-8" />} title="Cần một kết nối hỗ trợ embedding">
          Vào <Link className="text-brand-700 underline" to="/providers">Nhà cung cấp AI</Link> để thêm OpenAI, Gemini, Ollama… hoặc Mock.
        </EmptyState>
      ) : (
        <form className="space-y-4" onSubmit={onSubmit}>
          <Field label="Tên kho">{(id) => <Input id={id} required maxLength={100} value={form.name} onChange={set('name')} />}</Field>
          <Field label="Mô tả">{(id) => <Textarea id={id} rows={2} value={form.description} onChange={set('description')} />}</Field>
          <EmbeddingFields draft={embedding} onChange={setEmbedding} usable={usable} presets={catalog.data} />
          <details className="text-sm">
            <summary className="cursor-pointer text-slate-600">Tuỳ chỉnh tách đoạn</summary>
            <div className="mt-3 grid grid-cols-2 gap-3">
              <Field label="Kích thước đoạn (token)" hint="100–4000, khuyến nghị 400–800">
                {(id) => <Input id={id} type="number" min={100} max={4000} value={form.chunkSize} onChange={set('chunkSize')} />}
              </Field>
              <Field label="Chồng lấn (token)" hint="≤ một nửa kích thước đoạn">
                {(id) => <Input id={id} type="number" min={0} value={form.chunkOverlap} onChange={set('chunkOverlap')} />}
              </Field>
            </div>
          </details>
          <p className="text-xs text-slate-500">Đổi model/số chiều sau này sẽ phải nhúng lại toàn bộ tài liệu của kho.</p>
          <ErrorNote error={create.error} />
          <div className="flex justify-end gap-2">
            <Button variant="secondary" onClick={onClose}>
              Huỷ
            </Button>
            <Button type="submit" loading={create.isPending}>
              Tạo
            </Button>
          </div>
        </form>
      )}
    </Modal>
  )
}
