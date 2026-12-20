import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Gauge, Pencil } from 'lucide-react'
import { clsx } from 'clsx'
import { useState, type FormEvent } from 'react'
import { Badge, Button, Card, ErrorNote, Field, Input, Spinner } from '@/components/ui'
import { usageApi } from '@/lib/api/endpoints'
import type { TokenQuota } from '@/lib/api/types'
import { confirmAction } from '@/lib/confirm'
import { formatDateTime } from '@/lib/format'
import { queryKeys } from '@/lib/queries'
import {
  TOKEN_LIMIT_PRESETS,
  formatNumber,
  parseTokenLimit,
  quotaLevel,
  quotaPercent,
  type QuotaLevel,
} from '@/lib/usage'

const BAR: Record<QuotaLevel, string> = {
  ok: 'bg-brand-600',
  warning: 'bg-amber-500',
  exceeded: 'bg-red-600',
}

/**
 * CF-16 (FR-15): hạn mức token câu trả lời theo tháng UTC — độc lập với bộ chọn kỳ của dashboard. Đếm cả câu trả lời
 * của hội thoại đã xoá (khác số liệu dashboard).
 */
export function TokenQuotaCard() {
  const quota = useQuery({ queryKey: queryKeys.tokenQuota, queryFn: usageApi.quota })
  const [editing, setEditing] = useState(false)

  return (
    <section aria-labelledby="token-quota-title" className="mb-6">
      <Card className="p-4">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="flex items-center gap-2">
            <Gauge className="size-5 text-slate-500" aria-hidden />
            <h2 id="token-quota-title" className="text-sm font-semibold text-slate-700">
              Hạn mức token tháng {quota.data ? monthLabel(quota.data.period) : 'này'}
            </h2>
            {quota.data?.exceeded && <Badge tone="red">Đã chạm hạn mức</Badge>}
          </div>
          {quota.data && !editing && (
            <Button variant="secondary" onClick={() => setEditing(true)}>
              <Pencil className="size-4" aria-hidden />
              {quota.data.monthlyTokenLimit === null ? 'Đặt hạn mức' : 'Sửa hạn mức'}
            </Button>
          )}
        </div>
        <ErrorNote error={quota.error} />
        {quota.isPending ? (
          <Spinner />
        ) : quota.data ? (
          <>
            <QuotaUsage quota={quota.data} />
            {editing && <QuotaForm quota={quota.data} onDone={() => setEditing(false)} />}
          </>
        ) : null}
      </Card>
    </section>
  )
}

function QuotaUsage({ quota }: { quota: TokenQuota }) {
  const limit = quota.monthlyTokenLimit
  const resets = `Đặt lại ${formatDateTime(quota.resetsAt)}`
  if (limit === null) {
    return (
      <p className="mt-3 text-sm text-slate-600">
        <span className="text-xl font-semibold tabular-nums text-slate-900">{formatNumber(quota.usedTokens)}</span> token
        đã dùng · {formatNumber(quota.assistantMessages)} câu trả lời · <strong>không giới hạn</strong>. {resets}.
      </p>
    )
  }
  const level = quotaLevel(quota.usedTokens, limit)
  const percent = quotaPercent(quota.usedTokens, limit)
  return (
    <div className="mt-3">
      <div className="flex flex-wrap items-baseline justify-between gap-2 text-sm text-slate-600">
        <p>
          <span className="text-xl font-semibold tabular-nums text-slate-900">{formatNumber(quota.usedTokens)}</span>
          {' / '}
          <span className="tabular-nums">{formatNumber(limit)}</span> token · {formatNumber(quota.assistantMessages)} câu
          trả lời
        </p>
        <p className="tabular-nums">
          {percent}% · còn {formatNumber(quota.remainingTokens ?? 0)} · {resets}
        </p>
      </div>
      <div
        role="progressbar"
        aria-label="Token đã dùng so với hạn mức"
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={percent}
        className="mt-2 h-2.5 overflow-hidden rounded-full bg-slate-100"
      >
        <div className={clsx('h-full rounded-full', BAR[level])} style={{ width: `${percent}%` }} />
      </div>
      {level === 'exceeded' ? (
        <p role="status" className="mt-2 text-sm text-red-700">
          Lượt chat mới đang bị từ chối cho tới khi hạn mức đặt lại hoặc được nâng lên.
        </p>
      ) : level === 'warning' ? (
        <p role="status" className="mt-2 text-sm text-amber-800">
          Đã dùng trên 80% hạn mức tháng này.
        </p>
      ) : null}
    </div>
  )
}

function QuotaForm({ quota, onDone }: { quota: TokenQuota; onDone: () => void }) {
  const queryClient = useQueryClient()
  const [text, setText] = useState(quota.monthlyTokenLimit === null ? '' : formatNumber(quota.monthlyTokenLimit))
  const [error, setError] = useState<string>()
  const save = useMutation({
    mutationFn: usageApi.putQuota,
    onSuccess: (next) => {
      queryClient.setQueryData(queryKeys.tokenQuota, next)
      onDone()
    },
  })

  const submit = (e: FormEvent) => {
    e.preventDefault()
    const parsed = parseTokenLimit(text)
    if ('error' in parsed) {
      setError(parsed.error)
      return
    }
    setError(undefined)
    save.mutate(parsed.value)
  }

  const clear = () => {
    if (confirmAction('Bỏ hạn mức token? Workspace sẽ không còn bị chặn chat khi dùng nhiều token.')) save.mutate(null)
  }

  return (
    <form onSubmit={submit} className="mt-4 border-t border-slate-100 pt-4">
      <div className="grid gap-3 sm:grid-cols-[16rem_auto] sm:items-start">
        <Field label="Token mỗi tháng (vào + ra)" error={error}>
          {(id) => (
            <Input
              id={id}
              inputMode="numeric"
              autoFocus
              value={text}
              onChange={(e) => setText(e.target.value)}
              placeholder="vd. 5.000.000"
            />
          )}
        </Field>
        <div className="flex flex-wrap gap-2 sm:mt-6">
          {TOKEN_LIMIT_PRESETS.map((preset) => (
            <Button key={preset} type="button" variant="ghost" onClick={() => setText(formatNumber(preset))}>
              {preset / 1_000_000} triệu
            </Button>
          ))}
        </div>
      </div>
      <p className="mt-2 text-xs text-slate-500">
        Tính trên token của câu trả lời (gồm bước viết lại câu hỏi), theo tháng UTC — với giờ Việt Nam, kỳ mới bắt đầu lúc
        7:00 sáng ngày 1. Hạn mức <strong>mềm</strong>: kiểm tra trước mỗi lượt chat, lượt đang chạy không bị cắt nên có thể
        vượt một chút. Áp dụng cho mọi thành viên.
      </p>
      <ErrorNote error={save.error} />
      <div className="mt-3 flex flex-wrap gap-2">
        <Button type="submit" loading={save.isPending}>
          Lưu hạn mức
        </Button>
        <Button type="button" variant="secondary" onClick={onDone} disabled={save.isPending}>
          Huỷ
        </Button>
        {quota.monthlyTokenLimit !== null && (
          <Button type="button" variant="ghost" onClick={clear} disabled={save.isPending}>
            Bỏ hạn mức
          </Button>
        )}
      </div>
    </form>
  )
}

/** "2026-12" → "12/2026". */
function monthLabel(period: string): string {
  const [year, month] = period.split('-')
  return `${Number(month)}/${year}`
}
