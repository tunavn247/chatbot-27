import { describe, expect, it } from 'vitest'
import { embedSnippet, isValidColor, normalizeOrigin, parseOrigins, widgetStatus } from './widgets'

describe('widgets', () => {
  it('builds the embed snippet from the studio origin', () => {
    expect(embedSnippet('https://chat.example.com/', 'tcbw_abc')).toBe(
      '<script src="https://chat.example.com/widget/widget.js" data-widget-key="tcbw_abc" async></script>',
    )
  })

  it('normalizes origins and reports invalid ones', () => {
    expect(normalizeOrigin('HTTPS://Shop.Example.com:443/')).toBe('https://shop.example.com')
    expect(normalizeOrigin('http://localhost:8089')).toBe('http://localhost:8089')
    for (const bad of ['shop.example.com', 'https://a.com/path', 'ftp://a.com', 'https://*.a.com', 'https://u@a.com']) {
      expect(normalizeOrigin(bad)).toBeNull()
    }
    expect(parseOrigins('https://a.com\nhttps://A.com/, https://b.com:8443\n\nnope')).toEqual({
      origins: ['https://a.com', 'https://b.com:8443'],
      invalid: ['nope'],
    })
  })

  it('validates colors and status', () => {
    expect(isValidColor('#0F766E')).toBe(true)
    expect(isValidColor('red')).toBe(false)
    expect(widgetStatus({ disabledAt: null })).toBe('active')
    expect(widgetStatus({ disabledAt: '2026-12-21T00:00:00Z' })).toBe('disabled')
  })
})
