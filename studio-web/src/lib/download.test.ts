import { describe, expect, it } from 'vitest'
import { filenameFromContentDisposition } from './download'

describe('filenameFromContentDisposition', () => {
  it('prefers the RFC 5987 UTF-8 filename', () => {
    const header =
      "attachment; filename=\"nghi-phep-2026-12-06.md\"; filename*=UTF-8''Ngh%E1%BB%89%20ph%C3%A9p-2026-12-06.md"
    expect(filenameFromContentDisposition(header, 'x.md')).toBe('Nghỉ phép-2026-12-06.md')
  })

  it('falls back to the quoted or bare filename', () => {
    expect(filenameFromContentDisposition('attachment; filename="plain-title.json"', 'x')).toBe('plain-title.json')
    expect(filenameFromContentDisposition('attachment; filename="a \\"b\\".md"', 'x')).toBe('a "b".md')
    expect(filenameFromContentDisposition('attachment; filename=bare.md', 'x')).toBe('bare.md')
  })

  it('uses the plain filename when the extended value is malformed', () => {
    const header = "attachment; filename=\"ok.md\"; filename*=UTF-8''%E1%ZZ.md"
    expect(filenameFromContentDisposition(header, 'x')).toBe('ok.md')
  })

  it('strips path separators', () => {
    expect(filenameFromContentDisposition("attachment; filename*=utf-8''..%2F..%2Fetc.md", 'x')).toBe('..-..-etc.md')
  })

  it('returns the fallback when nothing usable is present', () => {
    expect(filenameFromContentDisposition(null, 'hoi-thoai.md')).toBe('hoi-thoai.md')
    expect(filenameFromContentDisposition('attachment', 'hoi-thoai.md')).toBe('hoi-thoai.md')
    expect(filenameFromContentDisposition('attachment; filename=""', 'hoi-thoai.md')).toBe('hoi-thoai.md')
  })
})
