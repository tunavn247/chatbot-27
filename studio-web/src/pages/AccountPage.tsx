import { useMutation } from '@tanstack/react-query'
import { CheckCircle2 } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { useAuth } from '@/auth/auth-context'
import { Button, Card, ErrorNote, Field, Input, PageHeader } from '@/components/ui'
import { ApiError } from '@/lib/api/client'
import { changePasswordSchema, fieldErrors } from '@/lib/password'
import { roleLabel } from '@/lib/roles'

const EMPTY = { currentPassword: '', newPassword: '', confirm: '' }

/** CF-03: thông tin tài khoản + đổi mật khẩu (mọi vai trò). */
export function AccountPage() {
  const { user, workspace, role, changePassword } = useAuth()
  const [form, setForm] = useState(EMPTY)
  const [errors, setErrors] = useState<Record<string, string>>({})
  const change = useMutation({
    mutationFn: () => changePassword(form.currentPassword, form.newPassword),
    onSuccess: () => setForm(EMPTY),
    onError: (e) => {
      if (e instanceof ApiError && e.code === 'invalid_current_password') {
        setErrors({ currentPassword: e.message })
      } else if (e instanceof ApiError) {
        setErrors(e.fieldErrors)
      }
    },
  })

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    change.reset()
    const parsed = changePasswordSchema.safeParse(form)
    if (!parsed.success) {
      setErrors(fieldErrors(parsed.error))
      return
    }
    setErrors({})
    change.mutate()
  }

  const set = (key: keyof typeof form) => (e: { target: { value: string } }) =>
    setForm((f) => ({ ...f, [key]: e.target.value }))
  const showError = change.error instanceof ApiError && change.error.code === 'invalid_current_password' ? null : change.error

  return (
    <div className="mx-auto max-w-2xl p-6">
      <PageHeader title="Tài khoản" />
      <Card className="p-4 text-sm">
        <dl className="grid grid-cols-[8rem_1fr] gap-y-2">
          <dt className="text-slate-500">Tên hiển thị</dt>
          <dd>{user?.displayName}</dd>
          <dt className="text-slate-500">Email</dt>
          <dd>{user?.email}</dd>
          <dt className="text-slate-500">Workspace</dt>
          <dd>
            {workspace?.name} {role && <span className="text-slate-500">· {roleLabel(role)}</span>}
          </dd>
        </dl>
      </Card>

      <h2 className="mt-8 mb-3 text-sm font-semibold text-slate-700">Đổi mật khẩu</h2>
      <Card className="p-4">
        <form className="space-y-4" onSubmit={onSubmit} noValidate>
          <Field label="Mật khẩu hiện tại" error={errors.currentPassword}>
            {(id) => (
              <Input
                id={id}
                type="password"
                value={form.currentPassword}
                onChange={set('currentPassword')}
                autoComplete="current-password"
              />
            )}
          </Field>
          <Field label="Mật khẩu mới" error={errors.newPassword}>
            {(id) => (
              <Input id={id} type="password" value={form.newPassword} onChange={set('newPassword')} autoComplete="new-password" />
            )}
          </Field>
          <Field label="Nhập lại mật khẩu mới" error={errors.confirm}>
            {(id) => <Input id={id} type="password" value={form.confirm} onChange={set('confirm')} autoComplete="new-password" />}
          </Field>
          <ErrorNote error={showError} />
          {change.isSuccess && (
            <p className="flex items-center gap-2 text-sm text-emerald-700">
              <CheckCircle2 className="size-4" /> Đã đổi mật khẩu. Các thiết bị khác đã bị đăng xuất.
            </p>
          )}
          <Button type="submit" loading={change.isPending}>
            Đổi mật khẩu
          </Button>
        </form>
      </Card>
    </div>
  )
}
