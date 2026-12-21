import { beforeEach, describe, expect, it, vi } from 'vitest'
import { WidgetApi } from './api'
import { VisitorStore } from './storage'
import { ChatWidget, citedSources } from './widget'

const ORIGIN = 'https://chat.example.com'
const KEY = 'tcbw_abcdefghijklmnopqrstuvwx'
const BASE = `${ORIGIN}/api/public/v1/widgets/${KEY}`

type Route = (init: RequestInit) => Response | Promise<Response>

function sse(events: [string, unknown][]): Response {
  const text = events.map(([event, data]) => `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`).join('')
  return new Response(new Blob([text]).stream(), { headers: { 'Content-Type': 'text/event-stream' } })
}

function problem(status: number, code: string, detail: string): Response {
  return new Response(JSON.stringify({ code, detail }), {
    status,
    headers: { 'Content-Type': 'application/problem+json' },
  })
}

function setup(routes: Record<string, Route | Route[]>) {
  const calls: { url: string; init: RequestInit }[] = []
  const fetchImpl = vi.fn(async (input: RequestInfo | URL, init: RequestInit = {}) => {
    const url = String(input)
    calls.push({ url, init })
    const key = `${init.method ?? 'GET'} ${url.slice(BASE.length)}`
    const route = routes[key]
    const handler = Array.isArray(route) ? route.shift() : route
    if (!handler) throw new Error('unexpected ' + key)
    return handler(init)
  })
  const host = document.createElement('div')
  document.body.append(host)
  const widget = new ChatWidget(host, new WidgetApi(ORIGIN, KEY, fetchImpl as typeof fetch), new VisitorStore(KEY))
  const shadow = () => host.shadowRoot!
  return { widget, calls, shadow }
}

const CONFIG: Route = () =>
  Response.json({ title: 'Hỗ trợ', welcomeMessage: 'Xin chào!', color: '#0f766e', assistantName: 'Trợ lý' })

describe('ChatWidget', () => {
  beforeEach(() => {
    localStorage.clear()
    document.body.replaceChildren()
  })

  it('renders nothing when the site is not allowed', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const { widget, shadow } = setup({
      'GET /config': () => problem(403, 'origin_not_allowed', 'Website này không được phép dùng widget'),
    })
    expect(await widget.mount()).toBe(false)
    expect(shadow().childElementCount).toBe(0)
    expect(warn).toHaveBeenCalledWith(expect.stringContaining('origin_not_allowed'))
  })

  it('opens a session, streams an answer and keeps the conversation', async () => {
    const { widget, calls, shadow } = setup({
      'GET /config': CONFIG,
      'POST /sessions': () => Response.json({ visitorToken: 'tcbv_one' }, { status: 201 }),
      'POST /chat': [
        () =>
          sse([
            ['conversation', { conversationId: 'conv-1', userMessageId: 'u1' }],
            ['sources', { sources: [{ index: 1, documentName: 'Quy chế.pdf', page: 3 }] }],
            ['token', { delta: 'Tạm' }],
            ['mystery', { ignored: true }],
            ['done', { status: 'COMPLETED', answer: 'Mở cửa **8h** [1]', citations: [1], conversationId: 'conv-1' }],
          ]),
        () => sse([['done', { status: 'COMPLETED', answer: 'Có', citations: [] }]]),
      ],
    })
    expect(await widget.mount()).toBe(true)
    const root = shadow()
    expect(root.querySelector('h2')?.textContent).toBe('Hỗ trợ')
    await widget.open()
    expect(root.querySelector('.welcome')?.textContent).toBe('Xin chào!')

    await widget.ask('Giờ mở cửa?')
    const assistant = root.querySelectorAll('.assistant')
    expect(assistant).toHaveLength(1)
    expect(assistant[0]!.querySelector('strong')?.textContent).toBe('8h')
    expect(assistant[0]!.querySelector('.sources')?.textContent).toBe('[1] Quy chế.pdf · tr. 3')
    expect(root.querySelector('.welcome')).toBeNull()
    expect(JSON.parse(localStorage.getItem(`tuna-chat-widget:${KEY}`)!)).toEqual({
      token: 'tcbv_one',
      conversationId: 'conv-1',
    })

    await widget.ask('Thứ bảy?')
    const second = calls.filter((c) => c.url.endsWith('/chat'))[1]!
    expect((second.init.headers as Record<string, string>).Authorization).toBe('Bearer tcbv_one')
    expect(JSON.parse(second.init.body as string)).toEqual({ message: 'Thứ bảy?', conversationId: 'conv-1' })
    expect(second.init.credentials).toBe('omit')
  })

  it('restores the conversation after a reload and starts over when the session expired', async () => {
    localStorage.setItem(`tuna-chat-widget:${KEY}`, JSON.stringify({ token: 'tcbv_old', conversationId: 'conv-9' }))
    const { widget, shadow } = setup({
      'GET /config': CONFIG,
      'GET /conversations/conv-9/messages': () =>
        Response.json([
          { id: 'm1', role: 'USER', content: 'Câu cũ' },
          { id: 'm2', role: 'ASSISTANT', content: 'Trả lời cũ', status: 'COMPLETED' },
        ]),
      'POST /chat': [
        () => problem(401, 'invalid_visitor_token', 'Phiên trò chuyện không hợp lệ'),
        () => sse([['done', { status: 'FALLBACK', answer: 'Chưa có thông tin', citations: [] }]]),
      ],
      'POST /sessions': () => Response.json({ visitorToken: 'tcbv_new' }, { status: 201 }),
    })
    await widget.mount()
    await widget.open()
    expect(shadow().querySelector('.user')?.textContent).toBe('Câu cũ')

    await widget.ask('Hỏi tiếp')
    expect(shadow().querySelector('.fallback')?.textContent).toBe('Chưa có thông tin')
    expect(JSON.parse(localStorage.getItem(`tuna-chat-widget:${KEY}`)!).token).toBe('tcbv_new')
  })

  it('shows API errors such as rate limits in Vietnamese', async () => {
    const { widget, shadow } = setup({
      'GET /config': CONFIG,
      'POST /sessions': () => Response.json({ visitorToken: 'tcbv_one' }, { status: 201 }),
      'POST /chat': () => problem(429, 'rate_limited', 'Bạn gửi quá nhanh. Thử lại sau 30 giây.'),
    })
    await widget.mount()
    await widget.open()
    await widget.ask('Nhanh')
    expect(shadow().querySelector('[role=alert]')?.textContent).toBe('Bạn gửi quá nhanh. Thử lại sau 30 giây.')
    expect(shadow().querySelector('form button')?.hasAttribute('disabled')).toBe(false)
  })
})

describe('citedSources', () => {
  it('keeps citation order without duplicates or unknown indexes', () => {
    const sources = [
      { index: 1, documentName: 'A' },
      { index: 2, documentName: 'B' },
    ]
    expect(citedSources(sources, [2, 1, 2, 9]).map((s) => s.documentName)).toEqual(['B', 'A'])
  })
})
