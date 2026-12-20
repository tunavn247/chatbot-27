import { useState, type FormEvent } from 'react'
import { Link, Navigate, useLocation, useNavigate } from 'react-router'
import { z } from 'zod'
import { useAuth } from '@/auth/auth-context'
import { Button, ErrorNote, Field, Input } from '@/components/ui'
import { ApiError } from '@/lib/api/client'
import { AuthCard } from './AuthCard'

const loginSchema = z.object({
  email: z.email('Email không hợp lệ'),
  password: z.string().min(1, 'Nhập mật khẩu'),
})

const registerSchema = loginSchema.extend({
  password: z.string().min(8, 'Mật khẩu tối thiểu 8 ký tự').max(128),
  displayName: z.string().trim().min(1, 'Nhập tên hiển thị').max(100),
})

export function LoginPage({ mode }: { mode: 'login' | 'register' }) {
  const auth = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const [form, setForm] = useState({ email: '', password: '', displayName: '' })
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})
  const [error, setError] = useState<unknown>(null)
  const [submitting, setSubmitting] = useState(false)
  const isRegister = mode === 'register'
  const navState = location.state as { from?: string; notice?: string } | null
  const from = navState?.from ?? '/chat'

  if (auth.status === 'authenticated') return <Navigate to={from} replace />

  async function onSubmit(event: FormEvent) {
    event.preventDefault()
    setError(null)
    const parsed = (isRegister ? registerSchema : loginSchema).safeParse(form)
    if (!parsed.success) {
      setFieldErrors(Object.fromEntries(parsed.error.issues.map((i) => [String(i.path[0]), i.message])))
      return
    }
    setFieldErrors({})
    setSubmitting(true)
    try {
      if (isRegister) await auth.register(form.email, form.password, form.displayName)
      else await auth.login(form.email, form.password)
      navigate(from, { replace: true })
    } catch (e) {
      setError(e)
      if (e instanceof ApiError) setFieldErrors(e.fieldErrors)
    } finally {
      setSubmitting(false)
    }
  }

  const set = (key: keyof typeof form) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [key]: e.target.value }))

  return (
    <AuthCard>
      {navState?.notice && !isRegister && (
        <p className="mb-4 rounded-lg bg-emerald-50 p-3 text-sm text-emerald-800">{navState.notice}</p>
      )}
      <form className="space-y-4" onSubmit={onSubmit} noValidate>
        {isRegister && (
          <Field label="Tên hiển thị" error={fieldErrors.displayName}>
            {(id) => <Input id={id} value={form.displayName} onChange={set('displayName')} autoComplete="name" />}
          </Field>
        )}
        <Field label="Email" error={fieldErrors.email}>
          {(id) => <Input id={id} type="email" value={form.email} onChange={set('email')} autoComplete="email" />}
        </Field>
        <Field label="Mật khẩu" error={fieldErrors.password}>
          {(id) => (
            <Input
              id={id}
              type="password"
              value={form.password}
              onChange={set('password')}
              autoComplete={isRegister ? 'new-password' : 'current-password'}
            />
          )}
        </Field>
        {!isRegister && (
          <p className="-mt-2 text-right text-sm">
            <Link className="text-brand-700 hover:underline" to="/forgot-password">
              Quên mật khẩu?
            </Link>
          </p>
        )}
        <ErrorNote error={error} />
        <Button type="submit" className="w-full" loading={submitting}>
          {isRegister ? 'Tạo tài khoản' : 'Đăng nhập'}
        </Button>
      </form>
      <p className="mt-4 text-center text-sm text-slate-500">
        {isRegister ? (
          <>
            Đã có tài khoản? <Link className="text-brand-700 hover:underline" to="/login" state={location.state}>Đăng nhập</Link>
          </>
        ) : (
          <>
            Chưa có tài khoản? <Link className="text-brand-700 hover:underline" to="/register" state={location.state}>Đăng ký</Link>
          </>
        )}
      </p>
    </AuthCard>
  )
}
