/**
 * Markdown tối giản cho câu trả lời: đoạn văn, danh sách (- * 1.), **đậm**, `code`, trích dẫn [n]. Dựng bằng DOM API
 * và `textContent` — câu trả lời là dữ liệu không tin cậy, không bao giờ thành HTML/script.
 */
export function renderMarkdown(doc: Document, text: string): DocumentFragment {
  const fragment = doc.createDocumentFragment()
  const blocks = text.replace(/\r\n?/g, '\n').split(/\n{2,}/)
  for (const block of blocks) {
    const lines = block.split('\n').filter((l) => l.trim() !== '')
    if (lines.length === 0) continue
    const bullet = lines.every((l) => /^\s*[-*]\s+/.test(l))
    const numbered = lines.every((l) => /^\s*\d+[.)]\s+/.test(l))
    if (bullet || numbered) {
      const list = doc.createElement(numbered ? 'ol' : 'ul')
      for (const line of lines) {
        const item = doc.createElement('li')
        appendInline(doc, item, line.replace(/^\s*(?:[-*]|\d+[.)])\s+/, ''))
        list.append(item)
      }
      fragment.append(list)
      continue
    }
    const paragraph = doc.createElement('p')
    lines.forEach((line, i) => {
      if (i > 0) paragraph.append(doc.createElement('br'))
      appendInline(doc, paragraph, line)
    })
    fragment.append(paragraph)
  }
  return fragment
}

const INLINE = /(\*\*[^*\n]+\*\*|`[^`\n]+`|\[\d{1,3}\])/g

function appendInline(doc: Document, parent: HTMLElement, text: string): void {
  let last = 0
  for (const match of text.matchAll(INLINE)) {
    const token = match[0]
    const at = match.index ?? 0
    if (at > last) parent.append(doc.createTextNode(text.slice(last, at)))
    if (token.startsWith('**')) {
      const strong = doc.createElement('strong')
      strong.textContent = token.slice(2, -2)
      parent.append(strong)
    } else if (token.startsWith('`')) {
      const code = doc.createElement('code')
      code.textContent = token.slice(1, -1)
      parent.append(code)
    } else {
      const sup = doc.createElement('sup')
      sup.className = 'cite'
      sup.textContent = token
      parent.append(sup)
    }
    last = at + token.length
  }
  if (last < text.length) parent.append(doc.createTextNode(text.slice(last)))
}
