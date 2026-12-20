import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { AlertTriangle, BarChart3, Info, Pencil, Save, Trash2 } from 'lucide-react'
import { clsx } from 'clsx'
import { useMemo, useState, type FormEvent, type ReactNode } from 'react'
import { DailyChart, type ChartMetric } from '@/components/usage/DailyChart'
import { TokenQuotaCard } from '@/components/usage/TokenQuotaCard'
import { Badge, Button, Card, EmptyState, ErrorNote, Field, Input, PageHeader, Select, Spinner } from '@/components/ui'
import { usageApi } from '@/lib/api/endpoints'
import type { ModelPrice, UsageDimension, UsageRange } from '@/lib/api/types'
import { confirmAction } from '@/lib/confirm'
import { formatDateTime } from '@/lib/format'
import { queryKeys, useCatalog } from '@/lib/queries'
import {
  USAGE_PERIODS,
  browserTimeZone,
  formatCost,
  formatCosts,
  formatDate,
  formatNumber,
  parsePrice,
  periodRange,
  priceSuggestions,
  type UsagePeriodKey,
} from '@/lib/usage'

const DIMENSIONS: { key: UsageDimension; label: string; column: string }[] = [
  { key: 'model', label: 'Model', column: 'Model' },
  { key: 'assistant', label: 'Trợ lý', column: 'Trợ lý' },
  { key: 'user', label: 'Thành viên', column: 'Thành viên' },
]

/** CF-15 (FR-53): usage & chi phí ước tính của workspace (OWNER/ADMIN). */
export function UsagePage() {
  const [period, setPeriod] = useState<UsagePeriodKey>('30d')
  const tz = useMemo(() => browserTimeZone(), [])
  const range = useMemo(() => periodRange(period, new Date(), tz), [period, tz])
  const summary = useQuery({
    queryKey: queryKeys.usageSummary(range.from, range.to, range.tz),
    queryFn: () => usageApi.summary(range),
  })

  return (
    <div className="mx-auto max-w-6xl p-6">
      <PageHeader
        title="Sử dụng & chi phí"
        description={`Token và chi phí ước tính của các câu trả lời trong workspace · ${formatDate(range.from)} – ${formatDate(range.to)} (${tz})`}
        actions={
          <div role="group" aria-label="Chọn kỳ" className="flex rounded-lg border border-slate-300 bg-white p-0.5">
            {USAGE_PERIODS.map((p) => (
              <button
                key={p.key}
                type="button"
                aria-pressed={period === p.key}
                onClick={() => setPeriod(p.key)}
                className={clsx(
                  'rounded-md px-3 py-1.5 text-sm font-medium',
                  period === p.key ? 'bg-brand-600 text-white' : 'text-slate-600 hover:bg-slate-100',
                )}
              >
                {p.label}
              </button>
            ))}
          </div>
        }
      />

      <TokenQuotaCard />

      <div className="mb-6 flex gap-2 rounded-lg border border-sky-200 bg-sky-50 px-3 py-2 text-sm text-sky-900">
        <Info className="mt-0.5 size-4 shrink-0" aria-hidden />
        <p>
          Chi phí là <strong>ước tính</strong> theo bảng giá bạn nhập bên dưới (tính trên token của câu trả lời, gồm cả bước
          viết lại câu hỏi). <strong>Chưa tính</strong>: tiêu đề hội thoại tự sinh bằng LLM, embedding khi nạp tài liệu và
          khi tìm kiếm, rerank. Hội thoại đã xoá không còn trong thống kê (nhưng vẫn tính vào hạn mức token). Hoá đơn thực tế xem ở trang của nhà cung cấp.
        </p>
      </div>

      <ErrorNote error={summary.error} />
      {summary.isPending ? (
        <Spinner />
      ) : summary.data ? (
        <>
          <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
            <Kpi label="Câu trả lời" value={formatNumber(summary.data.assistantMessages)} />
            <Kpi label="Token vào" value={formatNumber(summary.data.inputTokens)} />
            <Kpi label="Token ra" value={formatNumber(summary.data.outputTokens)} />
            <Kpi
              label="Chi phí ước tính"
              value={
                summary.data.costs.length === 0 ? (
                  '—'
                ) : (
                  <span className="flex flex-col">
                    {summary.data.costs.map((c) => (
                      <span key={c.currency}>{formatCost(c.amount, c.currency)}</span>
                    ))}
                  </span>
                )
              }
            />
          </div>
          {summary.data.unpricedModels.length > 0 && (
            <div className="mt-3 flex gap-2 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900">
              <AlertTriangle className="mt-0.5 size-4 shrink-0" aria-hidden />
              <p>
                Chưa có giá: <strong>{summary.data.unpricedModels.join(', ')}</strong> — token của các model này không được
                tính vào chi phí. <a href="#bang-gia">Nhập giá</a>
              </p>
            </div>
          )}
          {summary.data.assistantMessages === 0 ? (
            <div className="mt-6">
              <EmptyState icon={<BarChart3 className="size-8" />} title="Chưa có câu trả lời nào trong kỳ này">
                Số liệu xuất hiện khi thành viên trò chuyện với trợ lý.
              </EmptyState>
            </div>
          ) : (
            <>
              <DailySection range={range} currencies={summary.data.costs.map((c) => c.currency)} />
              <BreakdownSection range={range} />
            </>
          )}
        </>
      ) : null}

      <PriceSection unpricedModels={summary.data?.unpricedModels ?? []} />
    </div>
  )
}

function Kpi({ label, value }: { label: string; value: ReactNode }) {
  return (
    <Card className="p-4">
      <p className="text-xs font-medium text-slate-500">{label}</p>
      <div className="mt-1 text-xl font-semibold tabular-nums text-slate-900">{value}</div>
    </Card>
  )
}

function DailySection({ range, currencies }: { range: UsageRange; currencies: string[] }) {
  const [metric, setMetric] = useState<ChartMetric>('tokens')
  const [chosenCurrency, setChosenCurrency] = useState<string | null>(null)
  const [asTable, setAsTable] = useState(false)
  const daily = useQuery({
    queryKey: queryKeys.usageDaily(range.from, range.to, range.tz),
    queryFn: () => usageApi.daily(range),
  })
  const currency = chosenCurrency && currencies.includes(chosenCurrency) ? chosenCurrency : (currencies[0] ?? null)

  return (
    <Card className="mt-6 p-4">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <h2 className="text-sm font-semibold text-slate-700">Theo ngày</h2>
        <div className="flex flex-wrap items-center gap-2">
          <Select
            aria-label="Chỉ số"
            className="w-36"
            value={metric}
            onChange={(e) => setMetric(e.target.value as ChartMetric)}
          >
            <option value="tokens">Token</option>
            <option value="cost" disabled={currencies.length === 0}>
              Chi phí
            </option>
          </Select>
          {metric === 'cost' && currencies.length > 1 && (
            <Select
              aria-label="Đơn vị tiền"
              className="w-28"
              value={currency ?? ''}
              onChange={(e) => setChosenCurrency(e.target.value)}
            >
              {currencies.map((c) => (
                <option key={c}>{c}</option>
              ))}
            </Select>
          )}
          <Button variant="secondary" onClick={() => setAsTable((v) => !v)}>
            {asTable ? 'Xem biểu đồ' : 'Xem dạng bảng'}
          </Button>
        </div>
      </div>
      <ErrorNote error={daily.error} />
      {daily.isPending ? (
        <Spinner />
      ) : daily.data && asTable ? (
        <div className="max-h-96 overflow-y-auto">
          <table className="w-full text-sm">
            <caption className="sr-only">Usage theo ngày</caption>
            <thead className="sticky top-0 bg-white text-left text-xs text-slate-500">
              <tr>
                <th className="py-2 font-medium">Ngày</th>
                <th className="py-2 text-right font-medium">Câu trả lời</th>
                <th className="py-2 text-right font-medium">Token vào</th>
                <th className="py-2 text-right font-medium">Token ra</th>
                <th className="py-2 text-right font-medium">Chi phí</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100 tabular-nums">
              {daily.data.days.map((d) => (
                <tr key={d.date}>
                  <td className="py-1.5">{formatDate(d.date)}</td>
                  <td className="py-1.5 text-right">{formatNumber(d.assistantMessages)}</td>
                  <td className="py-1.5 text-right">{formatNumber(d.inputTokens)}</td>
                  <td className="py-1.5 text-right">{formatNumber(d.outputTokens)}</td>
                  <td className="py-1.5 text-right">{formatCosts(d.costs)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : daily.data ? (
        <DailyChart days={daily.data.days} metric={metric} currency={currency} />
      ) : null}
    </Card>
  )
}

function BreakdownSection({ range }: { range: UsageRange }) {
  const [by, setBy] = useState<UsageDimension>('model')
  const breakdown = useQuery({
    queryKey: queryKeys.usageBreakdown(by, range.from, range.to, range.tz),
    queryFn: () => usageApi.breakdown(range, by),
  })
  const column = DIMENSIONS.find((d) => d.key === by)?.column ?? 'Model'

  return (
    <Card className="mt-6 p-4">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <h2 className="text-sm font-semibold text-slate-700">Phân tích (20 mục dùng nhiều token nhất)</h2>
        <div role="group" aria-label="Phân tích theo" className="flex rounded-lg border border-slate-300 p-0.5">
          {DIMENSIONS.map((d) => (
            <button
              key={d.key}
              type="button"
              aria-pressed={by === d.key}
              onClick={() => setBy(d.key)}
              className={clsx(
                'rounded-md px-3 py-1 text-sm',
                by === d.key ? 'bg-slate-900 text-white' : 'text-slate-600 hover:bg-slate-100',
              )}
            >
              {d.label}
            </button>
          ))}
        </div>
      </div>
      <ErrorNote error={breakdown.error} />
      {breakdown.isPending ? (
        <Spinner />
      ) : breakdown.data?.items.length === 0 ? (
        <p className="p-4 text-sm text-slate-500">Không có dữ liệu.</p>
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="text-left text-xs text-slate-500">
              <tr>
                <th className="py-2 font-medium">{column}</th>
                <th className="py-2 text-right font-medium">Câu trả lời</th>
                <th className="py-2 text-right font-medium">Token vào</th>
                <th className="py-2 text-right font-medium">Token ra</th>
                <th className="py-2 text-right font-medium">Chi phí ước tính</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100 tabular-nums">
              {breakdown.data?.items.map((item) => (
                <tr key={item.key}>
                  <td className="max-w-72 py-2">
                    <p className="truncate font-medium text-slate-900" title={item.label}>
                      {item.label}
                    </p>
                    {item.detail && <p className="truncate text-xs text-slate-500">{item.detail}</p>}
                  </td>
                  <td className="py-2 text-right">{formatNumber(item.assistantMessages)}</td>
                  <td className="py-2 text-right">{formatNumber(item.inputTokens)}</td>
                  <td className="py-2 text-right">{formatNumber(item.outputTokens)}</td>
                  <td className="py-2 text-right">
                    <span>{formatCosts(item.costs)}</span>
                    {item.unpricedModels.length > 0 && (
                      <span className="ml-2" title={`Chưa có giá: ${item.unpricedModels.join(', ')}`}>
                        <Badge tone="yellow">{by === 'model' ? 'chưa có giá' : 'thiếu giá một phần'}</Badge>
                      </span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  )
}

const CURRENCIES = ['USD', 'VND', 'EUR']

function PriceSection({ unpricedModels }: { unpricedModels: string[] }) {
  const queryClient = useQueryClient()
  const catalog = useCatalog()
  const prices = useQuery({ queryKey: queryKeys.modelPrices, queryFn: usageApi.prices })
  const [model, setModel] = useState('')
  const [input, setInput] = useState('')
  const [output, setOutput] = useState('')
  const [currency, setCurrency] = useState('USD')
  const [errors, setErrors] = useState<Record<string, string>>({})

  const refresh = () => queryClient.invalidateQueries({ queryKey: ['usage'] })
  const save = useMutation({
    mutationFn: usageApi.putPrice,
    onSuccess: () => {
      setModel('')
      setInput('')
      setOutput('')
      void refresh()
    },
  })
  const remove = useMutation({ mutationFn: usageApi.deletePrice, onSuccess: refresh })

  const suggestions = priceSuggestions(
    unpricedModels,
    prices.data ?? [],
    (catalog.data ?? []).flatMap((p) => p.chatModels),
  )

  const edit = (p: ModelPrice) => {
    setModel(p.model)
    setInput(String(p.inputPerMtok))
    setOutput(String(p.outputPerMtok))
    setCurrency(p.currency)
    setErrors({})
  }

  const submit = (e: FormEvent) => {
    e.preventDefault()
    const next: Record<string, string> = {}
    const parsedIn = parsePrice(input)
    const parsedOut = parsePrice(output)
    if (!model.trim()) next.model = 'Nhập tên model'
    if ('error' in parsedIn) next.input = parsedIn.error
    if ('error' in parsedOut) next.output = parsedOut.error
    if (!/^[A-Z]{3}$/.test(currency.trim())) next.currency = '3 chữ in hoa (vd. USD)'
    setErrors(next)
    if (Object.keys(next).length > 0 || 'error' in parsedIn || 'error' in parsedOut) return
    save.mutate({ model: model.trim(), inputPerMtok: parsedIn.value, outputPerMtok: parsedOut.value, currency: currency.trim() })
  }

  return (
    <section id="bang-gia" className="mt-8 scroll-mt-6">
      <h2 className="mb-1 text-sm font-semibold text-slate-700">Bảng giá model</h2>
      <p className="mb-3 text-xs text-slate-500">
        Giá cho mỗi 1 triệu token, lấy từ trang giá của nhà cung cấp. Khớp theo đúng tên model trong câu trả lời (vd.
        <code className="mx-1">openai/gpt-4o-mini</code>trên OpenRouter khác <code className="mx-1">gpt-4o-mini</code>
        gọi trực tiếp). Đổi giá áp dụng cho cả số liệu cũ.
      </p>
      <Card className="p-4">
        <form onSubmit={submit} className="grid gap-3 sm:grid-cols-[2fr_1fr_1fr_7rem_auto] sm:items-start">
          <Field label="Model" error={errors.model}>
            {(id) => (
              <>
                <Input
                  id={id}
                  list="usage-model-suggestions"
                  value={model}
                  maxLength={200}
                  onChange={(e) => setModel(e.target.value)}
                  placeholder="vd. gpt-4o-mini"
                />
                <datalist id="usage-model-suggestions">
                  {suggestions.map((m) => (
                    <option key={m} value={m} />
                  ))}
                </datalist>
              </>
            )}
          </Field>
          <Field label="Giá vào / 1M token" error={errors.input}>
            {(id) => <Input id={id} inputMode="decimal" value={input} onChange={(e) => setInput(e.target.value)} placeholder="2.5" />}
          </Field>
          <Field label="Giá ra / 1M token" error={errors.output}>
            {(id) => <Input id={id} inputMode="decimal" value={output} onChange={(e) => setOutput(e.target.value)} placeholder="10" />}
          </Field>
          <Field label="Tiền tệ" error={errors.currency}>
            {(id) => (
              <>
                <Input
                  id={id}
                  list="usage-currencies"
                  value={currency}
                  maxLength={3}
                  onChange={(e) => setCurrency(e.target.value.toUpperCase())}
                />
                <datalist id="usage-currencies">
                  {CURRENCIES.map((c) => (
                    <option key={c} value={c} />
                  ))}
                </datalist>
              </>
            )}
          </Field>
          <Button type="submit" loading={save.isPending} className="sm:mt-6">
            <Save className="size-4" /> Lưu
          </Button>
        </form>
        {unpricedModels.length > 0 && (
          <div className="mt-3 flex flex-wrap items-center gap-2 text-xs text-slate-500">
            Model đang dùng chưa có giá:
            {unpricedModels.map((m) => (
              <button
                key={m}
                type="button"
                className="rounded-md bg-amber-50 px-2 py-0.5 font-medium text-amber-800 ring-1 ring-amber-600/20 hover:bg-amber-100"
                onClick={() => setModel(m)}
              >
                {m}
              </button>
            ))}
          </div>
        )}
        <ErrorNote error={save.error ?? remove.error ?? prices.error} />
      </Card>

      {prices.isPending ? (
        <Spinner />
      ) : prices.data && prices.data.length > 0 ? (
        <Card className="mt-3 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-2 font-medium">Model</th>
                <th className="px-4 py-2 text-right font-medium">Vào / 1M</th>
                <th className="px-4 py-2 text-right font-medium">Ra / 1M</th>
                <th className="px-4 py-2 font-medium">Cập nhật</th>
                <th className="px-4 py-2" />
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100 tabular-nums">
              {prices.data.map((p) => (
                <tr key={p.model}>
                  <td className="max-w-72 truncate px-4 py-2 font-medium" title={p.model}>
                    {p.model}
                  </td>
                  <td className="px-4 py-2 text-right">{formatCost(p.inputPerMtok, p.currency)}</td>
                  <td className="px-4 py-2 text-right">{formatCost(p.outputPerMtok, p.currency)}</td>
                  <td className="px-4 py-2 text-xs text-slate-500">{formatDateTime(p.updatedAt)}</td>
                  <td className="px-4 py-2 text-right whitespace-nowrap">
                    <Button variant="ghost" aria-label={`Sửa giá ${p.model}`} onClick={() => edit(p)}>
                      <Pencil className="size-4" />
                    </Button>
                    <Button
                      variant="ghost"
                      aria-label={`Xoá giá ${p.model}`}
                      onClick={() => {
                        if (confirmAction(`Xoá giá của ${p.model}? Token của model này sẽ không còn được tính chi phí.`)) {
                          remove.mutate(p.model)
                        }
                      }}
                    >
                      <Trash2 className="size-4" />
                    </Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      ) : (
        <p className="mt-3 text-sm text-slate-500">Chưa có giá nào — chi phí sẽ hiển thị "—" cho tới khi bạn nhập giá.</p>
      )}
    </section>
  )
}
