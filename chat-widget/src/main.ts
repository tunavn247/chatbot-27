import { WidgetApi } from './api'
import { VisitorStore } from './storage'
import { ChatWidget } from './widget'

/**
 * CF-61: điểm vào của `widget.js`.
 *
 *   <script src="https://<studio>/widget/widget.js" data-widget-key="tcbw_…" async></script>
 *
 * API gọi về origin của chính thẻ script (hoặc `data-api-origin` khi cần). Chỉ khởi động một lần mỗi trang.
 */
declare global {
  interface Window {
    __tunaChatWidget?: ChatWidget
  }
}

function findScript(): HTMLScriptElement | null {
  const current = document.currentScript
  if (current instanceof HTMLScriptElement && current.dataset.widgetKey) return current
  return document.querySelector<HTMLScriptElement>('script[data-widget-key]')
}

export async function boot(script: HTMLScriptElement | null = findScript()): Promise<ChatWidget | null> {
  if (window.__tunaChatWidget) return window.__tunaChatWidget
  const key = script?.dataset.widgetKey
  if (!script || !key) {
    console.warn('[Tuna chat widget] thiếu data-widget-key trên thẻ <script>')
    return null
  }
  const origin = script.dataset.apiOrigin ?? new URL(script.src, document.baseURI).origin
  const host = document.createElement('div')
  host.id = 'tuna-chat-widget'
  document.body.append(host)
  const widget = new ChatWidget(host, new WidgetApi(origin, key), new VisitorStore(key))
  window.__tunaChatWidget = widget
  if (!(await widget.mount())) {
    host.remove()
    window.__tunaChatWidget = undefined
    return null
  }
  return widget
}

// document.currentScript chỉ có giá trị khi script đang chạy — lấy ngay, khởi động khi có <body>.
const script = findScript()
if (document.body) {
  void boot(script)
} else {
  document.addEventListener('DOMContentLoaded', () => void boot(script), { once: true })
}
