export interface SseMessage {
  event: string
  data: string
}

/**
 * Parser SSE tăng dần (WHATWG): nhận từng đoạn text bất kỳ (có thể cắt giữa dòng, CRLF/LF/CR),
 * trả về các event hoàn chỉnh. Bỏ qua comment và field lạ.
 */
export class SseParser {
  private buffer = ''
  private event: string | null = null
  private data: string[] | null = null
  private pendingCR = false

  push(chunk: string): SseMessage[] {
    const out: SseMessage[] = []
    let text = chunk
    // "\r\n" bị cắt giữa hai chunk: "\r" đã kết thúc dòng ở chunk trước, bỏ "\n" đầu chunk này.
    if (this.pendingCR && text.startsWith('\n')) text = text.slice(1)
    this.pendingCR = false
    this.buffer += text

    let start = 0
    for (let i = 0; i < this.buffer.length; i++) {
      const ch = this.buffer[i]
      if (ch !== '\n' && ch !== '\r') continue
      this.line(this.buffer.slice(start, i), out)
      if (ch === '\r') {
        if (i + 1 < this.buffer.length) {
          if (this.buffer[i + 1] === '\n') i++
        } else {
          this.pendingCR = true
        }
      }
      start = i + 1
    }
    this.buffer = this.buffer.slice(start)
    return out
  }

  /** Kết thúc stream: phát event cuối nếu thiếu dòng trống. */
  flush(): SseMessage[] {
    const out: SseMessage[] = []
    if (this.buffer) {
      this.line(this.buffer, out)
      this.buffer = ''
    }
    this.dispatch(out)
    return out
  }

  private line(line: string, out: SseMessage[]): void {
    if (line === '') {
      this.dispatch(out)
      return
    }
    if (line.startsWith(':')) return
    const colon = line.indexOf(':')
    const field = colon < 0 ? line : line.slice(0, colon)
    let value = colon < 0 ? '' : line.slice(colon + 1)
    if (value.startsWith(' ')) value = value.slice(1)
    if (field === 'event') this.event = value
    else if (field === 'data') (this.data ??= []).push(value)
  }

  private dispatch(out: SseMessage[]): void {
    if (this.data !== null) out.push({ event: this.event ?? 'message', data: this.data.join('\n') })
    this.event = null
    this.data = null
  }
}

/** Đọc toàn bộ body SSE thành async iterator các event. */
export async function* readSse(body: ReadableStream<Uint8Array>): AsyncGenerator<SseMessage> {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  const parser = new SseParser()
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      // stream: true giữ lại byte dở của ký tự UTF-8 nhiều byte bị cắt giữa hai chunk.
      yield* parser.push(decoder.decode(value, { stream: true }))
    }
    yield* parser.push(decoder.decode())
    yield* parser.flush()
  } finally {
    reader.releaseLock()
  }
}
