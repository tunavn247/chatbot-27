import { describe, expect, it } from 'vitest'
import { renderMarkdown } from './markdown'

function html(text: string): string {
  const div = document.createElement('div')
  div.append(renderMarkdown(document, text))
  return div.innerHTML // eslint-disable-line no-restricted-properties -- chỉ để so sánh trong test
}

describe('renderMarkdown', () => {
  it('renders paragraphs, lists, bold, code and citations', () => {
    expect(html('Giờ mở cửa **8h** [1]\ndòng hai\n\n- a `x`\n- b')).toBe(
      '<p>Giờ mở cửa <strong>8h</strong> <sup class="cite">[1]</sup><br>dòng hai</p><ul><li>a <code>x</code></li><li>b</li></ul>',
    )
    expect(html('1. một\n2) hai')).toBe('<ol><li>một</li><li>hai</li></ol>')
  })

  it('never turns answer text into markup', () => {
    const div = document.createElement('div')
    div.append(renderMarkdown(document, '<img src=x onerror="alert(1)"> **<b>x</b>** `<script>`'))
    expect(div.querySelector('img, script, b')).toBeNull()
    expect(div.textContent).toContain('<img src=x onerror="alert(1)">')
    expect(div.querySelector('strong')?.textContent).toBe('<b>x</b>')
  })
})
