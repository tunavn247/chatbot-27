/** Phiên của khách trên trình duyệt này, theo từng widget. localStorage có thể bị chặn ⇒ chỉ giữ trong bộ nhớ. */
export interface VisitorState {
  token: string | null
  conversationId: string | null
}

export class VisitorStore {
  private readonly key: string
  private readonly storage: Storage | null
  private memory: VisitorState = { token: null, conversationId: null }

  constructor(publicKey: string, storage: Storage | null = safeLocalStorage()) {
    this.key = `tuna-chat-widget:${publicKey}`
    this.storage = storage
  }

  load(): VisitorState {
    try {
      const raw = this.storage?.getItem(this.key)
      if (raw) {
        const parsed = JSON.parse(raw) as Partial<VisitorState>
        this.memory = {
          token: typeof parsed.token === 'string' ? parsed.token : null,
          conversationId: typeof parsed.conversationId === 'string' ? parsed.conversationId : null,
        }
      }
    } catch {
      // dữ liệu hỏng / bị chặn — bắt đầu lại
    }
    return { ...this.memory }
  }

  save(patch: Partial<VisitorState>): void {
    this.memory = { ...this.memory, ...patch }
    try {
      this.storage?.setItem(this.key, JSON.stringify(this.memory))
    } catch {
      // hết chỗ / bị chặn — vẫn chạy được trong phiên này
    }
  }
}

function safeLocalStorage(): Storage | null {
  try {
    return window.localStorage
  } catch {
    return null
  }
}
