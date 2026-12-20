import { useMutation, useQuery } from '@tanstack/react-query'
import { MailOpen } from 'lucide-react'
import { useLocation, useNavigate } from 'react-router'
import { useAuth } from '@/auth/auth-context'
import { Badge, Button, Card, EmptyState, ErrorNote, Spinner } from '@/components/ui'
import { teamApi } from '@/lib/api/endpoints'
import { formatDateTime } from '@/lib/format'
import { tokenFromHash } from '@/lib/hash-token'
import { queryKeys } from '@/lib/queries'
import { roleLabel } from '@/lib/roles'

const CLOSED = {
  ACCEPTED: 'Lời mời này đã được sử dụng.',
  REVOKED: 'Lời mời này đã bị thu hồi.',
  EXPIRED: 'Lời mời này đã hết hạn — hãy nhờ quản trị viên gửi lại.',
} as const

/** CF-01: trang mở từ link mời `/invite#token=…` (đã đăng nhập — RequireAuth giữ nguyên fragment khi chuyển trang). */
export function InvitePage() {
  const { hash } = useLocation()
  const token = tokenFromHash(hash)
  const { user, switchWorkspace } = useAuth()
  const navigate = useNavigate()

  const preview = useQuery({
    queryKey: queryKeys.invitationPreview,
    queryFn: () => teamApi.preview(token ?? ''),
    enabled: token !== null,
    retry: false,
    gcTime: 0,
  })

  const accept = useMutation({
    mutationFn: async () => {
      const accepted = await teamApi.accept(token ?? '')
      await switchWorkspace(accepted.workspaceId)
    },
    onSuccess: () => navigate('/chat', { replace: true }),
  })

  if (!token) {
    return (
      <div className="p-6">
        <EmptyState icon={<MailOpen className="size-8" />} title="Liên kết mời không hợp lệ">
          Hãy mở đúng liên kết trong email hoặc tin nhắn mời.
        </EmptyState>
      </div>
    )
  }
  if (preview.isPending) return <Spinner label="Đang kiểm tra lời mời…" />

  const data = preview.data
  const emailMismatch = data && user && data.email.toLowerCase() !== user.email.toLowerCase()
  return (
    <div className="mx-auto max-w-lg p-6">
      <Card className="p-6">
        <div className="mb-4 flex items-center gap-3">
          <MailOpen className="size-8 text-brand-600" />
          <h1 className="text-lg font-semibold">Lời mời tham gia workspace</h1>
        </div>
        <ErrorNote error={preview.error ?? accept.error} />
        {data && (
          <>
            <p className="text-sm text-slate-700">
              {data.invitedBy ?? 'Quản trị viên'} mời <b>{data.email}</b> tham gia <b>{data.workspaceName}</b> với vai
              trò <Badge tone="blue">{roleLabel(data.role)}</Badge>
            </p>
            <p className="mt-1 text-xs text-slate-500">Hết hạn {formatDateTime(data.expiresAt)}</p>
            {data.status !== 'PENDING' ? (
              <p className="mt-4 text-sm text-amber-700">{CLOSED[data.status]}</p>
            ) : emailMismatch ? (
              <p className="mt-4 text-sm text-amber-700">
                Bạn đang đăng nhập bằng {user.email}. Hãy đăng xuất rồi đăng nhập (hoặc đăng ký) bằng {data.email} để
                chấp nhận lời mời.
              </p>
            ) : (
              <Button className="mt-5 w-full" loading={accept.isPending} onClick={() => accept.mutate()}>
                Tham gia {data.workspaceName}
              </Button>
            )}
          </>
        )}
      </Card>
    </div>
  )
}
