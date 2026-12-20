import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { ScrollText } from 'lucide-react'
import { useState } from 'react'
import { Badge, Button, Card, EmptyState, ErrorNote, PageHeader, Select, Spinner } from '@/components/ui'
import { auditApi, teamApi } from '@/lib/api/endpoints'
import type { AuditEvent } from '@/lib/api/types'
import { AUDIT_CATEGORIES, actionLabel, actionTone, describeDetails } from '@/lib/audit'
import { formatDateTime } from '@/lib/format'
import { queryKeys } from '@/lib/queries'

const PAGE_SIZE = 50

/** CF-45: nhật ký thao tác quản trị của workspace (OWNER/ADMIN), mới nhất trước. */
export function AuditPage() {
  const [category, setCategory] = useState('')
  const [actorId, setActorId] = useState('')
  const members = useQuery({ queryKey: queryKeys.members, queryFn: teamApi.members })
  const events = useInfiniteQuery({
    queryKey: queryKeys.auditEvents(category, actorId),
    queryFn: ({ pageParam }) =>
      auditApi.list({ category, actorId, before: pageParam ?? undefined, limit: PAGE_SIZE }),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor,
  })
  const items = events.data?.pages.flatMap((p) => p.items) ?? []
  const filtering = category !== '' || actorId !== ''

  return (
    <div className="mx-auto max-w-6xl p-6">
      <PageHeader
        title="Nhật ký hoạt động"
        description="Ai đã thay đổi gì trong workspace: nhà cung cấp, kho tài liệu, trợ lý, thành viên, bảng giá, đăng nhập. Không ghi API key, nội dung tài liệu hay hội thoại."
      />

      <div className="mb-4 flex flex-wrap gap-3">
        <div className="w-56">
          <Select aria-label="Lọc theo loại" value={category} onChange={(e) => setCategory(e.target.value)}>
            <option value="">Mọi loại</option>
            {AUDIT_CATEGORIES.map((c) => (
              <option key={c.key} value={c.key}>
                {c.label}
              </option>
            ))}
          </Select>
        </div>
        <div className="w-64">
          <Select aria-label="Lọc theo người thao tác" value={actorId} onChange={(e) => setActorId(e.target.value)}>
            <option value="">Mọi người</option>
            {(members.data ?? []).map((m) => (
              <option key={m.userId} value={m.userId}>
                {m.displayName} ({m.email})
              </option>
            ))}
          </Select>
        </div>
      </div>

      <ErrorNote error={events.error} />
      {events.isPending ? (
        <Spinner />
      ) : items.length === 0 ? (
        <EmptyState
          icon={<ScrollText className="size-8" />}
          title={filtering ? 'Không có hoạt động nào khớp bộ lọc' : 'Chưa có hoạt động nào'}
        >
          {filtering ? 'Thử bỏ bớt bộ lọc.' : 'Thao tác quản trị sẽ được ghi lại ở đây.'}
        </EmptyState>
      ) : (
        <>
          <Card className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="border-b border-slate-200 text-left text-xs text-slate-500">
                <tr>
                  <th className="px-4 py-2 font-medium">Thời gian</th>
                  <th className="px-4 py-2 font-medium">Người thao tác</th>
                  <th className="px-4 py-2 font-medium">Hành động</th>
                  <th className="px-4 py-2 font-medium">Đối tượng</th>
                  <th className="px-4 py-2 font-medium">Chi tiết</th>
                  <th className="px-4 py-2 font-medium">IP</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {items.map((event) => (
                  <AuditRow key={event.id} event={event} />
                ))}
              </tbody>
            </table>
          </Card>
          {events.hasNextPage && (
            <div className="mt-4 flex justify-center">
              <Button variant="secondary" loading={events.isFetchingNextPage} onClick={() => void events.fetchNextPage()}>
                Tải thêm
              </Button>
            </div>
          )}
        </>
      )}
    </div>
  )
}

function AuditRow({ event }: { event: AuditEvent }) {
  const details = describeDetails(event)
  return (
    <tr className="align-top">
      <td className="whitespace-nowrap px-4 py-2 tabular-nums text-slate-600">{formatDateTime(event.createdAt)}</td>
      <td className="max-w-56 px-4 py-2 break-words text-slate-700">{event.actor?.email ?? <span className="text-slate-400">Hệ thống</span>}</td>
      <td className="whitespace-nowrap px-4 py-2">
        <Badge tone={actionTone(event.action)}>{actionLabel(event.action)}</Badge>
      </td>
      <td className="max-w-56 px-4 py-2 break-words text-slate-700">{event.targetLabel ?? '—'}</td>
      <td className="max-w-80 min-w-48 px-4 py-2 break-words text-slate-600">{details || '—'}</td>
      <td className="whitespace-nowrap px-4 py-2 font-mono text-xs text-slate-500">{event.ip ?? '—'}</td>
    </tr>
  )
}
