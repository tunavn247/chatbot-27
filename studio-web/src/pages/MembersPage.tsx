import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Copy, MailCheck, Trash2, UserPlus, Users, X } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { useAuth } from '@/auth/auth-context'
import { Badge, Button, Card, EmptyState, ErrorNote, Field, Input, PageHeader, Select, Spinner } from '@/components/ui'
import { teamApi } from '@/lib/api/endpoints'
import type { CreatedInvitation, InvitationStatus } from '@/lib/api/types'
import { confirmAction } from '@/lib/confirm'
import { formatDateTime } from '@/lib/format'
import { queryKeys } from '@/lib/queries'
import { canChangeRole, canRemoveMember, invitableRoles, roleLabel } from '@/lib/roles'

const STATUS: Record<InvitationStatus, { label: string; tone: 'yellow' | 'green' | 'gray' | 'red' }> = {
  PENDING: { label: 'Đang chờ', tone: 'yellow' },
  ACCEPTED: { label: 'Đã tham gia', tone: 'green' },
  REVOKED: { label: 'Đã thu hồi', tone: 'gray' },
  EXPIRED: { label: 'Hết hạn', tone: 'red' },
}

/** CF-01: thành viên & lời mời của workspace hiện tại (OWNER/ADMIN). */
export function MembersPage() {
  const { user, role } = useAuth()
  const queryClient = useQueryClient()
  const members = useQuery({ queryKey: queryKeys.members, queryFn: teamApi.members })
  const invitations = useQuery({ queryKey: queryKeys.invitations, queryFn: teamApi.invitations })
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['workspace'] })

  const changeRole = useMutation({
    mutationFn: ({ userId, newRole }: { userId: string; newRole: string }) => teamApi.changeRole(userId, newRole),
    onSuccess: refresh,
  })
  const remove = useMutation({ mutationFn: teamApi.removeMember, onSuccess: refresh })
  const revoke = useMutation({ mutationFn: teamApi.revokeInvitation, onSuccess: refresh })

  return (
    <div className="mx-auto max-w-5xl p-6">
      <PageHeader
        title="Thành viên"
        description="Mời đồng nghiệp vào workspace. Thành viên chỉ trò chuyện với trợ lý; quản trị viên quản lý tài liệu, trợ lý và nhà cung cấp AI."
      />
      <InviteForm onInvited={refresh} />
      <ErrorNote error={members.error ?? changeRole.error ?? remove.error} />

      <h2 className="mt-8 mb-3 text-sm font-semibold text-slate-700">Thành viên</h2>
      {members.isPending ? (
        <Spinner />
      ) : (
        <Card className="divide-y divide-slate-100">
          {members.data?.map((m) => {
            const isSelf = m.userId === user?.id
            return (
              <div key={m.userId} className="flex flex-wrap items-center gap-3 p-4">
                <div className="min-w-0 flex-1">
                  <p className="truncate font-medium">
                    {m.displayName} {isSelf && <span className="text-xs text-slate-500">(bạn)</span>}
                  </p>
                  <p className="truncate text-xs text-slate-500">
                    {m.email} · tham gia {formatDateTime(m.joinedAt)}
                  </p>
                </div>
                {canChangeRole(role, m.role, isSelf) ? (
                  <Select
                    aria-label={`Vai trò của ${m.displayName}`}
                    className="w-40"
                    value={m.role}
                    disabled={changeRole.isPending}
                    onChange={(e) => changeRole.mutate({ userId: m.userId, newRole: e.target.value })}
                  >
                    <option value="MEMBER">{roleLabel('MEMBER')}</option>
                    <option value="ADMIN">{roleLabel('ADMIN')}</option>
                  </Select>
                ) : (
                  <Badge tone={m.role === 'MEMBER' ? 'gray' : 'blue'}>{roleLabel(m.role)}</Badge>
                )}
                {canRemoveMember(role, m.role, isSelf) && (
                  <Button
                    variant="ghost"
                    aria-label={`Xoá ${m.displayName}`}
                    onClick={() => {
                      if (confirmAction(`Xoá ${m.displayName} khỏi workspace? Người này sẽ mất quyền truy cập ngay ở lần làm mới phiên.`)) {
                        remove.mutate(m.userId)
                      }
                    }}
                  >
                    <Trash2 className="size-4" />
                  </Button>
                )}
              </div>
            )
          })}
        </Card>
      )}

      <h2 className="mt-8 mb-3 text-sm font-semibold text-slate-700">Lời mời</h2>
      <ErrorNote error={invitations.error ?? revoke.error} />
      {invitations.isPending ? (
        <Spinner />
      ) : invitations.data?.length === 0 ? (
        <EmptyState icon={<Users className="size-8" />} title="Chưa có lời mời nào" />
      ) : (
        <Card className="divide-y divide-slate-100">
          {invitations.data?.map((i) => (
            <div key={i.id} className="flex flex-wrap items-center gap-3 p-4">
              <div className="min-w-0 flex-1">
                <p className="truncate text-sm font-medium">{i.email}</p>
                <p className="text-xs text-slate-500">
                  {roleLabel(i.role)} · gửi {formatDateTime(i.createdAt)} · hết hạn {formatDateTime(i.expiresAt)}
                </p>
              </div>
              <Badge tone={STATUS[i.status].tone}>{STATUS[i.status].label}</Badge>
              {i.status === 'PENDING' && (
                <Button variant="ghost" aria-label={`Thu hồi lời mời ${i.email}`} onClick={() => revoke.mutate(i.id)}>
                  <X className="size-4" />
                </Button>
              )}
            </div>
          ))}
        </Card>
      )}
    </div>
  )
}

function InviteForm({ onInvited }: { onInvited: () => void }) {
  const { role } = useAuth()
  const roles = invitableRoles(role)
  const [email, setEmail] = useState('')
  const [inviteRole, setInviteRole] = useState('MEMBER')
  const [created, setCreated] = useState<CreatedInvitation | null>(null)
  const [copied, setCopied] = useState(false)

  const invite = useMutation({
    mutationFn: () => teamApi.invite(email.trim(), inviteRole),
    onSuccess: (result) => {
      setCreated(result)
      setCopied(false)
      setEmail('')
      onInvited()
    },
  })

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (email.trim()) invite.mutate()
  }

  const copy = async () => {
    if (!created) return
    await navigator.clipboard.writeText(created.inviteUrl)
    setCopied(true)
  }

  return (
    <Card className="p-4">
      <form onSubmit={submit} className="flex flex-wrap items-end gap-3">
        <div className="min-w-60 flex-1">
          <Field label="Email người được mời">
            {(id) => (
              <Input
                id={id}
                type="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="ten@congty.vn"
              />
            )}
          </Field>
        </div>
        <div className="w-44">
          <Field label="Vai trò">
            {(id) => (
              <Select id={id} value={inviteRole} onChange={(e) => setInviteRole(e.target.value)}>
                {roles.map((r) => (
                  <option key={r} value={r}>
                    {roleLabel(r)}
                  </option>
                ))}
              </Select>
            )}
          </Field>
        </div>
        <Button type="submit" loading={invite.isPending}>
          <UserPlus className="size-4" /> Mời
        </Button>
      </form>
      <ErrorNote error={invite.error} />
      {created && (
        <div className="mt-4 rounded-lg bg-slate-50 p-3 text-sm">
          <p className="flex items-center gap-2 font-medium">
            <MailCheck className="size-4 text-emerald-600" />
            {created.emailSent
              ? `Đã gửi email mời tới ${created.invitation.email}.`
              : `Đã tạo lời mời cho ${created.invitation.email} — chưa cấu hình email, hãy gửi liên kết này cho họ:`}
          </p>
          <div className="mt-2 flex gap-2">
            <Input readOnly value={created.inviteUrl} onFocus={(e) => e.target.select()} aria-label="Liên kết mời" />
            <Button variant="secondary" onClick={() => void copy()}>
              <Copy className="size-4" /> {copied ? 'Đã chép' : 'Chép'}
            </Button>
          </div>
          <p className="mt-2 text-xs text-slate-500">
            Liên kết chỉ hiển thị một lần, dùng được một lần và hết hạn {formatDateTime(created.invitation.expiresAt)}.
            Người nhận phải đăng nhập bằng đúng email được mời.
          </p>
        </div>
      )}
    </Card>
  )
}
