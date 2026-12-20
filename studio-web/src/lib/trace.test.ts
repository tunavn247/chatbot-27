import { describe, expect, it } from 'vitest'
import { stepDetails, stepLabel, totalMs } from './trace'

describe('trace helpers', () => {
  it('labels known steps and keeps unknown names', () => {
    expect(stepLabel('retrieve')).toBe('Truy xuất tài liệu')
    expect(stepLabel('future')).toBe('future')
  })

  it('formats details, hides structural keys and empty values', () => {
    const details = stepDetails({
      name: 'retrieve',
      ms: 40,
      topCandidates: [],
      topDense: 0.71234,
      reranked: false,
      fallbackReason: null,
      sources: 3,
      newField: 'x',
    })
    expect(details).toEqual([
      { label: 'Điểm dense cao nhất', value: '0.712' },
      { label: 'Có rerank', value: 'không' },
      { label: 'Nguồn dùng', value: '3' },
      { label: 'newField', value: 'x' },
    ])
  })

  it('sums step durations except the cumulative error step', () => {
    expect(
      totalMs([
        { name: 'rewrite', ms: 10 },
        { name: 'retrieve', ms: 30 },
        { name: 'error', ms: 45 },
      ]),
    ).toBe(40)
  })
})
