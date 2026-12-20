import { describe, expect, it } from 'vitest'
import { tokenFromHash } from './hash-token'

describe('tokenFromHash', () => {
  it('reads the token from the fragment', () => {
    expect(tokenFromHash('#token=abc_DEF-123')).toBe('abc_DEF-123')
    expect(tokenFromHash('token=xyz')).toBe('xyz')
  })

  it('returns null when missing or blank', () => {
    expect(tokenFromHash('')).toBeNull()
    expect(tokenFromHash('#token=')).toBeNull()
    expect(tokenFromHash('#other=1')).toBeNull()
  })
})
