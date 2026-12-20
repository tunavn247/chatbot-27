import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Bot, Filter, History, MessageSquare, Pencil, Plus, Trash2 } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { PromptVersionsModal } from '@/components/assistants/PromptVersionsModal'
import { DocumentFilterFields } from '@/components/knowledge/DocumentFilterFields'
import { Badge, Button, Card, EmptyState, ErrorNote, Field, Input, Modal, PageHeader, Select, Spinner, Textarea } from '@/components/ui'
import { confirmAction } from '@/lib/confirm'
import { assistantApi } from '@/lib/api/endpoints'
import type { AnswerMode, Assistant, AssistantInput, DocumentFilter } from '@/lib/api/types'
import { describeFilter, EMPTY_FILTER, isFilterActive } from '@/lib/metadata'
import { queryKeys, useAssistants, useCatalog, useConnections, useKnowledgeBases } from '@/lib/queries'

const DEFAULT_PROMPT =
  'Bạn là trợ lý nội bộ, trả lời ngắn gọn, chính xác bằng tiếng Việt dựa trên tài liệu được cung cấp.'

export function AssistantsPage() {
  const assistants = useAssistants()
  const knowledgeBases = useKnowledgeBases()
  const queryClient = useQueryClient()
  const [editing, setEditing] = useState<Assistant | 'new' | null>(null)
  const [versionsOf, setVersionsOf] = useState<Assistant | null>(null)
  const remove = useMutation({
    mutationFn: assistantApi.remove,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: queryKeys.assistants }),
  })
  const kbName = (id: string) => knowledgeBases.data?.find((k) => k.id === id)?.name ?? '…'

  return (
    <div className="mx-auto max-w-5xl p-6">
      <PageHeader
        title="Trợ lý"
        description="Mỗi trợ lý gồm system prompt, model trả lời, các kho tài liệu và cách truy xuất."
        actions={
          <Button onClick={() => setEditing('new')}>
            <Plus className="size-4" /> Tạo trợ lý
          </Button>
        }
      />
      <ErrorNote error={assistants.error ?? remove.error} />
      {assistants.isPending ? (
        <Spinner />
      ) : assistants.data?.length === 0 ? (
        <EmptyState icon={<Bot className="size-8" />} title="Chưa có trợ lý" />
      ) : (
        <div className="grid gap-3">
          {assistants.data?.map((a) => (
            <Card key={a.id} className="flex flex-wrap items-center gap-4 p-4">
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2">
                  <p className="font-medium">{a.name}</p>
                  <Badge tone="blue">{a.chatModel}</Badge>
                  <Badge tone={a.answerMode === 'STRICT' ? 'green' : 'yellow'}>
                    {a.answerMode === 'STRICT' ? 'Chỉ theo tài liệu' : 'Cân bằng'}
                  </Badge>
                  {a.rerankModel && <Badge>rerank: {a.rerankModel}</Badge>}
                  {a.backupChatModel && <Badge>dự phòng: {a.backupChatModel}</Badge>}
                  {describeFilter(a.documentFilter) && (
                    <Badge tone="yellow">
                      <Filter className="size-3" aria-hidden /> {describeFilter(a.documentFilter)}
                    </Badge>
                  )}
                </div>
                <p className="mt-1 truncate text-xs text-slate-500">
                  {a.knowledgeBaseIds.length ? a.knowledgeBaseIds.map(kbName).join(', ') : 'Chưa gắn kho tài liệu'}
                </p>
              </div>
              <div className="flex gap-1">
                <Link to={`/chat?assistant=${a.id}`}>
                  <Button variant="secondary">
                    <MessageSquare className="size-4" /> Trò chuyện
                  </Button>
                </Link>
                <Button variant="ghost" aria-label="Phiên bản prompt" title="Phiên bản prompt & A/B" onClick={() => setVersionsOf(a)}>
                  <History className="size-4" />
                </Button>
                <Button variant="ghost" aria-label="Sửa" onClick={() => setEditing(a)}>
                  <Pencil className="size-4" />
                </Button>
                <Button variant="ghost" aria-label="Xoá" onClick={() => confirmAction(`Xoá trợ lý "${a.name}" và các hội thoại?`) && remove.mutate(a.id)}>
                  <Trash2 className="size-4" />
                </Button>
              </div>
            </Card>
          ))}
        </div>
      )}
      {editing && <AssistantForm assistant={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
      {versionsOf && <PromptVersionsModal assistant={versionsOf} onClose={() => setVersionsOf(null)} />}
    </div>
  )
}

function AssistantForm({ assistant, onClose }: { assistant: Assistant | null; onClose: () => void }) {
  const connections = useConnections()
  const knowledgeBases = useKnowledgeBases()
  const catalog = useCatalog()
  const queryClient = useQueryClient()
  const firstChat = connections.data?.[0]
  const [form, setForm] = useState({
    name: assistant?.name ?? '',
    description: assistant?.description ?? '',
    systemPrompt: assistant?.systemPrompt ?? DEFAULT_PROMPT,
    chatConnectionId: assistant?.chatConnectionId ?? '',
    chatModel: assistant?.chatModel ?? '',
    temperature: assistant?.temperature == null ? '' : String(assistant.temperature),
    maxTokens: String(assistant?.maxTokens ?? 2048),
    reasoningEffort: assistant?.reasoningEffort ?? '',
    answerMode: (assistant?.answerMode ?? 'STRICT') as AnswerMode,
    fallbackMessage: assistant?.fallbackMessage ?? '',
    knowledgeBaseIds: assistant?.knowledgeBaseIds ?? [],
    topK: String(assistant?.topK ?? 6),
    scoreThreshold: String(assistant?.scoreThreshold ?? 0.3),
    neighborWindow: String(assistant?.neighborWindow ?? 1),
    rerankConnectionId: assistant?.rerankConnectionId ?? '',
    rerankModel: assistant?.rerankModel ?? '',
    backupConnectionId: assistant?.backupConnectionId ?? '',
    backupChatModel: assistant?.backupChatModel ?? '',
  })
  // CF-24: PUT ghi đè — luôn gửi bộ lọc hiện tại (null = bỏ lọc) để sửa trợ lý không xoá mất bộ lọc.
  const [documentFilter, setDocumentFilter] = useState<DocumentFilter>(assistant?.documentFilter ?? EMPTY_FILTER)

  const chatConnectionId = form.chatConnectionId || firstChat?.id || ''
  const chatConnection = connections.data?.find((c) => c.id === chatConnectionId)
  const chatPreset = catalog.data?.find((p) => p.id === chatConnection?.preset)
  const chatModel = form.chatModel || chatConnection?.defaultChatModel || chatPreset?.chatModels[0] || ''
  const backupConnection = connections.data?.find((c) => c.id === form.backupConnectionId)
  const backupPreset = catalog.data?.find((p) => p.id === backupConnection?.preset)
  const backupChatModel =
    form.backupChatModel || backupConnection?.defaultChatModel || backupPreset?.chatModels[0] || ''
  const rerankConnections = connections.data?.filter((c) => c.type === 'OPENAI_COMPATIBLE') ?? []
  const rerankPreset = catalog.data?.find((p) => p.id === connections.data?.find((c) => c.id === form.rerankConnectionId)?.preset)

  const save = useMutation({
    mutationFn: (input: AssistantInput) => (assistant ? assistantApi.update(assistant.id, input) : assistantApi.create(input)),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: queryKeys.assistants })
      // CF-37: đổi prompt ⇒ phiên bản mới.
      if (assistant) void queryClient.invalidateQueries({ queryKey: queryKeys.promptVersions(assistant.id) })
      onClose()
    },
  })

  function onSubmit(e: FormEvent) {
    e.preventDefault()
    save.mutate({
      name: form.name,
      description: form.description || null,
      systemPrompt: form.systemPrompt,
      chatConnectionId,
      chatModel,
      temperature: form.temperature === '' ? null : Number(form.temperature),
      maxTokens: Number(form.maxTokens),
      reasoningEffort: form.reasoningEffort || null,
      answerMode: form.answerMode,
      fallbackMessage: form.fallbackMessage || null,
      knowledgeBaseIds: form.knowledgeBaseIds,
      topK: Number(form.topK),
      scoreThreshold: Number(form.scoreThreshold),
      neighborWindow: Number(form.neighborWindow),
      rerankConnectionId: form.rerankConnectionId || null,
      rerankModel: form.rerankConnectionId ? form.rerankModel || rerankPreset?.rerankModels[0] || null : null,
      backupConnectionId: form.backupConnectionId || null,
      backupChatModel: form.backupConnectionId ? backupChatModel || null : null,
      documentFilter: isFilterActive(documentFilter) ? documentFilter : null,
    })
  }

  const set = (key: keyof typeof form) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [key]: e.target.value }))
  const toggleKb = (id: string) =>
    setForm((f) => ({
      ...f,
      knowledgeBaseIds: f.knowledgeBaseIds.includes(id) ? f.knowledgeBaseIds.filter((k) => k !== id) : [...f.knowledgeBaseIds, id],
    }))

  if (connections.isPending || knowledgeBases.isPending) return <Modal open title="Trợ lý" onClose={onClose}><Spinner /></Modal>

  return (
    <Modal open title={assistant ? 'Sửa trợ lý' : 'Tạo trợ lý'} onClose={onClose} wide>
      {!firstChat ? (
        <EmptyState icon={<Bot className="size-8" />} title="Cần ít nhất một kết nối nhà cung cấp">
          Vào <Link className="text-brand-700 underline" to="/providers">Nhà cung cấp AI</Link> để thêm.
        </EmptyState>
      ) : (
        <form className="grid gap-4 sm:grid-cols-2" onSubmit={onSubmit}>
          <Field label="Tên">{(id) => <Input id={id} required maxLength={100} value={form.name} onChange={set('name')} />}</Field>
          <Field label="Mô tả">{(id) => <Input id={id} value={form.description} onChange={set('description')} />}</Field>
          <div className="sm:col-span-2">
            <Field label="System prompt" hint="Vai trò, giọng điệu, phạm vi. Quy tắc trích dẫn và chống bịa được hệ thống tự thêm.">
              {(id) => <Textarea id={id} rows={4} value={form.systemPrompt} onChange={set('systemPrompt')} />}
            </Field>
          </div>
          <Field label="Kết nối trả lời">
            {(id) => (
              <Select id={id} value={chatConnectionId} onChange={(e) => setForm((f) => ({ ...f, chatConnectionId: e.target.value, chatModel: '' }))}>
                {connections.data?.map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name}
                  </option>
                ))}
              </Select>
            )}
          </Field>
          <Field label="Model">
            {(id) => (
              <>
                <Input id={id} required list={`${id}-models`} value={chatModel} onChange={set('chatModel')} />
                <datalist id={`${id}-models`}>
                  {chatPreset?.chatModels.map((m) => <option key={m} value={m} />)}
                </datalist>
              </>
            )}
          </Field>
          <Field label="Provider dự phòng (tuỳ chọn)" hint="Dùng khi provider chính lỗi hoặc không phản hồi">
            {(id) => (
              <Select
                id={id}
                value={form.backupConnectionId}
                onChange={(e) => setForm((f) => ({ ...f, backupConnectionId: e.target.value, backupChatModel: '' }))}
              >
                <option value="">Không dùng</option>
                {connections.data?.map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name}
                  </option>
                ))}
              </Select>
            )}
          </Field>
          {form.backupConnectionId ? (
            <Field label="Model dự phòng" hint="Phải khác model chính nếu cùng kết nối">
              {(id) => (
                <>
                  <Input id={id} required list={`${id}-backup`} value={backupChatModel} onChange={set('backupChatModel')} />
                  <datalist id={`${id}-backup`}>
                    {backupPreset?.chatModels.map((m) => <option key={m} value={m} />)}
                  </datalist>
                </>
              )}
            </Field>
          ) : (
            <div className="hidden sm:block" />
          )}
          <div className="grid grid-cols-3 gap-3 sm:col-span-2">
            <Field label="Temperature" hint={chatConnection?.type === 'ANTHROPIC' ? 'Claude: bỏ qua' : 'Trống = mặc định'}>
              {(id) => <Input id={id} type="number" step="0.1" min={0} max={2} value={form.temperature} onChange={set('temperature')} />}
            </Field>
            <Field label="Max tokens">
              {(id) => <Input id={id} type="number" min={1} max={128000} value={form.maxTokens} onChange={set('maxTokens')} />}
            </Field>
            <Field label="Độ sâu suy luận" hint="Claude effort / OpenAI reasoning">
              {(id) => (
                <Select id={id} value={form.reasoningEffort} onChange={set('reasoningEffort')}>
                  <option value="">Mặc định</option>
                  <option value="low">low</option>
                  <option value="medium">medium</option>
                  <option value="high">high</option>
                </Select>
              )}
            </Field>
          </div>
          <Field label="Chế độ trả lời">
            {(id) => (
              <Select id={id} value={form.answerMode} onChange={set('answerMode')}>
                <option value="STRICT">Chỉ theo tài liệu (khuyến nghị)</option>
                <option value="BALANCED">Cân bằng — được dùng kiến thức chung, có ghi chú</option>
              </Select>
            )}
          </Field>
          <Field label="Câu trả lời khi không có thông tin">
            {(id) => <Input id={id} value={form.fallbackMessage} onChange={set('fallbackMessage')} placeholder="Mặc định của hệ thống" />}
          </Field>
          <fieldset className="sm:col-span-2">
            <legend className="mb-1 text-sm font-medium text-slate-700">Kho tài liệu</legend>
            {knowledgeBases.data?.length === 0 ? (
              <p className="text-sm text-slate-500">Chưa có kho nào — trợ lý sẽ luôn trả lời câu dự phòng ở chế độ Chỉ theo tài liệu.</p>
            ) : (
              <div className="flex flex-wrap gap-2">
                {knowledgeBases.data?.map((kb) => (
                  <label key={kb.id} className="flex items-center gap-2 rounded-lg border border-slate-200 px-3 py-1.5 text-sm">
                    <input type="checkbox" checked={form.knowledgeBaseIds.includes(kb.id)} onChange={() => toggleKb(kb.id)} />
                    {kb.name}
                  </label>
                ))}
              </div>
            )}
          </fieldset>
          <DocumentFilterFields value={documentFilter} onChange={setDocumentFilter} knowledgeBaseIds={form.knowledgeBaseIds} />
          <details className="text-sm sm:col-span-2">
            <summary className="cursor-pointer text-slate-600">Truy xuất nâng cao</summary>
            <div className="mt-3 grid gap-3 sm:grid-cols-3">
              <Field label="Số đoạn đưa vào (top K)" hint="1–20">
                {(id) => <Input id={id} type="number" min={1} max={20} value={form.topK} onChange={set('topK')} />}
              </Field>
              <Field label="Ngưỡng liên quan" hint="0–1; cao hơn = khắt khe hơn">
                {(id) => <Input id={id} type="number" step="0.05" min={0} max={1} value={form.scoreThreshold} onChange={set('scoreThreshold')} />}
              </Field>
              <Field label="Mở rộng đoạn lân cận" hint="0–3">
                {(id) => <Input id={id} type="number" min={0} max={3} value={form.neighborWindow} onChange={set('neighborWindow')} />}
              </Field>
              <Field label="Rerank (tuỳ chọn)" hint="Cohere/Jina — tăng độ chính xác">
                {(id) => (
                  <Select id={id} value={form.rerankConnectionId} onChange={set('rerankConnectionId')}>
                    <option value="">Không dùng</option>
                    {rerankConnections.map((c) => (
                      <option key={c.id} value={c.id}>
                        {c.name}
                      </option>
                    ))}
                  </Select>
                )}
              </Field>
              {form.rerankConnectionId && (
                <Field label="Model rerank">
                  {(id) => (
                    <>
                      <Input id={id} list={`${id}-rr`} value={form.rerankModel || rerankPreset?.rerankModels[0] || ''} onChange={set('rerankModel')} />
                      <datalist id={`${id}-rr`}>
                        {rerankPreset?.rerankModels.map((m) => <option key={m} value={m} />)}
                      </datalist>
                    </>
                  )}
                </Field>
              )}
            </div>
          </details>
          <div className="sm:col-span-2">
            <ErrorNote error={save.error} />
          </div>
          <div className="flex justify-end gap-2 sm:col-span-2">
            <Button variant="secondary" onClick={onClose}>
              Huỷ
            </Button>
            <Button type="submit" loading={save.isPending}>
              Lưu
            </Button>
          </div>
        </form>
      )}
    </Modal>
  )
}
