import { useMutation } from '@tanstack/react-query'
import { useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate } from 'react-router'
import { Button, ErrorNote, Field, Input } from '@/components/ui'
import { authApi } from '@/lib/api/endpoints'
import { tokenFromHash } from '@/lib/hash-token'
import { fieldErrors, newPasswordSchema } from '@/lib/password'
import { AuthCard } from './AuthCard'

/** CF-03: mở từ link email `/reset-password#token=…` (không cần đăng nhập). */
export function ResetPasswordPage() {
  const { hash } = useLocation()
  const token = tokenFromHash(hash)
  const navigate = useNavigate()
  const [form, setForm] = useState({ newPassword: '', confirm: '' })
  const [errors, setErrors] = useState<Record<string, string>>({})
  const reset = useMutation({
    mutationFn: (newPassword: string) => authApi.resetPassword(token ?? '', newPassword),
    onSuccess: () =>
      navigate('/login', { replace: true, state: { notice: 'Đã đặt mật khẩu mới — hãy đăng nhập lại.' } }),
  })

  if (!token) {
    return (
      <AuthCard title="Đặt lại mật khẩu">
        <p className="text-sm text-amber-700">Liên kết không hợp lệ. Hãy mở đúng liên kết trong email.</p>
        <p className="mt-4 text-center text-sm">
          <Link className="text-brand-700 hover:underline" to="/forgot-password">
            Gửi lại liên kết
          </Link>
        </p>
      </AuthCard>
    )
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    const parsed = newPasswordSchema.safeParse(form)
    if (!parsed.success) {
      setErrors(fieldErrors(parsed.error))
      return
    }
    setErrors({})
    reset.mutate(parsed.data.newPassword)
  }

  const set = (key: keyof typeof form) => (e: { target: { value: string } }) =>
    setForm((f) => ({ ...f, [key]: e.target.value }))

  return (
    <AuthCard title="Đặt lại mật khẩu">
      <form className="space-y-4" onSubmit={onSubmit} noValidate>
        <Field label="Mật khẩu mới" error={errors.newPassword}>
          {(id) => (
            <Input id={id} type="password" value={form.newPassword} onChange={set('newPassword')} autoComplete="new-password" />
          )}
        </Field>
        <Field label="Nhập lại mật khẩu mới" error={errors.confirm}>
          {(id) => <Input id={id} type="password" value={form.confirm} onChange={set('confirm')} autoComplete="new-password" />}
        </Field>
        <ErrorNote error={reset.error} />
        <p className="text-xs text-slate-500">Sau khi đổi, mọi thiết bị đang đăng nhập tài khoản này sẽ bị đăng xuất.</p>
        <Button type="submit" className="w-full" loading={reset.isPending}>
          Đặt mật khẩu mới
        </Button>
      </form>
      {reset.isError && (
        <p className="mt-4 text-center text-sm">
          <Link className="text-brand-700 hover:underline" to="/forgot-password">
            Gửi lại liên kết
          </Link>
        </p>
      )}
    </AuthCard>
  )
}
