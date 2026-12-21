import { describe, expect, it } from 'vitest'
import { VisitorStore } from './storage'

describe('VisitorStore', () => {
  it('keeps state per widget key and survives reloads', () => {
    localStorage.clear()
    const a = new VisitorStore('tcbw_a')
    a.save({ token: 'tcbv_1' })
    a.save({ conversationId: 'c1' })
    expect(new VisitorStore('tcbw_a').load()).toEqual({ token: 'tcbv_1', conversationId: 'c1' })
    expect(new VisitorStore('tcbw_b').load()).toEqual({ token: null, conversationId: null })
  })

  it('tolerates corrupt or blocked storage', () => {
    localStorage.setItem('tuna-chat-widget:tcbw_x', '{not json')
    expect(new VisitorStore('tcbw_x').load()).toEqual({ token: null, conversationId: null })
    const blocked = {
      getItem: () => {
        throw new Error('blocked')
      },
      setItem: () => {
        throw new Error('blocked')
      },
    } as unknown as Storage
    const store = new VisitorStore('tcbw_y', blocked)
    store.save({ token: 't' })
    expect(store.load()).toEqual({ token: 't', conversationId: null })
  })
})
