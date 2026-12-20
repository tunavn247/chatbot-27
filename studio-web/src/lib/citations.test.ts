import { describe, expect, it } from 'vitest'
import { citationIndex, linkCitations } from './citations'

describe('linkCitations', () => {
  it('turns markers into cite links', () => {
    expect(linkCitations('Tối đa 60 ngày [1].')).toBe('Tối đa 60 ngày [[1]](#cite-1).')
  })

  it('expands grouped markers', () => {
    expect(linkCitations('Xem [1, 3]')).toBe('Xem [[1]](#cite-1)[[3]](#cite-3)')
  })

  it('leaves code and existing links untouched', () => {
    const md = 'Mảng `a[1]` và\n```\nx[2]\n```\n[tài liệu](https://x.y) [2]'
    expect(linkCitations(md)).toBe('Mảng `a[1]` và\n```\nx[2]\n```\n[tài liệu](https://x.y) [[2]](#cite-2)')
  })

  it('ignores numbers that are not valid sources', () => {
    expect(linkCitations('Năm [2024] và [1]', new Set([1]))).toBe('Năm [2024] và [[1]](#cite-1)')
  })
})

describe('citationIndex', () => {
  it('parses only cite hrefs', () => {
    expect(citationIndex('#cite-4')).toBe(4)
    expect(citationIndex('https://example.com')).toBeNull()
    expect(citationIndex(undefined)).toBeNull()
  })
})
