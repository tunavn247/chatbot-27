import type { AuthResponse } from './types'

/** Lỗi API theo RFC 9457 (problem+json) — `code` ổn định để xử lý theo trường hợp. */
export class ApiError extends Error {
  readonly status: number
  readonly code: string
  readonly fieldErrors: Record<string, string>

  constructor(status: number, code: string, message: string, fieldErrors: Record<string, string> = {}) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.fieldErrors = fieldErrors
  }
}

/** Đọc lỗi từ response; chịu được body rỗng hoặc không phải JSON (vd. proxy trả HTML 502). */
export async function toApiError(response: Response): Promise<ApiError> {
  let body: unknown
  try {
    const text = await response.text()
    body = text ? JSON.parse(text) : null
  } catch {
    body = null
  }
  return problemToError(response.status, body)
}

export function problemToError(status: number, body: unknown): ApiError {
  if (body && typeof body === 'object') {
    const p = body as { code?: unknown; detail?: unknown; title?: unknown; errors?: unknown }
    const code = typeof p.code === 'string' ? p.code : `http_${status}`
    const message =
      typeof p.detail === 'string' ? p.detail : typeof p.title === 'string' ? p.title : defaultMessage(status)
    const errors =
      p.errors && typeof p.errors === 'object' ? Object.fromEntries(Object.entries(p.errors).map(([k, v]) => [k, String(v)])) : {}
    return new ApiError(status, code, message, errors)
  }
  return new ApiError(status, `http_${status}`, defaultMessage(status))
}

function defaultMessage(status: number): string {
  if (status === 0) return 'Không kết nối được máy chủ'
  if (status === 401) return 'Phiên đăng nhập đã hết hạn'
  if (status === 403) return 'Bạn không có quyền thực hiện thao tác này'
  if (status === 404) return 'Không tìm thấy dữ liệu'
  if (status === 429) return 'Bạn thao tác quá nhanh, vui lòng thử lại sau ít phút'
  if (status >= 500) return 'Máy chủ đang gặp sự cố, vui lòng thử lại'
  return 'Yêu cầu không hợp lệ'
}

// ---------------------------------------------------------------- token (chỉ trong bộ nhớ — không localStorage)

let accessToken: string | null = null
let refreshInFlight: Promise<AuthResponse | null> | null = null
let onSessionChange: ((session: AuthResponse | null) => void) | null = null

export function setAccessToken(token: string | null): void {
  accessToken = token
}

export function getAccessToken(): string | null {
  return accessToken
}

/** AuthProvider đăng ký để biết khi refresh thành công/thất bại ở bất kỳ request nào. */
export function setSessionListener(listener: ((session: AuthResponse | null) => void) | null): void {
  onSessionChange = listener
}

/**
 * Làm mới access token bằng cookie HttpOnly `refresh_token`. Single-flight: nhiều request 401 cùng lúc
 * chỉ gọi refresh một lần (refresh token xoay vòng — gọi trùng sẽ bị coi là tái sử dụng và thu hồi phiên).
 */
const SESSION_REJECTED = new Set([400, 401, 403])

export function refreshSession(): Promise<AuthResponse | null> {
  refreshInFlight ??= (async () => {
    try {
      const response = await fetch('/api/v1/auth/refresh', { method: 'POST', credentials: 'same-origin' })
      if (!response.ok) {
        // Chỉ kết thúc phiên khi refresh token thật sự bị từ chối. 429/5xx (máy chủ đang khởi động lại…) là lỗi
        // tạm thời: giữ phiên, lần gọi sau thử lại.
        if (SESSION_REJECTED.has(response.status)) {
          setAccessToken(null)
          onSessionChange?.(null)
        }
        return null
      }
      const session = (await response.json()) as AuthResponse
      setAccessToken(session.accessToken)
      onSessionChange?.(session)
      return session
    } catch {
      return null
    } finally {
      refreshInFlight = null
    }
  })()
  return refreshInFlight
}

export interface RequestOptions {
  method?: string
  body?: unknown
  signal?: AbortSignal
  headers?: Record<string, string>
  /** Không thử refresh khi 401 (dùng cho chính các endpoint auth). */
  skipRefresh?: boolean
}

/** fetch có gắn Bearer token, tự refresh một lần khi 401. Trả về Response đã kiểm tra `ok`. */
export async function apiFetch(path: string, options: RequestOptions = {}): Promise<Response> {
  const send = () => {
    const headers: Record<string, string> = { ...options.headers }
    // Endpoint auth (skipRefresh) không gửi token: token hết hạn bị resource server từ chối kể cả ở route public.
    if (accessToken && !options.skipRefresh) headers.Authorization = `Bearer ${accessToken}`
    let body: BodyInit | undefined
    if (options.body instanceof FormData) {
      body = options.body
    } else if (options.body !== undefined) {
      headers['Content-Type'] = 'application/json'
      body = JSON.stringify(options.body)
    }
    return fetch(path, {
      method: options.method ?? (body ? 'POST' : 'GET'),
      headers,
      body,
      signal: options.signal,
      credentials: 'same-origin',
    })
  }

  let response: Response
  try {
    response = await send()
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') throw error
    throw new ApiError(0, 'network_error', 'Không kết nối được máy chủ')
  }
  if (response.status === 401 && !options.skipRefresh) {
    const session = await refreshSession()
    if (session) response = await send()
  }
  if (!response.ok) throw await toApiError(response)
  return response
}

export async function api<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const response = await apiFetch(path, options)
  if (response.status === 204) return undefined as T
  const text = await response.text()
  return (text ? JSON.parse(text) : undefined) as T
}
