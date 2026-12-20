import { useMutation } from '@tanstack/react-query'
import { MailCheck } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { z } from 'zod'
import { Button, ErrorNote, Field, Input } from '@/components/ui'
import { authApi } from '@/lib/api/endpoints'
import { AuthCard } from './AuthCard'

const emailSchema = z.email('Email không hợp lệ')

/** CF-03: gửi link đặt lại mật khẩu. Máy chủ luôn trả 202 nên trang không cho biết email có tài khoản hay không. */
export function ForgotPasswordPage() {
  const [email, setEmail] = useState('')
  const [fieldError, setFieldError] = useState<string>()
  const send = useMutation({ mutationFn: (value: string) => authApi.forgotPassword(value) })

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    const parsed = emailSchema.safeParse(email.trim())
    if (!parsed.success) {
      setFieldError(parsed.error.issues[0]?.message)
      return
    }
    setFieldError(undefined)
    send.mutate(parsed.data)
  }

  return (
    <AuthCard title="Quên mật khẩu">
      {send.isSuccess ? (
        <div className="space-y-3 text-sm text-slate-700">
          <p className="flex items-center gap-2 font-medium">
            <MailCheck className="size-4 text-emerald-600" /> Đã gửi yêu cầu
          </p>
          <p>
            Nếu <b>{email.trim()}</b> có tài khoản, một email chứa liên kết đặt lại mật khẩu sẽ tới trong vài phút. Liên
            kết chỉ dùng được một lần và hết hạn sau ít phút — hãy kiểm tra cả thư mục spam.
          </p>
        </div>
      ) : (
        <form className="space-y-4" onSubmit={onSubmit} noValidate>
          <p className="text-sm text-slate-600">Nhập email đăng nhập, chúng tôi sẽ gửi liên kết để đặt mật khẩu mới.</p>
          <Field label="Email" error={fieldError}>
            {(id) => (
              <Input id={id} type="email" value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="email" />
            )}
          </Field>
          <ErrorNote error={send.error} />
          <Button type="submit" className="w-full" loading={send.isPending}>
            Gửi liên kết
          </Button>
        </form>
      )}
      <p className="mt-4 text-center text-sm text-slate-500">
        <Link className="text-brand-700 hover:underline" to="/login">
          Quay lại đăng nhập
        </Link>
      </p>
    </AuthCard>
  )
}
