import { describe, expect, it } from 'vitest'
import { readSse, SseParser, type SseMessage } from './sse'

function feed(chunks: string[]): SseMessage[] {
  const parser = new SseParser()
  return [...chunks.flatMap((c) => parser.push(c)), ...parser.flush()]
}

describe('SseParser', () => {
  it('parses named events (Spring SseEmitter style without space after colon)', () => {
    const events = feed(['event:conversation\ndata:{"conversationId":"c1"}\n\nevent:token\ndata:{"delta":"Xin"}\n\n'])
    expect(events).toEqual([
      { event: 'conversation', data: '{"conversationId":"c1"}' },
      { event: 'token', data: '{"delta":"Xin"}' },
    ])
  })

  it('handles chunks split mid-line and mid-CRLF', () => {
    const events = feed(['event: tok', 'en\r', '\ndata: {"delta":', '"a"}\r\n', '\r\n'])
    expect(events).toEqual([{ event: 'token', data: '{"delta":"a"}' }])
  })

  it('joins multi-line data, ignores comments/unknown fields, defaults event name', () => {
    const events = feed([': ping\nid: 1\ndata: a\ndata: b\nretry: 5\n\n'])
    expect(events).toEqual([{ event: 'message', data: 'a\nb' }])
  })

  it('flushes a trailing event without blank line and skips data-less blocks', () => {
    expect(feed(['event: lonely\n\n', 'event: done\ndata: {}'])).toEqual([{ event: 'done', data: '{}' }])
  })

  it('handles bare CR line endings', () => {
    expect(feed(['event: x\rdata: 1\r\r'])).toEqual([{ event: 'x', data: '1' }])
  })
})

describe('readSse', () => {
  it('decodes UTF-8 split across byte chunks', async () => {
    const bytes = new TextEncoder().encode('event: token\ndata: {"delta":"Tiếng Việt"}\n\n')
    const cut = bytes.indexOf(0xba) // giữa ký tự nhiều byte
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(bytes.slice(0, cut))
        controller.enqueue(bytes.slice(cut))
        controller.close()
      },
    })
    const events: SseMessage[] = []
    for await (const e of readSse(stream)) events.push(e)
    expect(events).toEqual([{ event: 'token', data: '{"delta":"Tiếng Việt"}' }])
  })
})
