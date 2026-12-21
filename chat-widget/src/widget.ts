import { WidgetApiError, type ChatMessage, type Source, type WidgetApi, type WidgetConfig } from './api'
import { renderMarkdown } from './markdown'
import { STYLES } from './styles'
import type { VisitorStore } from './storage'

const CHAT_ICON =
  'M4 4h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H8l-4 4V6a2 2 0 0 1 2-2z'
const CLOSE_ICON = 'M6 6l12 12M18 6L6 18'

/**
 * CF-61: khung chat nhúng — nút tròn góc phải dưới mở panel. Toàn bộ nằm trong Shadow DOM. Phiên khách và hội thoại
 * hiện tại giữ trong localStorage để tải lại trang vẫn thấy hội thoại.
 */
export class ChatWidget {
  private readonly host: HTMLElement
  private readonly api: WidgetApi
  private readonly store: VisitorStore
  private readonly root: ShadowRoot
  private readonly doc: Document
  private config: WidgetConfig | null = null
  private messages: ChatMessage[] = []
  private token: string | null
  private conversationId: string | null
  private busy = false
  private loaded = false

  private launcher!: HTMLButtonElement
  private panel!: HTMLElement
  private list!: HTMLElement
  private input!: HTMLTextAreaElement
  private send!: HTMLButtonElement

  constructor(host: HTMLElement, api: WidgetApi, store: VisitorStore) {
    this.host = host
    this.api = api
    this.store = store
    this.doc = host.ownerDocument
    this.root = host.attachShadow({ mode: 'open' })
    const state = store.load()
    this.token = state.token
    this.conversationId = state.conversationId
  }

  /** Tải cấu hình; widget lạ / website không được phép ⇒ không hiện gì (cảnh báo ở console cho người tích hợp). */
  async mount(): Promise<boolean> {
    try {
      this.config = await this.api.config()
    } catch (e) {
      const reason = e instanceof WidgetApiError ? `${e.code}: ${e.message}` : String(e)
      // Origin không được phép ⇒ trình duyệt chặn CORS, trang chỉ thấy lỗi mạng (không đọc được mã 403).
      const hint =
        e instanceof WidgetApiError && e.code === 'network_error'
          ? ` Nếu mạng vẫn ổn: kiểm tra ${window.location.origin} có trong danh sách website được phép của widget.`
          : ''
      console.warn(`[Tuna chat widget] không khởi động được — ${reason}${hint}`)
      return false
    }
    this.render(this.config)
    return true
  }

  isOpen(): boolean {
    return !this.panel.hidden
  }

  async open(): Promise<void> {
    this.panel.hidden = false
    this.launcher.setAttribute('aria-expanded', 'true')
    this.launcher.setAttribute('aria-label', 'Đóng trò chuyện')
    this.setLauncherIcon(CLOSE_ICON)
    this.input.focus()
    if (!this.loaded) {
      this.loaded = true
      await this.restore()
    }
  }

  close(): void {
    this.panel.hidden = true
    this.launcher.setAttribute('aria-expanded', 'false')
    this.launcher.setAttribute('aria-label', 'Mở trò chuyện')
    this.setLauncherIcon(CHAT_ICON)
    this.launcher.focus()
  }

  /** Gửi một câu hỏi; trả về khi stream kết thúc. */
  async ask(text: string): Promise<void> {
    const question = text.trim()
    if (!question || this.busy) return
    this.setBusy(true)
    this.messages.push({ role: 'USER', content: question })
    const answer: ChatMessage = { role: 'ASSISTANT', content: '' }
    this.messages.push(answer)
    this.draw()
    try {
      await this.withSession(async (token) => {
        answer.content = ''
        await this.api.chat(token, question, this.conversationId, {
          onConversation: (id) => this.setConversation(id),
          onSources: (sources) => {
            answer.sources = sources
          },
          onToken: (delta) => {
            answer.content += delta
            this.draw()
          },
          onDone: (done) => {
            answer.content = done.answer || answer.content
            answer.status = done.status
            answer.citations = done.citations
            if (done.conversationId) this.setConversation(done.conversationId)
          },
        })
      })
      if (!answer.content) answer.content = 'Không nhận được câu trả lời. Thử lại sau.'
    } catch (e) {
      this.messages.pop()
      this.showError(e)
      if (e instanceof WidgetApiError && e.code === 'not_found') this.setConversation(null)
    } finally {
      this.setBusy(false)
      this.draw()
    }
  }

  /** Bắt đầu hội thoại mới (giữ phiên khách). */
  reset(): void {
    if (this.busy) return
    this.setConversation(null)
    this.messages = []
    this.draw()
    this.input.focus()
  }

  // ---------------------------------------------------------------------------------------------------------------

  private async restore(): Promise<void> {
    if (!this.token || !this.conversationId) {
      this.draw()
      return
    }
    try {
      this.messages = await this.api.messages(this.token, this.conversationId)
    } catch (e) {
      if (e instanceof WidgetApiError && e.status === 401) this.setToken(null)
      this.setConversation(null)
      this.messages = []
    }
    this.draw()
  }

  /** Chạy với token khách; chưa có ⇒ mở phiên; token hết hiệu lực (401) ⇒ mở phiên mới và thử lại một lần. */
  private async withSession(run: (token: string) => Promise<void>): Promise<void> {
    let fresh = false
    if (!this.token) {
      this.setToken(await this.api.session())
      fresh = true
    }
    try {
      await run(this.token!)
    } catch (e) {
      if (fresh || !(e instanceof WidgetApiError) || e.status !== 401) throw e
      this.setConversation(null)
      this.setToken(await this.api.session())
      await run(this.token!)
    }
  }

  private setToken(token: string | null): void {
    this.token = token
    this.store.save({ token })
  }

  private setConversation(id: string | null): void {
    this.conversationId = id
    this.store.save({ conversationId: id })
  }

  private setBusy(busy: boolean): void {
    this.busy = busy
    this.send.disabled = busy
    this.input.readOnly = busy
  }

  private showError(e: unknown): void {
    const message =
      e instanceof WidgetApiError
        ? e.status === 404 && e.code === 'not_found'
          ? 'Hội thoại cũ không còn — hãy hỏi lại.'
          : e.message
        : 'Có lỗi xảy ra. Thử lại sau.'
    this.messages.push({ role: 'ASSISTANT', content: message, status: 'ERROR' })
  }

  private render(config: WidgetConfig): void {
    const style = this.doc.createElement('style')
    style.textContent = STYLES
    this.host.style.setProperty('--tcw-color', /^#[0-9a-f]{6}$/i.test(config.color) ? config.color : '#2563eb')

    this.launcher = this.el('button', 'launcher')
    this.launcher.type = 'button'
    this.launcher.setAttribute('aria-expanded', 'false')
    this.launcher.setAttribute('aria-label', 'Mở trò chuyện')
    this.setLauncherIcon(CHAT_ICON)
    this.launcher.addEventListener('click', () => (this.isOpen() ? this.close() : void this.open()))

    this.panel = this.el('section', 'panel')
    this.panel.hidden = true
    this.panel.setAttribute('role', 'dialog')
    this.panel.setAttribute('aria-label', config.title)

    const header = this.el('header')
    const title = this.el('h2')
    title.textContent = config.title
    const fresh = this.el('button')
    fresh.type = 'button'
    fresh.textContent = 'Hội thoại mới'
    fresh.addEventListener('click', () => this.reset())
    const close = this.el('button')
    close.type = 'button'
    close.textContent = '✕'
    close.setAttribute('aria-label', 'Đóng')
    close.addEventListener('click', () => this.close())
    header.append(title, fresh, close)

    this.list = this.el('div', 'messages')
    this.list.setAttribute('aria-live', 'polite')

    const form = this.el('form')
    this.input = this.el('textarea')
    this.input.rows = 1
    this.input.maxLength = 4000
    this.input.placeholder = 'Nhập câu hỏi…'
    this.input.setAttribute('aria-label', 'Câu hỏi')
    this.send = this.el('button')
    this.send.type = 'submit'
    this.send.textContent = 'Gửi'
    form.append(this.input, this.send)
    form.addEventListener('submit', (event) => {
      event.preventDefault()
      const text = this.input.value
      if (!text.trim() || this.busy) return
      this.input.value = ''
      void this.ask(text)
    })
    this.input.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
        event.preventDefault()
        form.requestSubmit()
      }
    })
    this.panel.addEventListener('keydown', (event) => {
      if (event.key === 'Escape') this.close()
    })

    const footer = this.el('div', 'footer')
    footer.textContent = `Trợ lý AI · ${config.assistantName} — có thể sai, hãy kiểm tra thông tin quan trọng.`

    this.panel.append(header, this.list, form, footer)
    this.root.append(style, this.panel, this.launcher)
  }

  private draw(): void {
    this.list.replaceChildren()
    if (this.config?.welcomeMessage && this.messages.length === 0) {
      const welcome = this.el('div', 'msg welcome')
      welcome.textContent = this.config.welcomeMessage
      this.list.append(welcome)
    }
    for (const message of this.messages) {
      this.list.append(this.bubble(message))
    }
    this.list.scrollTop = this.list.scrollHeight
  }

  private bubble(message: ChatMessage): HTMLElement {
    if (message.role === 'USER') {
      const node = this.el('div', 'msg user')
      node.textContent = message.content
      return node
    }
    if (message.status === 'ERROR') {
      const node = this.el('div', 'msg error')
      node.setAttribute('role', 'alert')
      node.textContent = message.content
      return node
    }
    const node = this.el('div', message.status === 'FALLBACK' ? 'msg assistant fallback' : 'msg assistant')
    if (!message.content) {
      node.classList.add('typing')
      node.textContent = 'Đang trả lời…'
      return node
    }
    node.append(renderMarkdown(this.doc, message.content))
    const cited = citedSources(message.sources ?? [], message.citations ?? [])
    if (cited.length > 0) {
      const sources = this.el('div', 'sources')
      for (const source of cited) {
        const line = this.el('div')
        const page = source.page ? ` · tr. ${source.page}` : ''
        line.textContent = `[${source.index}] ${source.documentName ?? 'Tài liệu'}${page}`
        line.title = line.textContent
        sources.append(line)
      }
      node.append(sources)
    }
    return node
  }

  private setLauncherIcon(path: string): void {
    const ns = 'http://www.w3.org/2000/svg'
    const svg = this.doc.createElementNS(ns, 'svg')
    svg.setAttribute('viewBox', '0 0 24 24')
    svg.setAttribute('fill', 'none')
    svg.setAttribute('stroke', 'currentColor')
    svg.setAttribute('stroke-width', '2')
    svg.setAttribute('stroke-linecap', 'round')
    svg.setAttribute('aria-hidden', 'true')
    const shape = this.doc.createElementNS(ns, 'path')
    shape.setAttribute('d', path)
    svg.append(shape)
    this.launcher.replaceChildren(svg)
  }

  private el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string): HTMLElementTagNameMap[K] {
    const node = this.doc.createElement(tag)
    if (className) node.className = className
    return node
  }
}

/** Nguồn được trích dẫn trong câu trả lời (theo thứ tự trích dẫn, không trùng). */
export function citedSources(sources: Source[], citations: number[]): Source[] {
  const byIndex = new Map(sources.map((s) => [s.index, s]))
  const seen = new Set<number>()
  const out: Source[] = []
  for (const index of citations) {
    const source = byIndex.get(index)
    if (source && !seen.has(index)) {
      seen.add(index)
      out.push(source)
    }
  }
  return out
}
