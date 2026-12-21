import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Code2, Copy, Pencil, Plus, Power } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { Badge, Button, Card, EmptyState, ErrorNote, Field, Input, Modal, Select, Spinner, Textarea } from '@/components/ui'
import { assistantApi, widgetApi } from '@/lib/api/endpoints'
import type { ChatWidget, ChatWidgetInput } from '@/lib/api/types'
import { confirmAction } from '@/lib/confirm'
import { formatDateTime } from '@/lib/format'
import { queryKeys } from '@/lib/queries'
import { DEFAULT_WIDGET_COLOR, embedSnippet, isValidColor, parseOrigins, widgetStatus } from '@/lib/widgets'

/** CF-61: widget chat nhúng vào website — khoá công khai + danh sách origin được phép. */
export function WidgetSection() {
  const queryClient = useQueryClient()
  const widgets = useQuery({ queryKey: queryKeys.widgets, queryFn: widgetApi.list })
  const [editing, setEditing] = useState<ChatWidget | 'new' | null>(null)
  const [embedding, setEmbedding] = useState<ChatWidget | null>(null)
  const disable = useMutation({
    mutationFn: widgetApi.disable,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: queryKeys.widgets }),
  })

  return (
    <section className="mt-10" aria-labelledby="widgets-heading">
      <div className="mb-3 flex items-end justify-between gap-4">
        <div>
          <h2 id="widgets-heading" className="text-lg font-semibold">
            Widget nhúng website
          </h2>
          <p className="text-sm text-slate-600">
            Đặt trợ lý lên website bằng một thẻ <code>&lt;script&gt;</code>. Khoá widget là công khai; chỉ các website (origin)
            trong danh sách mới dùng được. Lượt chat của khách tính vào hạn mức token của workspace.
          </p>
        </div>
        <Button onClick={() => setEditing('new')}>
          <Plus className="size-4" /> Tạo widget
        </Button>
      </div>

      <ErrorNote error={widgets.error ?? disable.error} />
      {widgets.isPending ? (
        <Spinner />
      ) : (widgets.data ?? []).length === 0 ? (
        <EmptyState icon={<Code2 className="size-8" />} title="Chưa có widget nào">
          Tạo widget để khách truy cập website hỏi trợ lý ngay trên trang.
        </EmptyState>
      ) : (
        <Card className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="border-b border-slate-200 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-2 font-medium">Tên</th>
                <th className="px-4 py-2 font-medium">Trợ lý</th>
                <th className="px-4 py-2 font-medium">Website được phép</th>
                <th className="px-4 py-2 font-medium">Tạo</th>
                <th className="px-4 py-2 font-medium">Trạng thái</th>
                <th className="px-4 py-2" />
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {(widgets.data ?? []).map((w) => {
                const active = widgetStatus(w) === 'active'
                return (
                  <tr key={w.id} className={active ? undefined : 'text-slate-400'}>
                    <td className="min-w-40 px-4 py-2 font-medium">
                      <span className="inline-flex items-center gap-2">
                        <span className="size-3 rounded-full" style={{ background: w.color }} aria-hidden />
                        {w.name}
                      </span>
                    </td>
                    <td className="min-w-32 px-4 py-2">{w.assistantName ?? 'Trợ lý đã xoá'}</td>
                    <td className="min-w-56 px-4 py-2">
                      {w.allowedOrigins.map((o) => (
                        <div key={o} className="truncate font-mono text-xs">
                          {o}
                        </div>
                      ))}
                    </td>
                    <td className="whitespace-nowrap px-4 py-2 text-xs">
                      {formatDateTime(w.createdAt)}
                      {w.createdBy && <div className="max-w-48 truncate text-slate-500">{w.createdBy}</div>}
                    </td>
                    <td className="px-4 py-2">
                      <span className="whitespace-nowrap">
                        <Badge tone={active ? 'green' : 'red'}>{active ? 'Đang bật' : 'Đã tắt'}</Badge>
                      </span>
                    </td>
                    <td className="px-4 py-2">
                      {active && (
                        <div className="flex justify-end gap-1">
                          <Button variant="secondary" onClick={() => setEmbedding(w)}>
                            <Code2 className="size-4" /> Mã nhúng
                          </Button>
                          <Button variant="ghost" aria-label={`Sửa widget ${w.name}`} onClick={() => setEditing(w)}>
                            <Pencil className="size-4" />
                          </Button>
                          <Button
                            variant="ghost"
                            aria-label={`Tắt widget ${w.name}`}
                            onClick={() =>
                              confirmAction(
                                `Tắt widget "${w.name}"? Website đang nhúng sẽ không hiện khung chat nữa, không bật lại được.`,
                              ) && disable.mutate(w.id)
                            }
                          >
                            <Power className="size-4" />
                          </Button>
                        </div>
                      )}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </Card>
      )}

      {editing && (
        <Modal open title={editing === 'new' ? 'Tạo widget' : 'Sửa widget'} onClose={() => setEditing(null)} wide>
          <WidgetForm
            widget={editing === 'new' ? null : editing}
            onClose={() => setEditing(null)}
            onCreated={(w) => {
              setEditing(null)
              setEmbedding(w)
            }}
          />
        </Modal>
      )}
      {embedding && (
        <Modal open title={`Mã nhúng · ${embedding.name}`} onClose={() => setEmbedding(null)} wide>
          <EmbedCode widget={embedding} />
        </Modal>
      )}
    </section>
  )
}

function EmbedCode({ widget }: { widget: ChatWidget }) {
  const snippet = embedSnippet(window.location.origin, widget.publicKey)
  const [copied, setCopied] = useState(false)
  return (
    <div className="space-y-3 p-5 text-sm">
      <p>
        Dán đoạn mã này vào trang (trước <code>&lt;/body&gt;</code>) của website:{' '}
        {widget.allowedOrigins.map((o) => (
          <code key={o} className="mr-1">
            {o}
          </code>
        ))}
      </p>
      <pre className="overflow-x-auto whitespace-pre-wrap break-all rounded-md bg-slate-900 p-3 font-mono text-xs text-slate-100">
        {snippet}
      </pre>
      <Button
        variant="secondary"
        onClick={() => {
          void navigator.clipboard?.writeText(snippet).then(() => setCopied(true))
        }}
      >
        <Copy className="size-4" /> {copied ? 'Đã sao chép' : 'Sao chép mã'}
      </Button>
      <p className="text-xs text-slate-500">
        Khoá widget nằm công khai trong HTML — an toàn vì chỉ dùng được từ các website trên và chỉ để chat với trợ lý này. Cần
        thêm website khác thì sửa danh sách origin; muốn ngừng ngay thì tắt widget.
      </p>
    </div>
  )
}

function WidgetForm({
  widget,
  onClose,
  onCreated,
}: {
  widget: ChatWidget | null
  onClose: () => void
  onCreated: (widget: ChatWidget) => void
}) {
  const queryClient = useQueryClient()
  const assistants = useQuery({ queryKey: queryKeys.assistants, queryFn: assistantApi.list })
  const [name, setName] = useState(widget?.name ?? '')
  const [assistantId, setAssistantId] = useState(widget?.assistantId ?? '')
  const [origins, setOrigins] = useState(widget?.allowedOrigins.join('\n') ?? '')
  const [title, setTitle] = useState(widget?.title ?? '')
  const [welcome, setWelcome] = useState(widget?.welcomeMessage ?? '')
  const [color, setColor] = useState(widget?.color ?? DEFAULT_WIDGET_COLOR)
  const chosen = assistantId || assistants.data?.[0]?.id || ''
  const parsed = parseOrigins(origins)
  const originError =
    parsed.invalid.length > 0
      ? `Origin không hợp lệ: ${parsed.invalid.join(', ')} — dạng https://ten-mien[:cổng], không có đường dẫn`
      : undefined

  const save = useMutation({
    mutationFn: (input: ChatWidgetInput) => (widget ? widgetApi.update(widget.id, input) : widgetApi.create(input)),
    onSuccess: async (saved) => {
      await queryClient.invalidateQueries({ queryKey: queryKeys.widgets })
      if (widget) onClose()
      else onCreated(saved)
    },
  })

  function onSubmit(e: FormEvent) {
    e.preventDefault()
    if (originError || parsed.origins.length === 0 || !isValidColor(color)) return
    save.mutate({
      name: name.trim(),
      assistantId: chosen,
      allowedOrigins: parsed.origins,
      title: title.trim() || null,
      welcomeMessage: welcome.trim() || null,
      color: color.trim().toLowerCase(),
    })
  }

  if (assistants.isPending) return <Spinner />
  if ((assistants.data ?? []).length === 0) {
    return <p className="p-5 text-sm text-slate-600">Tạo trợ lý trước khi tạo widget.</p>
  }
  return (
    <form className="space-y-4 p-5" onSubmit={onSubmit}>
      <div className="grid gap-4 sm:grid-cols-2">
        <Field label="Tên" hint="Chỉ hiện trong Studio, ví dụ: Website bán hàng">
          {(id) => <Input id={id} required maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />}
        </Field>
        <Field label="Trợ lý">
          {(id) => (
            <Select id={id} value={chosen} onChange={(e) => setAssistantId(e.target.value)}>
              {(assistants.data ?? []).map((a) => (
                <option key={a.id} value={a.id}>
                  {a.name}
                </option>
              ))}
            </Select>
          )}
        </Field>
      </div>
      <Field
        label="Website được phép (origin)"
        hint="Mỗi dòng một origin, ví dụ https://www.congty.vn — tối đa 20. Không có đường dẫn."
        error={originError}
      >
        {(id) => (
          <Textarea
            id={id}
            required
            rows={3}
            className="font-mono text-xs"
            placeholder="https://www.congty.vn"
            value={origins}
            onChange={(e) => setOrigins(e.target.value)}
          />
        )}
      </Field>
      <div className="grid gap-4 sm:grid-cols-[1fr_auto]">
        <Field label="Tiêu đề khung chat" hint="Trống = tên trợ lý">
          {(id) => <Input id={id} maxLength={100} value={title} onChange={(e) => setTitle(e.target.value)} />}
        </Field>
        <Field label="Màu chủ đạo" error={isValidColor(color) ? undefined : 'Dạng #rrggbb'}>
          {(id) => (
            <span className="flex items-center gap-2">
              <input
                type="color"
                aria-label="Chọn màu"
                className="h-9 w-10 cursor-pointer rounded border border-slate-300"
                value={isValidColor(color) ? color : DEFAULT_WIDGET_COLOR}
                onChange={(e) => setColor(e.target.value)}
              />
              <span className="w-28">
                <Input id={id} value={color} onChange={(e) => setColor(e.target.value)} />
              </span>
            </span>
          )}
        </Field>
      </div>
      <Field label="Lời chào" hint="Hiện khi khách mở khung chat lần đầu (tuỳ chọn, tối đa 500 ký tự)">
        {(id) => <Textarea id={id} rows={2} maxLength={500} value={welcome} onChange={(e) => setWelcome(e.target.value)} />}
      </Field>
      <ErrorNote error={assistants.error ?? save.error} />
      <div className="flex justify-end gap-2">
        <Button variant="secondary" onClick={onClose}>
          Huỷ
        </Button>
        <Button
          type="submit"
          loading={save.isPending}
          disabled={!!originError || parsed.origins.length === 0 || !isValidColor(color)}
        >
          {widget ? 'Lưu' : 'Tạo widget'}
        </Button>
      </div>
    </form>
  )
}
