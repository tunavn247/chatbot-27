import { apiFetch, ApiError } from './api/client'
import type { MessageStatus, Source } from './api/types'
import { readSse } from './sse'

export interface DoneEvent {
  status: Exclude<MessageStatus, 'CANCELLED'>
  answer: string
  citations: number[]
  fallbackReason?: string | null
  grounded?: boolean
  usage?: { model: string | null; inputTokens: number | null; outputTokens: number | null }
  latencyMs?: number
  messageId?: string
  conversationId?: string
}

export interface ChatStreamHandlers {
  onConversation?: (data: { conversationId: string; userMessageId: string }) => void
  onRewrite?: (query: string) => void
  onSources?: (sources: Source[]) => void
  onToken?: (delta: string) => void
  onDone?: (done: DoneEvent) => void
  onError?: (error: { code: string; message: string }) => void
}

export interface ChatStreamRequest {
  assistantId: string
  conversationId?: string | null
  message: string
}

/**
 * Gửi câu hỏi và xử lý stream SSE. Event không biết bị bỏ qua (hợp đồng cho phép thêm event mới).
 * `done.answer` là bản cuối có thẩm quyền — UI phải thay nội dung đã stream bằng nó.
 */
export async function streamChat(
  request: ChatStreamRequest,
  handlers: ChatStreamHandlers,
  signal?: AbortSignal,
): Promise<void> {
  const response = await apiFetch('/api/v1/chat/stream', {
    body: request,
    signal,
    headers: { Accept: 'text/event-stream' },
  })
  if (!response.body) throw new ApiError(0, 'no_stream', 'Trình duyệt không hỗ trợ stream')

  let terminal = false
  for await (const message of readSse(response.body)) {
    let data: unknown
    try {
      data = JSON.parse(message.data)
    } catch {
      continue
    }
    switch (message.event) {
      case 'conversation':
        handlers.onConversation?.(data as { conversationId: string; userMessageId: string })
        break
      case 'rewrite':
        handlers.onRewrite?.((data as { query: string }).query)
        break
      case 'sources':
        handlers.onSources?.((data as { sources: Source[] }).sources ?? [])
        break
      case 'token':
        handlers.onToken?.((data as { delta: string }).delta ?? '')
        break
      case 'done':
        terminal = true
        handlers.onDone?.(data as DoneEvent)
        break
      case 'error':
        terminal = true
        handlers.onError?.(data as { code: string; message: string })
        break
      default:
        break
    }
  }
  if (!terminal && !signal?.aborted) {
    handlers.onError?.({ code: 'stream_interrupted', message: 'Kết nối bị gián đoạn trước khi trả lời xong' })
  }
}
