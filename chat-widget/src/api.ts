import { readSse } from './sse'

/** Giao diện widget do quản trị viên cấu hình (CF-61). */
export interface WidgetConfig {
  title: string
  welcomeMessage: string | null
  color: string
  assistantName: string
}

export interface Source {
  index: number
  documentName?: string | null
  page?: number | null
}

export interface ChatMessage {
  id?: string
  role: 'USER' | 'ASSISTANT'
  content: string
  status?: string
  sources?: Source[]
  citations?: number[]
}

export interface ChatHandlers {
  onConversation?: (conversationId: string) => void
  onSources?: (sources: Source[]) => void
  onToken?: (delta: string) => void
  /** `answer` là bản cuối có thẩm quyền — thay toàn bộ phần đã ghép từ token. */
  onDone?: (done: { status: string; answer: string; citations: number[]; conversationId?: string }) => void
}

/** Lỗi API (problem+json): `status` HTTP, `code` máy đọc, `message` tiếng Việt để hiển thị. */
export class WidgetApiError extends Error {
  readonly status: number
  readonly code: string

  constructor(status: number, code: string, message: string) {
    super(message)
    this.status = status
    this.code = code
  }
}

type FetchLike = typeof fetch

/** Client của `/api/public/v1/widgets/{publicKey}` — chỉ đường dẫn này, không cookie. */
export class WidgetApi {
  private readonly base: string
  private readonly fetchImpl: FetchLike

  constructor(apiOrigin: string, publicKey: string, fetchImpl: FetchLike = (...args) => fetch(...args)) {
    this.base = `${apiOrigin.replace(/\/$/, '')}/api/public/v1/widgets/${encodeURIComponent(publicKey)}`
    this.fetchImpl = fetchImpl
  }

  async config(): Promise<WidgetConfig> {
    return json(await this.request('/config'))
  }

  async session(): Promise<string> {
    const body = await json<{ visitorToken: string }>(await this.request('/sessions', { method: 'POST' }))
    return body.visitorToken
  }

  async messages(token: string, conversationId: string): Promise<ChatMessage[]> {
    return json(await this.request(`/conversations/${encodeURIComponent(conversationId)}/messages`, { token }))
  }

  /** Gửi câu hỏi và đọc stream SSE tới `done`/`error`. Event không biết bị bỏ qua. */
  async chat(
    token: string,
    message: string,
    conversationId: string | null,
    handlers: ChatHandlers,
    signal?: AbortSignal,
  ): Promise<void> {
    const response = await this.request('/chat', {
      method: 'POST',
      token,
      body: conversationId ? { message, conversationId } : { message },
      accept: 'text/event-stream',
      signal,
    })
    if (!response.body) throw new WidgetApiError(0, 'no_body', 'Không nhận được phản hồi.')
    for await (const event of readSse(response.body)) {
      let data: Record<string, unknown>
      try {
        data = JSON.parse(event.data) as Record<string, unknown>
      } catch {
        continue
      }
      switch (event.event) {
        case 'conversation':
          if (typeof data.conversationId === 'string') handlers.onConversation?.(data.conversationId)
          break
        case 'sources':
          handlers.onSources?.(Array.isArray(data.sources) ? (data.sources as Source[]) : [])
          break
        case 'token':
          if (typeof data.delta === 'string') handlers.onToken?.(data.delta)
          break
        case 'done':
          handlers.onDone?.({
            status: String(data.status ?? 'COMPLETED'),
            answer: typeof data.answer === 'string' ? data.answer : '',
            citations: Array.isArray(data.citations) ? (data.citations as number[]) : [],
            conversationId: typeof data.conversationId === 'string' ? data.conversationId : undefined,
          })
          return
        case 'error':
          throw new WidgetApiError(
            200,
            typeof data.code === 'string' ? data.code : 'stream_error',
            typeof data.message === 'string' ? data.message : 'Trợ lý đang gặp sự cố. Thử lại sau.',
          )
      }
    }
  }

  private async request(
    path: string,
    options: { method?: string; token?: string; body?: unknown; accept?: string; signal?: AbortSignal } = {},
  ): Promise<Response> {
    const headers: Record<string, string> = { Accept: options.accept ?? 'application/json' }
    if (options.token) headers.Authorization = `Bearer ${options.token}`
    if (options.body !== undefined) headers['Content-Type'] = 'application/json'
    let response: Response
    try {
      response = await this.fetchImpl(this.base + path, {
        method: options.method ?? 'GET',
        headers,
        body: options.body === undefined ? undefined : JSON.stringify(options.body),
        credentials: 'omit',
        signal: options.signal,
      })
    } catch (e) {
      if (e instanceof DOMException && e.name === 'AbortError') throw e
      throw new WidgetApiError(0, 'network_error', 'Không kết nối được. Kiểm tra mạng rồi thử lại.')
    }
    if (!response.ok) throw await toError(response)
    return response
  }
}

async function json<T>(response: Response): Promise<T> {
  return (await response.json()) as T
}

async function toError(response: Response): Promise<WidgetApiError> {
  let code = 'http_' + response.status
  let message = 'Có lỗi xảy ra. Thử lại sau.'
  try {
    const body = (await response.json()) as { code?: unknown; detail?: unknown }
    if (typeof body.code === 'string') code = body.code
    if (typeof body.detail === 'string' && body.detail) message = body.detail
  } catch {
    // body không phải JSON — giữ thông báo chung
  }
  return new WidgetApiError(response.status, code, message)
}
