import { describe, expect, it } from 'vitest'
import { formatBytes, parseHeaderLines } from './format'

describe('formatBytes', () => {
  it('formats human readable sizes', () => {
    expect(formatBytes(512)).toBe('512 B')
    expect(formatBytes(1536)).toBe('1.5 KB')
    expect(formatBytes(50 * 1024 * 1024)).toBe('50 MB')
  })
})

describe('parseHeaderLines', () => {
  it('parses Name: value lines and ignores blanks', () => {
    expect(parseHeaderLines('OpenAI-Organization: org-1\n\nX-Title:  Tuna ')).toEqual({
      'OpenAI-Organization': 'org-1',
      'X-Title': 'Tuna',
    })
  })

  it('rejects malformed lines', () => {
    expect(() => parseHeaderLines('no-colon')).toThrow(/không hợp lệ/)
  })
})
