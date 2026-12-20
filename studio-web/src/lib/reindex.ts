import type { ReindexResult } from '@/lib/api/types'

export function describeReindex({ queued, skipped }: ReindexResult): string {
  if (queued === 0 && skipped === 0) return 'Không có tài liệu nào để lập chỉ mục lại.'
  const base = `Đã đưa ${queued} tài liệu vào hàng đợi lập chỉ mục lại.`
  return skipped > 0 ? `${base} Bỏ qua ${skipped} tài liệu đang chờ/đang xử lý.` : base
}
