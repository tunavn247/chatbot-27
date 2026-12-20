import { describe, expect, it } from 'vitest'
import { describeReindex } from './reindex'

describe('describeReindex', () => {
  it('mentions skipped documents only when there are some', () => {
    expect(describeReindex({ queued: 3, skipped: 0 })).toBe('Đã đưa 3 tài liệu vào hàng đợi lập chỉ mục lại.')
    expect(describeReindex({ queued: 1, skipped: 2 })).toContain('Bỏ qua 2 tài liệu')
  })

  it('handles an empty knowledge base', () => {
    expect(describeReindex({ queued: 0, skipped: 0 })).toBe('Không có tài liệu nào để lập chỉ mục lại.')
  })
})
