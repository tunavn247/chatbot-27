import { describe, expect, it } from 'vitest'
import { failureRate, formatRate, promptPreview, sampleTooSmall, satisfaction, validPercent } from './promptVersions'

describe('promptVersions', () => {
  it('computes satisfaction only when there are ratings', () => {
    expect(satisfaction({ thumbsUp: 0, thumbsDown: 0 })).toBeNull()
    expect(satisfaction({ thumbsUp: 3, thumbsDown: 1 })).toBe(0.75)
    expect(formatRate(0.756)).toBe('76%')
    expect(formatRate(null)).toBe('—')
  })

  it('counts fallbacks and failures against replies', () => {
    expect(failureRate({ replies: 0, fallbacks: 0, failures: 0 })).toBeNull()
    expect(failureRate({ replies: 10, fallbacks: 2, failures: 1 })).toBeCloseTo(0.3)
  })

  it('previews a prompt on one line', () => {
    expect(promptPreview('  Bạn là\n\ntrợ lý  ')).toBe('Bạn là trợ lý')
    expect(promptPreview('')).toBe('(trống)')
    expect(promptPreview('a'.repeat(20), 10)).toBe(`${'a'.repeat(9)}…`)
  })

  it('flags small samples on either side', () => {
    expect(sampleTooSmall({ thumbsUp: 40, thumbsDown: 0 }, { thumbsUp: 5, thumbsDown: 5 })).toBe(true)
    expect(sampleTooSmall({ thumbsUp: 20, thumbsDown: 10 }, { thumbsUp: 15, thumbsDown: 15 })).toBe(false)
  })

  it('accepts only whole percentages between 1 and 99', () => {
    expect(validPercent('20')).toBe(20)
    expect(validPercent(' 1 ')).toBe(1)
    for (const bad of ['0', '100', '12.5', '', 'abc', '-3']) expect(validPercent(bad)).toBeNull()
  })
})
