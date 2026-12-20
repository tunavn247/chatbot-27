import { afterEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, problemToError, refreshSession, setAccessToken, setSessionListener } from './client'

afterEach(() => {
  vi.unstubAllGlobals()
  setAccessToken(null)
  setSessionListener(null)
})

describe('problemToError', () => {
  it('reads RFC 9457 problem details with code and field errors', () => {
    const error = problemToError(400, {
      title: 'Bad Request',
      detail: 'Dữ liệu không hợp lệ',
      code: 'validation_failed',
      errors: { email: 'must be a well-formed email address' },
    })
    expect(error).toBeInstanceOf(ApiError)
    expect(error.code).toBe('validation_failed')
    expect(error.message).toBe('Dữ liệu không hợp lệ')
    expect(error.fieldErrors.email).toContain('email')
  })

  it('falls back to a friendly message for non-JSON bodies', () => {
    const error = problemToError(502, null)
    expect(error.code).toBe('http_502')
    expect(error.message).toMatch(/Máy chủ/)
  })
})

describe('api', () => {
  it('refreshes once on 401 and retries with the new token', async () => {
    setAccessToken('old')
    const calls: Array<{ url: string; auth: string | undefined }> = []
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      const auth = (init?.headers as Record<string, string> | undefined)?.Authorization
      calls.push({ url, auth })
      if (url.endsWith('/auth/refresh')) {
        return new Response(JSON.stringify({ accessToken: 'new', expiresIn: 900 }), { status: 200 })
      }
      if (auth === 'Bearer old') return new Response('', { status: 401 })
      return new Response(JSON.stringify([{ id: 'kb1' }]), { status: 200 })
    })
    vi.stubGlobal('fetch', fetchMock)

    const result = await api<Array<{ id: string }>>('/api/v1/knowledge-bases')

    expect(result).toEqual([{ id: 'kb1' }])
    expect(calls.map((c) => c.url)).toEqual([
      '/api/v1/knowledge-bases',
      '/api/v1/auth/refresh',
      '/api/v1/knowledge-bases',
    ])
    expect(calls[2]?.auth).toBe('Bearer new')
  })

  it('shares a single refresh between concurrent 401 responses', async () => {
    setAccessToken('old')
    let refreshes = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (url.endsWith('/auth/refresh')) {
          refreshes++
          await new Promise((r) => setTimeout(r, 10))
          return new Response(JSON.stringify({ accessToken: 'new' }), { status: 200 })
        }
        const auth = (init?.headers as Record<string, string>).Authorization
        return auth === 'Bearer new' ? new Response('{}', { status: 200 }) : new Response('', { status: 401 })
      }),
    )

    await Promise.all([api('/a'), api('/b'), api('/c')])
    expect(refreshes).toBe(1)
  })

  it('throws ApiError with problem code', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response(JSON.stringify({ code: 'duplicate_document', detail: 'Trùng' }), { status: 409 })),
    )
    await expect(api('/x', { skipRefresh: true })).rejects.toMatchObject({ status: 409, code: 'duplicate_document' })
  })
})

describe('refreshSession', () => {
  it.each([
    [401, true],
    [403, true],
    [429, false],
    [503, false],
  ])('status %i ends the session: %s', async (status, ends) => {
    const listener = vi.fn()
    setSessionListener(listener)
    vi.stubGlobal('fetch', vi.fn(async () => new Response('', { status })))

    await expect(refreshSession()).resolves.toBeNull()
    expect(listener.mock.calls.length > 0).toBe(ends)
  })

  it('maps 429 without a problem body to a friendly message', () => {
    expect(problemToError(429, null).message).toMatch(/quá nhanh/)
  })
})
