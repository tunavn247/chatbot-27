import { useMutation, useQueryClient } from '@tanstack/react-query'
import { CheckCircle2, KeyRound, ListTree, Pencil, Plus, Trash2, XCircle, Zap } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorNote,
  Field,
  Input,
  Modal,
  PageHeader,
  Select,
  Spinner,
  Textarea,
} from '@/components/ui'
import { confirmAction } from '@/lib/confirm'
import { providerApi } from '@/lib/api/endpoints'
import type { ProviderConnection, ProviderConnectionInput, ProviderPreset, ProviderTestResult } from '@/lib/api/types'
import { parseHeaderLines } from '@/lib/format'
import { queryKeys, useCatalog, useConnections } from '@/lib/queries'

const TYPE_LABEL = { OPENAI_COMPATIBLE: 'OpenAI-compatible', ANTHROPIC: 'Anthropic', MOCK: 'Mock' } as const

export function ProvidersPage() {
  const connections = useConnections()
  const catalog = useCatalog()
  const queryClient = useQueryClient()
  const [editing, setEditing] = useState<ProviderConnection | 'new' | null>(null)
  const [testing, setTesting] = useState<ProviderConnection | null>(null)

  const remove = useMutation({
    mutationFn: providerApi.remove,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: queryKeys.connections }),
  })

  const presetName = (id: string) => catalog.data?.find((p) => p.id === id)?.name ?? id

  return (
    <div className="mx-auto max-w-5xl p-6">
      <PageHeader
        title="Nhà cung cấp AI"
        description="Kết nối OpenAI, Claude, DeepSeek, Gemini, Ollama… API key được mã hoá AES-256-GCM và không bao giờ hiển thị lại."
        actions={
          <Button onClick={() => setEditing('new')}>
            <Plus className="size-4" /> Thêm kết nối
          </Button>
        }
      />
      <ErrorNote error={connections.error ?? remove.error} />
      {connections.isPending ? (
        <Spinner />
      ) : connections.data?.length === 0 ? (
        <EmptyState icon={<KeyRound className="size-8" />} title="Chưa có kết nối nào">
          Thêm một kết nối (hoặc chọn <b>Mock</b> để chạy thử không cần API key).
        </EmptyState>
      ) : (
        <div className="grid gap-3">
          {connections.data?.map((c) => (
            <Card key={c.id} className="flex flex-wrap items-center gap-4 p-4">
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2">
                  <p className="font-medium">{c.name}</p>
                  <Badge tone="blue">{presetName(c.preset)}</Badge>
                  <Badge>{TYPE_LABEL[c.type]}</Badge>
                  {c.hasApiKey ? <Badge tone="green">Key {c.apiKeyHint}</Badge> : <Badge tone="yellow">Không có key</Badge>}
                </div>
                <p className="mt-1 truncate text-xs text-slate-500">
                  {c.baseUrl ?? 'URL mặc định'}
                  {c.defaultChatModel && ` · chat: ${c.defaultChatModel}`}
                  {c.defaultEmbeddingModel && ` · embedding: ${c.defaultEmbeddingModel}`}
                  {c.extraHeaderNames.length > 0 && ` · header: ${c.extraHeaderNames.join(', ')}`}
                </p>
              </div>
              <div className="flex gap-1">
                <Button variant="secondary" onClick={() => setTesting(c)}>
                  <Zap className="size-4" /> Kiểm tra
                </Button>
                <Button variant="ghost" onClick={() => setEditing(c)} aria-label="Sửa">
                  <Pencil className="size-4" />
                </Button>
                <Button
                  variant="ghost"
                  aria-label="Xoá"
                  onClick={() => confirmAction(`Xoá kết nối "${c.name}"?`) && remove.mutate(c.id)}
                >
                  <Trash2 className="size-4" />
                </Button>
              </div>
            </Card>
          ))}
        </div>
      )}

      {editing && catalog.data && (
        <ConnectionForm
          presets={catalog.data}
          connection={editing === 'new' ? null : editing}
          onClose={() => setEditing(null)}
        />
      )}
      {testing && <TestDialog connection={testing} onClose={() => setTesting(null)} />}
    </div>
  )
}

function ConnectionForm({
  presets,
  connection,
  onClose,
}: {
  presets: ProviderPreset[]
  connection: ProviderConnection | null
  onClose: () => void
}) {
  const queryClient = useQueryClient()
  const initialPreset = presets.find((p) => p.id === (connection?.preset ?? 'openai')) ?? presets[0]
  const [presetId, setPresetId] = useState(initialPreset?.id ?? 'custom')
  const [form, setForm] = useState({
    name: connection?.name ?? initialPreset?.name ?? '',
    baseUrl: connection?.baseUrl ?? initialPreset?.baseUrl ?? '',
    apiKey: '',
    clearApiKey: false,
    clearHeaders: false,
    defaultChatModel: connection?.defaultChatModel ?? initialPreset?.chatModels[0] ?? '',
    defaultEmbeddingModel: connection?.defaultEmbeddingModel ?? initialPreset?.embeddingModels[0]?.model ?? '',
    headers: '',
  })
  const [error, setError] = useState<unknown>(null)
  const preset = presets.find((p) => p.id === presetId)

  function choosePreset(id: string) {
    const next = presets.find((p) => p.id === id)
    setPresetId(id)
    if (next)
      setForm((f) => ({
        ...f,
        name: connection ? f.name : next.name,
        baseUrl: next.baseUrl ?? '',
        defaultChatModel: next.chatModels[0] ?? '',
        defaultEmbeddingModel: next.embeddingModels[0]?.model ?? '',
      }))
  }

  const save = useMutation({
    mutationFn: (input: ProviderConnectionInput) =>
      connection ? providerApi.update(connection.id, input) : providerApi.create(input),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: queryKeys.connections })
      onClose()
    },
    onError: setError,
  })

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    if (!preset) return
    let extraHeaders: Record<string, string> | null = null
    try {
      if (form.headers.trim()) extraHeaders = parseHeaderLines(form.headers)
      else if (!connection || form.clearHeaders) extraHeaders = {}
    } catch (e) {
      setError(e)
      return
    }
    save.mutate({
      name: form.name,
      preset: preset.id,
      type: preset.type,
      baseUrl: form.baseUrl || null,
      apiKey: form.apiKey || null,
      clearApiKey: form.clearApiKey,
      defaultChatModel: form.defaultChatModel || null,
      defaultEmbeddingModel: form.defaultEmbeddingModel || null,
      extraHeaders, // null khi sửa ⇒ backend giữ nguyên header đã mã hoá

    })
  }

  const set = (key: keyof typeof form) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [key]: e.target.value }))

  return (
    <Modal open title={connection ? 'Sửa kết nối' : 'Thêm kết nối'} onClose={onClose} wide>
      <form className="grid gap-4 sm:grid-cols-2" onSubmit={onSubmit}>
        <Field label="Nhà cung cấp" hint={preset?.notes ?? undefined}>
          {(id) => (
            <Select id={id} value={presetId} onChange={(e) => choosePreset(e.target.value)}>
              {presets.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name}
                </option>
              ))}
            </Select>
          )}
        </Field>
        <Field label="Tên hiển thị">{(id) => <Input id={id} required value={form.name} onChange={set('name')} />}</Field>
        {preset?.type !== 'MOCK' && (
          <>
            <Field label="Base URL" hint={preset?.type === 'ANTHROPIC' ? 'Để trống để dùng mặc định' : 'Endpoint OpenAI-compatible (…/v1)'}>
              {(id) => <Input id={id} value={form.baseUrl} onChange={set('baseUrl')} placeholder="https://…" />}
            </Field>
            <Field
              label="API key"
              hint={connection?.hasApiKey ? `Đang lưu ${connection.apiKeyHint} — để trống để giữ nguyên` : preset?.requiresApiKey ? 'Bắt buộc' : 'Không bắt buộc'}
            >
              {(id) => (
                <Input id={id} type="password" autoComplete="off" value={form.apiKey} onChange={set('apiKey')} placeholder="sk-…" />
              )}
            </Field>
          </>
        )}
        <Field label="Model chat mặc định">
          {(id) => (
            <>
              <Input id={id} list={`${id}-chat`} value={form.defaultChatModel} onChange={set('defaultChatModel')} />
              <datalist id={`${id}-chat`}>
                {preset?.chatModels.map((m) => <option key={m} value={m} />)}
              </datalist>
            </>
          )}
        </Field>
        <Field label="Model embedding mặc định">
          {(id) => (
            <>
              <Input id={id} list={`${id}-emb`} value={form.defaultEmbeddingModel} onChange={set('defaultEmbeddingModel')} disabled={preset?.type === 'ANTHROPIC'} />
              <datalist id={`${id}-emb`}>
                {preset?.embeddingModels.map((m) => <option key={m.model} value={m.model} />)}
              </datalist>
            </>
          )}
        </Field>
        {preset?.type !== 'MOCK' && (
          <div className="sm:col-span-2">
            <Field
              label="Header bổ sung (tuỳ chọn)"
              hint={
                connection?.extraHeaderNames.length
                  ? `Đang lưu: ${connection.extraHeaderNames.join(', ')} — để trống để giữ nguyên, nhập lại toàn bộ nếu muốn đổi.`
                  : 'Mỗi dòng "Tên: giá trị", vd. OpenAI-Organization: org-xxx. Giá trị được mã hoá.'
              }
            >
              {(id) => <Textarea id={id} rows={2} value={form.headers} onChange={set('headers')} placeholder="X-Title: Tuna" />}
            </Field>
          </div>
        )}
        {connection?.hasApiKey && (
          <label className="flex items-center gap-2 text-sm sm:col-span-2">
            <input type="checkbox" checked={form.clearApiKey} onChange={(e) => setForm((f) => ({ ...f, clearApiKey: e.target.checked }))} />
            Xoá API key đang lưu
          </label>
        )}
        {connection && connection.extraHeaderNames.length > 0 && (
          <label className="flex items-center gap-2 text-sm sm:col-span-2">
            <input type="checkbox" checked={form.clearHeaders} onChange={(e) => setForm((f) => ({ ...f, clearHeaders: e.target.checked }))} />
            Xoá header bổ sung đang lưu
          </label>
        )}
        <div className="sm:col-span-2">
          <ErrorNote error={error} />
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
    </Modal>
  )
}

function TestDialog({ connection, onClose }: { connection: ProviderConnection; onClose: () => void }) {
  const [kind, setKind] = useState<'chat' | 'embedding'>('chat')
  const [model, setModel] = useState(connection.defaultChatModel ?? '')
  const [result, setResult] = useState<ProviderTestResult | null>(null)
  const test = useMutation({ mutationFn: () => providerApi.test(connection.id, kind, model), onSuccess: setResult })
  const models = useMutation({ mutationFn: () => providerApi.models(connection.id) })

  function changeKind(next: 'chat' | 'embedding') {
    setKind(next)
    setModel((next === 'chat' ? connection.defaultChatModel : connection.defaultEmbeddingModel) ?? '')
    setResult(null)
  }

  return (
    <Modal open title={`Kiểm tra "${connection.name}"`} onClose={onClose}>
      <div className="space-y-4">
        <div className="grid grid-cols-3 gap-3">
          <Field label="Loại">
            {(id) => (
              <Select id={id} value={kind} onChange={(e) => changeKind(e.target.value as 'chat' | 'embedding')}>
                <option value="chat">Chat</option>
                {connection.type !== 'ANTHROPIC' && <option value="embedding">Embedding</option>}
              </Select>
            )}
          </Field>
          <div className="col-span-2">
            <Field label="Model">{(id) => <Input id={id} value={model} onChange={(e) => setModel(e.target.value)} />}</Field>
          </div>
        </div>
        <div className="flex gap-2">
          <Button onClick={() => test.mutate()} loading={test.isPending} disabled={!model}>
            <Zap className="size-4" /> Gửi thử
          </Button>
          <Button variant="secondary" onClick={() => models.mutate()} loading={models.isPending}>
            <ListTree className="size-4" /> Lấy danh sách model
          </Button>
        </div>
        <ErrorNote error={test.error ?? models.error} />
        {result && (
          <div className={`flex items-start gap-2 rounded-lg p-3 text-sm ${result.ok ? 'bg-emerald-50 text-emerald-800' : 'bg-red-50 text-red-700'}`}>
            {result.ok ? <CheckCircle2 className="mt-0.5 size-4" /> : <XCircle className="mt-0.5 size-4" />}
            <div>
              <p className="font-medium">{result.ok ? `Thành công · ${result.latencyMs} ms` : 'Thất bại'}</p>
              <p className="break-words">{result.message}</p>
            </div>
          </div>
        )}
        {models.data && (
          <div className="max-h-56 overflow-y-auto rounded-lg border border-slate-200 p-2 text-sm">
            {models.data.length === 0 ? (
              <p className="text-slate-500">Nhà cung cấp không trả danh sách model.</p>
            ) : (
              models.data.map((m) => (
                <button key={m} type="button" className="block w-full truncate rounded px-2 py-1 text-left hover:bg-slate-100" onClick={() => setModel(m)}>
                  {m}
                </button>
              ))
            )}
          </div>
        )}
      </div>
    </Modal>
  )
}
