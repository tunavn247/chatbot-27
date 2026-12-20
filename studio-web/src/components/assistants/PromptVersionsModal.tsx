import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ChevronDown, ChevronRight, FlaskConical, RotateCcw, ThumbsDown, ThumbsUp } from 'lucide-react'
import { useState } from 'react'
import { Badge, Button, ErrorNote, Input, Modal, Spinner } from '@/components/ui'
import { confirmAction } from '@/lib/confirm'
import { promptVersionApi } from '@/lib/api/endpoints'
import type { Assistant, PromptHistory, PromptVersion, PromptVersionStats } from '@/lib/api/types'
import { formatDateTime } from '@/lib/format'
import { failureRate, formatRate, MIN_RATED, promptPreview, sampleTooSmall, satisfaction, validPercent } from '@/lib/promptVersions'
import { queryKeys } from '@/lib/queries'

const EMPTY_STATS = { replies: 0, thumbsUp: 0, thumbsDown: 0, fallbacks: 0, failures: 0 }

/** CF-37: lịch sử system prompt, so sánh theo phiên bản và thử nghiệm A/B của một trợ lý. */
export function PromptVersionsModal({ assistant, onClose }: { assistant: Assistant; onClose: () => void }) {
  const qc = useQueryClient()
  const history = useQuery({
    queryKey: queryKeys.promptVersions(assistant.id),
    queryFn: () => promptVersionApi.history(assistant.id),
  })
  const stats = useQuery({
    queryKey: queryKeys.promptVersionStats(assistant.id),
    queryFn: () => promptVersionApi.stats(assistant.id),
  })
  const [expanded, setExpanded] = useState<string | null>(null)
  const [abTarget, setAbTarget] = useState<string | null>(null)
  const [percent, setPercent] = useState('20')

  const onChanged = (data: PromptHistory) => {
    qc.setQueryData(queryKeys.promptVersions(assistant.id), data)
    void qc.invalidateQueries({ queryKey: queryKeys.promptVersionStats(assistant.id) })
    // Khôi phục / chọn B đổi system prompt của trợ lý.
    void qc.invalidateQueries({ queryKey: queryKeys.assistants })
  }
  const restore = useMutation({
    mutationFn: (versionId: string) => promptVersionApi.restore(assistant.id, versionId),
    onSuccess: onChanged,
  })
  const start = useMutation({
    mutationFn: ({ versionId, value }: { versionId: string; value: number }) =>
      promptVersionApi.startExperiment(assistant.id, versionId, value),
    onSuccess: (data) => {
      onChanged(data)
      setAbTarget(null)
    },
  })
  const end = useMutation({
    mutationFn: (adopt: boolean) => promptVersionApi.endExperiment(assistant.id, adopt),
    onSuccess: onChanged,
  })
  const mutationError = restore.error ?? start.error ?? end.error

  const statsById = new Map((stats.data ?? []).map((s) => [s.versionId, s]))
  const statsOf = (id: string) => statsById.get(id) ?? EMPTY_STATS

  return (
    <Modal open title={`Phiên bản prompt · ${assistant.name}`} onClose={onClose} wide>
      <div className="space-y-4 p-5">
        <p className="text-sm text-slate-600">
          Mỗi lần đổi system prompt tạo một phiên bản mới. Thống kê tính trên câu trả lời thật và đánh giá 👍/👎 của
          người dùng. Thử nghiệm A/B chia <em>hội thoại mới</em> giữa phiên bản đang dùng (A) và một phiên bản khác (B);
          mỗi hội thoại giữ nguyên phiên bản của nó.
        </p>
        {(history.isPending || stats.isPending) && <Spinner />}
        <ErrorNote error={history.error ?? stats.error ?? mutationError} />
        {history.data && (
          <>
            {history.data.experiment && (
              <ExperimentPanel
                history={history.data}
                statsOf={statsOf}
                busy={end.isPending || start.isPending}
                onEnd={(adopt) => end.mutate(adopt)}
                onChangePercent={(value) =>
                  start.mutate({ versionId: history.data.experiment!.versionId, value })
                }
              />
            )}
            <ul className="divide-y divide-slate-100 rounded-lg border border-slate-200">
              {history.data.versions.map((v) => (
                <VersionRow
                  key={v.id}
                  version={v}
                  stats={statsOf(v.id)}
                  experimentRunning={history.data.experiment !== null}
                  isB={history.data.experiment?.versionId === v.id}
                  experimentPercent={history.data.experiment?.percent}
                  expanded={expanded === v.id}
                  onToggle={() => setExpanded(expanded === v.id ? null : v.id)}
                  restoring={restore.isPending && restore.variables === v.id}
                  onRestore={() =>
                    confirmAction(`Dùng lại phiên bản ${v.version}? System prompt của trợ lý sẽ đổi ngay.`) &&
                    restore.mutate(v.id)
                  }
                  abOpen={abTarget === v.id}
                  onAb={() => setAbTarget(abTarget === v.id ? null : v.id)}
                  percent={percent}
                  onPercent={setPercent}
                  starting={start.isPending}
                  onStart={(value) => start.mutate({ versionId: v.id, value })}
                />
              ))}
            </ul>
          </>
        )}
      </div>
    </Modal>
  )
}

type StatsLike = Pick<PromptVersionStats, 'replies' | 'thumbsUp' | 'thumbsDown' | 'fallbacks' | 'failures'>

function ExperimentPanel({
  history,
  statsOf,
  busy,
  onEnd,
  onChangePercent,
}: {
  history: PromptHistory
  statsOf: (id: string) => StatsLike
  busy: boolean
  onEnd: (adopt: boolean) => void
  onChangePercent: (value: number) => void
}) {
  const experiment = history.experiment!
  const current = history.versions.find((v) => v.current)
  const a = current ? statsOf(current.id) : EMPTY_STATS
  const b = statsOf(experiment.versionId)
  const [draft, setDraft] = useState(String(experiment.percent))
  const draftValue = validPercent(draft)

  return (
    <section className="space-y-3 rounded-lg border border-amber-300 bg-amber-50 p-4" aria-label="Thử nghiệm A/B">
      <div className="flex items-center gap-2 font-medium text-amber-900">
        <FlaskConical className="size-4" /> Đang thử nghiệm A/B
      </div>
      <table className="w-full text-sm">
        <thead className="text-left text-xs text-slate-500">
          <tr>
            <th className="py-1 font-medium">Nhánh</th>
            <th className="py-1 font-medium">Hội thoại mới</th>
            <th className="py-1 font-medium">Câu trả lời</th>
            <th className="py-1 font-medium">Hài lòng</th>
            <th className="py-1 font-medium">Fallback / lỗi</th>
          </tr>
        </thead>
        <tbody>
          <ArmRow label={`A · v${current?.version ?? '?'} (đang dùng)`} share={100 - experiment.percent} stats={a} />
          <ArmRow label={`B · v${experiment.version}`} share={experiment.percent} stats={b} />
        </tbody>
      </table>
      {sampleTooSmall(a, b) && (
        <p className="text-xs text-amber-800">
          Mỗi nhánh nên có ít nhất {MIN_RATED} đánh giá trước khi kết luận — chênh lệch hiện tại có thể chỉ là ngẫu nhiên.
        </p>
      )}
      <div className="flex flex-wrap items-center gap-2">
        <Button
          loading={busy}
          onClick={() =>
            confirmAction(`Kết thúc thử nghiệm và dùng phiên bản ${experiment.version} cho mọi hội thoại?`) && onEnd(true)
          }
        >
          Chọn B (v{experiment.version})
        </Button>
        <Button
          variant="secondary"
          disabled={busy}
          onClick={() => confirmAction('Kết thúc thử nghiệm và giữ phiên bản đang dùng (A)?') && onEnd(false)}
        >
          Giữ A
        </Button>
        <span className="ml-auto flex items-center gap-2 text-sm text-slate-600">
          <label htmlFor="ab-percent-current">B nhận</label>
          <Input
            id="ab-percent-current"
            className="w-16"
            inputMode="numeric"
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
          />
          %
          <Button
            variant="secondary"
            disabled={busy || draftValue === null || draftValue === experiment.percent}
            onClick={() => draftValue !== null && onChangePercent(draftValue)}
          >
            Đổi tỉ lệ
          </Button>
        </span>
      </div>
    </section>
  )
}

function ArmRow({ label, share, stats }: { label: string; share: number; stats: StatsLike }) {
  return (
    <tr className="border-t border-amber-200">
      <td className="py-1.5 font-medium">{label}</td>
      <td className="py-1.5">{share}%</td>
      <td className="py-1.5">{stats.replies}</td>
      <td className="py-1.5">
        {formatRate(satisfaction(stats))}{' '}
        <span className="text-xs text-slate-500">
          ({stats.thumbsUp}👍 {stats.thumbsDown}👎)
        </span>
      </td>
      <td className="py-1.5">{formatRate(failureRate(stats))}</td>
    </tr>
  )
}

function VersionRow({
  version: v,
  stats,
  experimentRunning,
  isB,
  experimentPercent,
  expanded,
  onToggle,
  restoring,
  onRestore,
  abOpen,
  onAb,
  percent,
  onPercent,
  starting,
  onStart,
}: {
  version: PromptVersion
  stats: StatsLike
  experimentRunning: boolean
  isB: boolean
  experimentPercent?: number
  expanded: boolean
  onToggle: () => void
  restoring: boolean
  onRestore: () => void
  abOpen: boolean
  onAb: () => void
  percent: string
  onPercent: (value: string) => void
  starting: boolean
  onStart: (value: number) => void
}) {
  const percentValue = validPercent(percent)
  const percentId = `ab-percent-${v.id}`
  return (
    <li className="space-y-2 p-3">
      <div className="flex flex-wrap items-center gap-2">
        <button
          type="button"
          className="flex min-w-0 flex-1 items-center gap-2 text-left"
          aria-expanded={expanded}
          onClick={onToggle}
        >
          {expanded ? <ChevronDown className="size-4 shrink-0" /> : <ChevronRight className="size-4 shrink-0" />}
          <span className="font-semibold">v{v.version}</span>
          {v.current && <Badge tone="green">Đang dùng</Badge>}
          {isB && <Badge tone="yellow">B · {experimentPercent}%</Badge>}
          <span className="truncate text-sm text-slate-600">{promptPreview(v.systemPrompt)}</span>
        </button>
        {!v.current && !isB && (
          <div className="flex gap-1">
            <Button
              variant="ghost"
              disabled={experimentRunning}
              loading={restoring}
              title={experimentRunning ? 'Kết thúc thử nghiệm A/B trước' : undefined}
              onClick={onRestore}
            >
              <RotateCcw className="size-4" /> Dùng lại
            </Button>
            <Button
              variant="ghost"
              disabled={experimentRunning}
              title={experimentRunning ? 'Đang có thử nghiệm A/B' : 'So sánh phiên bản này (B) với phiên bản đang dùng (A)'}
              onClick={onAb}
            >
              <FlaskConical className="size-4" /> Thử A/B
            </Button>
          </div>
        )}
      </div>
      <div className="flex flex-wrap gap-x-4 gap-y-1 pl-6 text-xs text-slate-500">
        <span>{formatDateTime(v.createdAt)}</span>
        <span>{stats.replies} câu trả lời</span>
        <span className="inline-flex items-center gap-1">
          <ThumbsUp className="size-3" /> {stats.thumbsUp}
          <ThumbsDown className="ml-1 size-3" /> {stats.thumbsDown}
          <span className="ml-1">hài lòng {formatRate(satisfaction(stats))}</span>
        </span>
        <span>fallback / lỗi {formatRate(failureRate(stats))}</span>
      </div>
      {expanded && (
        <pre className="ml-6 max-h-64 overflow-auto whitespace-pre-wrap rounded-md bg-slate-50 p-3 text-sm text-slate-800">
          {v.systemPrompt || '(trống)'}
        </pre>
      )}
      {abOpen && !experimentRunning && (
        <form
          className="ml-6 flex flex-wrap items-center gap-2 rounded-md bg-slate-50 p-3 text-sm"
          onSubmit={(e) => {
            e.preventDefault()
            if (percentValue !== null) onStart(percentValue)
          }}
        >
          <label htmlFor={percentId}>Phiên bản {v.version} (B) nhận</label>
          <Input
            id={percentId}
            className="w-16"
            inputMode="numeric"
            value={percent}
            onChange={(e) => onPercent(e.target.value)}
          />
          <span>% hội thoại mới, còn lại dùng phiên bản đang dùng (A).</span>
          <Button type="submit" disabled={percentValue === null} loading={starting}>
            Bắt đầu
          </Button>
        </form>
      )}
    </li>
  )
}
