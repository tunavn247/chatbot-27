import { describe, expect, it } from 'vitest'
import { curlExample, keyStatus, maskedKey } from './apiKeys'

describe('apiKeys', () => {
  it('ví dụ curl gọi endpoint chat công khai', () => {
    const text = curlExample('https://chat.example.vn/', 'tcb_abc_secret')
    expect(text).toContain('curl -N https://chat.example.vn/api/public/v1/chat')
    expect(text).toContain('Authorization: Bearer tcb_abc_secret')
    expect(text).toContain(`-d '{"message": "Xin chào"}'`)
  })

  it('chỉ hiện prefix', () => {
    expect(maskedKey({ prefix: 'abcdefghijkl' })).toBe('tcb_abcdefghijkl_…')
  })

  it('trạng thái khoá', () => {
    expect(keyStatus({ revokedAt: '2026-01-01T00:00:00Z', lastUsedAt: '2026-01-01T00:00:00Z' })).toBe('revoked')
    expect(keyStatus({ revokedAt: null, lastUsedAt: null })).toBe('unused')
    expect(keyStatus({ revokedAt: null, lastUsedAt: '2026-01-01T00:00:00Z' })).toBe('active')
  })
})
