import { describe, expect, it } from 'vitest'
import {
  cleanLabel,
  describeEffectiveRange,
  describeFilter,
  effectiveness,
  filterDocuments,
  listFacets,
  localToday,
  mergeFacets,
  parseTags,
  toMetadataInput,
  uniqueDocTypes,
} from './metadata'

describe('cleanLabel / parseTags', () => {
  it('normalises like the platform (NFC, control chars, whitespace)', () => {
    // "Quy chế" viết dạng tổ hợp (e + dấu) → NFC.
    expect(cleanLabel('  Quy  che\u0302\u0301\t\n')).toBe('Quy chế')
    expect(cleanLabel('a\u0000b')).toBe('a b')
    expect(cleanLabel('   ')).toBe('')
  })

  it('splits on commas, lowercases, drops blanks and duplicates in order', () => {
    expect(parseTags('Nhân sự, nhân sự ,, Lương , ')).toEqual(['nhân sự', 'lương'])
    expect(parseTags('')).toEqual([])
  })

  it('dedupes document types case-insensitively, keeping the first spelling', () => {
    expect(uniqueDocTypes(['Quy chế', 'quy chế', ' Biểu mẫu ', ''])).toEqual(['Quy chế', 'Biểu mẫu'])
  })
})

describe('toMetadataInput', () => {
  const form = { docType: ' Quy chế ', tags: 'A, b', effectiveFrom: '2026-01-01', effectiveTo: '' }

  it('builds the PUT body with nulls for empty fields', () => {
    expect(toMetadataInput(form)).toEqual({
      input: { docType: 'Quy chế', tags: ['a', 'b'], effectiveFrom: '2026-01-01', effectiveTo: null },
    })
    expect(toMetadataInput({ docType: '', tags: '', effectiveFrom: '', effectiveTo: '' })).toEqual({
      input: { docType: null, tags: [], effectiveFrom: null, effectiveTo: null },
    })
  })

  it('rejects what the server would reject', () => {
    expect(toMetadataInput({ ...form, effectiveTo: '2025-12-31' })).toHaveProperty('error')
    expect(toMetadataInput({ ...form, docType: 'x'.repeat(51) })).toHaveProperty('error')
    expect(toMetadataInput({ ...form, tags: 'y'.repeat(51) })).toHaveProperty('error')
    expect(toMetadataInput({ ...form, tags: Array.from({ length: 21 }, (_, i) => `t${i}`).join(',') })).toHaveProperty('error')
    expect(toMetadataInput({ ...form, effectiveTo: '2026-01-01' })).toHaveProperty('input')
  })
})

describe('effectiveness', () => {
  const today = '2026-06-15'
  it('treats both bounds as inclusive and missing dates as open', () => {
    expect(effectiveness({ effectiveFrom: null, effectiveTo: null }, today)).toBe('always')
    expect(effectiveness({ effectiveFrom: '2026-06-15', effectiveTo: '2026-06-15' }, today)).toBe('active')
    expect(effectiveness({ effectiveFrom: '2026-06-16', effectiveTo: null }, today)).toBe('upcoming')
    expect(effectiveness({ effectiveFrom: null, effectiveTo: '2026-06-14' }, today)).toBe('expired')
  })

  it('formats local today and ranges', () => {
    expect(localToday(new Date(2026, 0, 5))).toBe('2026-01-05')
    expect(describeEffectiveRange({ effectiveFrom: '2026-01-01', effectiveTo: '2026-12-31' })).toBe('01/01/2026 – 31/12/2026')
    expect(describeEffectiveRange({ effectiveFrom: null, effectiveTo: '2026-12-31' })).toBe('đến 31/12/2026')
    expect(describeEffectiveRange({ effectiveFrom: null, effectiveTo: null })).toBeNull()
  })
})

describe('document list filter', () => {
  const docs = [
    { id: 1, tags: ['nhân sự'], docType: 'Quy chế' },
    { id: 2, tags: ['lương', 'nhân sự'], docType: 'Biểu mẫu' },
    { id: 3, tags: [], docType: null },
  ]

  it('filters by tag and by document type (case-insensitive)', () => {
    expect(filterDocuments(docs, { tag: '', docType: '' }).map((d) => d.id)).toEqual([1, 2, 3])
    expect(filterDocuments(docs, { tag: 'Nhân sự', docType: '' }).map((d) => d.id)).toEqual([1, 2])
    expect(filterDocuments(docs, { tag: 'nhân sự', docType: 'quy CHẾ' }).map((d) => d.id)).toEqual([1])
  })

  it('collects facets from the listed documents', () => {
    expect(listFacets(docs)).toEqual({ tags: ['lương', 'nhân sự'], docTypes: ['Biểu mẫu', 'Quy chế'] })
  })
})

describe('assistant filter helpers', () => {
  it('describes only active filters', () => {
    expect(describeFilter({ tags: [], docTypes: [], effectiveOnly: false })).toBeNull()
    expect(describeFilter(null)).toBeNull()
    expect(describeFilter({ tags: ['lương'], docTypes: ['Quy chế'], effectiveOnly: true })).toBe(
      'loại: Quy chế · tag: lương · còn hiệu lực',
    )
  })

  it('merges facets of several knowledge bases', () => {
    expect(mergeFacets([{ tags: ['b', 'a'], docTypes: ['Quy chế'] }, undefined, { tags: ['a'], docTypes: ['quy chế', 'Biểu mẫu'] }])).toEqual({
      tags: ['a', 'b'],
      docTypes: ['Biểu mẫu', 'Quy chế'],
    })
  })
})
