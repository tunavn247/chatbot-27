import { useState, type KeyboardEvent } from 'react'
import type { DailyUsage } from '@/lib/api/types'
import {
  axisTicks,
  costIn,
  formatCompact,
  formatCost,
  formatDate,
  formatNumber,
  formatShortDate,
  labelIndexes,
} from '@/lib/usage'

export type ChartMetric = 'tokens' | 'cost'

// Hai màu phân loại đầu của bảng màu đã kiểm tra mù màu (skill dataviz): xanh = token vào, cam = token ra.
const SERIES = {
  input: { label: 'Token vào', color: '#257de0' },
  output: { label: 'Token ra', color: '#f47230' },
} as const

const W = 720
const H = 220
const PAD = { top: 12, right: 8, bottom: 24, left: 56 }
const PLOT_W = W - PAD.left - PAD.right
const PLOT_H = H - PAD.top - PAD.bottom
const GAP = 2 // khe trắng giữa hai đoạn của cột chồng

/** Cột bo 4px ở đầu dữ liệu, đáy vuông bám trục. */
function barPath(x: number, y: number, w: number, h: number): string {
  const r = Math.min(4, w / 2, h)
  return `M${x},${y + h}V${y + r}Q${x},${y} ${x + r},${y}H${x + w - r}Q${x + w},${y} ${x + w},${y + r}V${y + h}Z`
}

interface Segment {
  key: string
  value: number
  color: string
}

function segments(day: DailyUsage, metric: ChartMetric, currency: string | null): Segment[] {
  if (metric === 'cost') {
    return [{ key: 'cost', value: currency ? costIn(day.costs, currency) : 0, color: SERIES.input.color }]
  }
  return [
    { key: 'input', value: day.inputTokens, color: SERIES.input.color },
    { key: 'output', value: day.outputTokens, color: SERIES.output.color },
  ]
}

/**
 * CF-15: biểu đồ cột theo ngày (SVG tự vẽ — không thêm thư viện). Một trục: "Token" (cột chồng vào/ra) hoặc
 * "Chi phí" (một đơn vị tiền). Rê chuột hoặc dùng phím ←/→ khi biểu đồ được focus để xem số liệu từng ngày; bảng dữ
 * liệu đầy đủ ở chế độ "Xem dạng bảng".
 */
export function DailyChart({
  days,
  metric,
  currency,
}: {
  days: DailyUsage[]
  metric: ChartMetric
  currency: string | null
}) {
  const [active, setActive] = useState<number | null>(null)
  const totals = days.map((d) => segments(d, metric, currency).reduce((sum, s) => sum + s.value, 0))
  const ticks = axisTicks(Math.max(0, ...totals))
  const top = ticks[ticks.length - 1] ?? 1
  const slot = PLOT_W / Math.max(1, days.length)
  const barW = Math.max(1, Math.min(28, slot * 0.7))
  const formatValue = (v: number) => (metric === 'cost' && currency ? formatCost(v, currency) : formatNumber(v))
  const formatAxis = (v: number) => (metric === 'cost' ? formatCost(v, currency ?? 'USD') : formatCompact(v))

  const onKeyDown = (e: KeyboardEvent) => {
    if (days.length === 0) return
    if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
      e.preventDefault()
      const delta = e.key === 'ArrowRight' ? 1 : -1
      setActive((i) => Math.min(days.length - 1, Math.max(0, (i ?? (delta > 0 ? -1 : days.length)) + delta)))
    }
  }

  const activeDay = active === null ? null : days[active]
  const label =
    metric === 'tokens'
      ? `Biểu đồ token vào và token ra theo ngày, ${days.length} ngày, cao nhất ${formatNumber(Math.max(0, ...totals))} token`
      : `Biểu đồ chi phí ${currency ?? ''} theo ngày, ${days.length} ngày`

  return (
    <div>
      {metric === 'tokens' && (
        <ul className="mb-2 flex gap-4 text-xs text-slate-600" aria-hidden>
          {Object.values(SERIES).map((s) => (
            <li key={s.label} className="flex items-center gap-1.5">
              <span className="size-2.5 rounded-sm" style={{ background: s.color }} />
              {s.label}
            </li>
          ))}
        </ul>
      )}
      <div className="relative">
        <svg
          viewBox={`0 0 ${W} ${H}`}
          className="h-auto w-full rounded-lg focus-visible:outline-2 focus-visible:outline-brand-600"
          role="img"
          aria-label={label}
          tabIndex={0}
          onKeyDown={onKeyDown}
          onFocus={() => setActive((i) => i ?? days.length - 1)}
          onBlur={() => setActive(null)}
          onMouseLeave={() => setActive(null)}
        >
          {ticks.map((t) => {
            const y = PAD.top + PLOT_H - (t / top) * PLOT_H
            return (
              <g key={t}>
                <line x1={PAD.left} x2={W - PAD.right} y1={y} y2={y} stroke="#e2e8f0" strokeWidth={1} />
                <text x={PAD.left - 6} y={y} dy="0.32em" textAnchor="end" className="fill-slate-500 text-[10px]">
                  {formatAxis(t)}
                </text>
              </g>
            )
          })}
          {active !== null && (
            <rect x={PAD.left + active * slot} y={PAD.top} width={slot} height={PLOT_H} fill="#f1f5f9" />
          )}
          {days.map((day, i) => {
            const x = PAD.left + i * slot + (slot - barW) / 2
            let base = PAD.top + PLOT_H
            const parts = segments(day, metric, currency).filter((s) => s.value > 0)
            return (
              <g key={day.date}>
                {parts.map((s, j) => {
                  const h = (s.value / top) * PLOT_H
                  const gap = j > 0 ? Math.min(GAP, h / 2) : 0
                  const y = base - h
                  const isTop = j === parts.length - 1
                  base = y
                  return isTop ? (
                    <path key={s.key} d={barPath(x, y + gap, barW, h - gap)} fill={s.color} />
                  ) : (
                    <rect key={s.key} x={x} y={y + gap} width={barW} height={h - gap} fill={s.color} />
                  )
                })}
              </g>
            )
          })}
          <line
            x1={PAD.left}
            x2={W - PAD.right}
            y1={PAD.top + PLOT_H}
            y2={PAD.top + PLOT_H}
            stroke="#94a3b8"
            strokeWidth={1}
          />
          {labelIndexes(days.length).map((i) => {
            const day = days[i]
            return day ? (
              <text
                key={day.date}
                x={PAD.left + i * slot + slot / 2}
                y={H - 6}
                textAnchor="middle"
                className="fill-slate-500 text-[10px]"
              >
                {formatShortDate(day.date)}
              </text>
            ) : null
          })}
          {/* Vùng rê chuột rộng hơn cột (cả chiều cao biểu đồ). */}
          {days.map((day, i) => (
            <rect
              key={day.date}
              x={PAD.left + i * slot}
              y={PAD.top}
              width={slot}
              height={PLOT_H}
              fill="transparent"
              onMouseEnter={() => setActive(i)}
            />
          ))}
        </svg>
        {activeDay && active !== null && (
          <div
            className="pointer-events-none absolute top-0 z-10 w-48 -translate-x-1/2 rounded-lg border border-slate-200 bg-white p-2 text-xs shadow-md"
            style={{
              left: `${Math.min(85, Math.max(15, ((PAD.left + (active + 0.5) * slot) / W) * 100))}%`,
            }}
            aria-live="polite"
          >
            <p className="font-medium text-slate-900">{formatDate(activeDay.date)}</p>
            <p className="text-slate-600">{formatNumber(activeDay.assistantMessages)} câu trả lời</p>
            {metric === 'tokens' ? (
              <>
                <TooltipRow color={SERIES.input.color} label={SERIES.input.label} value={formatValue(activeDay.inputTokens)} />
                <TooltipRow
                  color={SERIES.output.color}
                  label={SERIES.output.label}
                  value={formatValue(activeDay.outputTokens)}
                />
              </>
            ) : (
              <TooltipRow
                color={SERIES.input.color}
                label="Chi phí"
                value={currency ? formatValue(costIn(activeDay.costs, currency)) : '—'}
              />
            )}
          </div>
        )}
      </div>
    </div>
  )
}

function TooltipRow({ color, label, value }: { color: string; label: string; value: string }) {
  return (
    <p className="flex items-center justify-between gap-2 text-slate-700">
      <span className="flex items-center gap-1.5">
        <span className="size-2 rounded-sm" style={{ background: color }} />
        {label}
      </span>
      <span className="font-medium tabular-nums">{value}</span>
    </p>
  )
}
