import type { ReactNode } from 'react'
import { Card } from '@/components/ui'

/** Khung chung cho các trang chưa đăng nhập (đăng nhập, đăng ký, quên / đặt lại mật khẩu). */
export function AuthCard({ title, children }: { title?: string; children: ReactNode }) {
  return (
    <div className="flex min-h-full items-center justify-center p-4">
      <Card className="w-full max-w-sm p-6">
        <div className="mb-6 flex items-center gap-2">
          <img src="/favicon.svg" alt="" className="size-8" />
          <div>
            <h1 className="font-semibold">{title ?? 'Tuna Studio'}</h1>
            <p className="text-xs text-slate-500">Chatbot trả lời theo tài liệu của bạn</p>
          </div>
        </div>
        {children}
      </Card>
    </div>
  )
}
