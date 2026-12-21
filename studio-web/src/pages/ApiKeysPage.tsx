import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Copy, KeySquare, Plus, ShieldAlert, X } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { WidgetSection } from '@/components/widgets/WidgetSection'
import { Badge, Button, Card, EmptyState, ErrorNote, Field, Input, Modal, PageHeader, Select, Spinner } from '@/components/ui'
import { apiKeyApi, assistantApi } from '@/lib/api/endpoints'
import type { ApiKey, CreatedApiKey } from '@/lib/api/types'
import { curlExample, keyStatus, maskedKey, type ApiKeyStatus } from '@/lib/apiKeys'
import { confirmAction } from '@/lib/confirm'
import { formatDateTime } from '@/lib/format'
import { queryKeys } from '@/lib/queries'

const STATUS: Record<ApiKeyStatus, { label: string; tone: 'green' | 'gray' | 'red' }> = {
  active: { label: 'Đang dùng', tone: 'green' },
  unused: { label: 'Chưa dùng', tone: 'gray' },
  revoked: { label: 'Đã thu hồi', tone: 'red' },
}

/** CF-60: khoá API để hệ thống khác chat với một trợ lý qua `/api/public/v1`. */
export function ApiKeysPage() {
  const queryClient = useQueryClient()
  const [creating, setCreating] = useState(false)
  const keys = useQuery({ queryKey: queryKeys.apiKeys, queryFn: apiKeyApi.list })
  const revoke = useMutation({
    mutationFn: apiKeyApi.revoke,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: queryKeys.apiKeys }),
  })

  const onRevoke = (key: ApiKey) => {
    if (confirmAction(`Thu hồi khoá "${key.name}"? Hệ thống đang dùng khoá này sẽ bị từ chối ngay, không hoàn tác được.`)) {
      revoke.mutate(key.id)
    }
  }

  return (
    <div className="mx-auto max-w-6xl p-6">
      <PageHeader
        title="API & tích hợp"
        description="Khoá API cho phép backend, bot hay công cụ tự động hoá của bạn chat với một trợ lý qua API. Mỗi khoá chỉ dùng được với đúng một trợ lý."
        actions={
          <Button onClick={() => setCreating(true)}>
            <Plus className="size-4" /> Tạo khoá
          </Button>
        }
      />

      <div className="mb-4 flex gap-2 rounded-lg border border-amber-200 bg-amber-50 p-3 text-sm text-amber-900">
        <ShieldAlert className="mt-0.5 size-4 shrink-0" aria-hidden />
        <p>
          Khoá là bí mật: chỉ dùng phía máy chủ, không nhúng vào website hay ứng dụng di động. Lộ khoá thì thu hồi và tạo khoá
          mới. Lượt chat qua khoá tính vào hạn mức token và dashboard chi phí của workspace.
        </p>
      </div>

      <ErrorNote error={keys.error ?? revoke.error} />
      {keys.isPending ? (
        <Spinner />
      ) : (keys.data ?? []).length === 0 ? (
        <EmptyState icon={<KeySquare className="size-8" />} title="Chưa có khoá API nào">
          Tạo khoá để tích hợp trợ lý vào hệ thống khác.
        </EmptyState>
      ) : (
        <Card className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="border-b border-slate-200 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-2 font-medium">Tên</th>
                <th className="px-4 py-2 font-medium">Trợ lý</th>
                <th className="px-4 py-2 font-medium">Khoá</th>
                <th className="px-4 py-2 font-medium">Tạo</th>
                <th className="px-4 py-2 font-medium">Dùng lần cuối</th>
                <th className="px-4 py-2 font-medium">Trạng thái</th>
                <th className="px-4 py-2" />
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {(keys.data ?? []).map((key) => {
                const status = keyStatus(key)
                return (
                  <tr key={key.id} className={status === 'revoked' ? 'text-slate-400' : undefined}>
                    <td className="min-w-40 px-4 py-2 font-medium">{key.name}</td>
                    <td className="min-w-36 px-4 py-2">{key.assistantName ?? '—'}</td>
                    <td className="whitespace-nowrap px-4 py-2 font-mono text-xs">{maskedKey(key)}</td>
                    <td className="px-4 py-2 text-xs">
                      <div className="whitespace-nowrap">{formatDateTime(key.createdAt)}</div>
                      {key.createdBy && (
                        <div className="max-w-48 truncate text-slate-500" title={key.createdBy}>
                          {key.createdBy}
                        </div>
                      )}
                    </td>
                    <td className="whitespace-nowrap px-4 py-2 text-xs">{key.lastUsedAt ? formatDateTime(key.lastUsedAt) : '—'}</td>
                    <td className="whitespace-nowrap px-4 py-2">
                      <Badge tone={STATUS[status].tone}>{STATUS[status].label}</Badge>
                    </td>
                    <td className="px-4 py-2 text-right">
                      {status !== 'revoked' && (
                        <Button variant="ghost" aria-label={`Thu hồi khoá ${key.name}`} onClick={() => onRevoke(key)}>
                          <X className="size-4" />
                        </Button>
                      )}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </Card>
      )}

      <Modal open={creating} title="Tạo khoá API" onClose={() => setCreating(false)} wide>
        <CreateKeyForm onClose={() => setCreating(false)} />
      </Modal>

      <WidgetSection />
    </div>
  )
}

function CreateKeyForm({ onClose }: { onClose: () => void }) {
  const queryClient = useQueryClient()
  const assistants = useQuery({ queryKey: queryKeys.assistants, queryFn: assistantApi.list })
  const [name, setName] = useState('')
  const [assistantId, setAssistantId] = useState('')
  const [created, setCreated] = useState<CreatedApiKey | null>(null)
  const [copied, setCopied] = useState<'key' | 'curl' | null>(null)
  const chosen = assistantId || assistants.data?.[0]?.id || ''

  const create = useMutation({
    mutationFn: () => apiKeyApi.create({ name: name.trim(), assistantId: chosen }),
    onSuccess: (result) => {
      setCreated(result)
      void queryClient.invalidateQueries({ queryKey: queryKeys.apiKeys })
    },
  })

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (name.trim() && chosen) create.mutate()
  }

  const copy = async (what: 'key' | 'curl', text: string) => {
    await navigator.clipboard.writeText(text)
    setCopied(what)
  }

  if (created) {
    const example = curlExample(window.location.origin, created.secret)
    return (
      <div className="space-y-4 p-5 text-sm">
        <p className="rounded-lg bg-amber-50 p-3 text-amber-900">
          Đây là lần <strong>duy nhất</strong> khoá được hiển thị. Lưu nó vào nơi an toàn (biến môi trường, kho bí mật) trước
          khi đóng hộp này.
        </p>
        <div>
          <p className="mb-1 font-medium">Khoá “{created.apiKey.name}”</p>
          <div className="flex gap-2">
            <Input readOnly value={created.secret} onFocus={(e) => e.target.select()} aria-label="Khoá API" className="font-mono text-xs" />
            <Button variant="secondary" onClick={() => void copy('key', created.secret)}>
              <Copy className="size-4" /> {copied === 'key' ? 'Đã chép' : 'Chép'}
            </Button>
          </div>
        </div>
        <div>
          <div className="mb-1 flex items-center justify-between">
            <p className="font-medium">Thử gọi API</p>
            <Button variant="ghost" onClick={() => void copy('curl', example)}>
              <Copy className="size-4" /> {copied === 'curl' ? 'Đã chép' : 'Chép lệnh'}
            </Button>
          </div>
          <pre className="overflow-x-auto rounded-lg bg-slate-900 p-3 text-xs text-slate-100">{example}</pre>
          <p className="mt-2 text-xs text-slate-500">
            Trả về Server-Sent Events giống trang Trò chuyện. Hỏi tiếp trong cùng hội thoại bằng cách gửi thêm{' '}
            <code>conversationId</code> lấy từ event <code>conversation</code> hoặc <code>done</code>.
          </p>
        </div>
        <div className="flex justify-end">
          <Button onClick={onClose}>Đã lưu khoá, đóng</Button>
        </div>
      </div>
    )
  }

  return (
    <form onSubmit={submit} className="space-y-4 p-5">
      {assistants.isPending ? (
        <Spinner />
      ) : (assistants.data ?? []).length === 0 ? (
        <p className="text-sm text-slate-600">Cần tạo một trợ lý trước khi tạo khoá API.</p>
      ) : (
        <>
          <Field label="Tên khoá" hint="Để nhận ra nơi dùng khoá, vd. “Website bán hàng”, “Bot Zalo nội bộ”.">
            {(id) => (
              <Input id={id} required maxLength={100} value={name} onChange={(e) => setName(e.target.value)} autoFocus />
            )}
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
        </>
      )}
      <ErrorNote error={assistants.error ?? create.error} />
      <div className="flex justify-end gap-2">
        <Button variant="secondary" type="button" onClick={onClose}>
          Huỷ
        </Button>
        <Button type="submit" loading={create.isPending} disabled={!name.trim() || !chosen}>
          Tạo khoá
        </Button>
      </div>
    </form>
  )
}
