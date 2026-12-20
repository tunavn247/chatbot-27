import { describe, expect, it } from 'vitest'
import type { ModelPrice } from './api/types'
import {
  addDays,
  axisTicks,
  costIn,
  formatCost,
  formatCosts,
  formatNumber,
  formatShortDate,
  labelIndexes,
  parseTokenLimit,
  quotaLevel,
  quotaPercent,
  localDate,
  niceMax,
  parsePrice,
  periodRange,
  priceSuggestions,
} from './usage'

// Intl vi-VN dùng khoảng trắng không ngắt (U+00A0) trước ký hiệu tiền.
const plain = (s: string) => s.replace(/\s/g, ' ')

describe('periodRange', () => {
  // 2026-03-10 18:00 UTC = 2026-03-11 01:00 giờ VN
  const now = new Date('2026-03-10T18:00:00Z')

  it('ends today in the given time zone', () => {
    expect(localDate(now, 'UTC')).toBe('2026-03-10')
    expect(localDate(now, 'Asia/Ho_Chi_Minh')).toBe('2026-03-11')
    expect(periodRange('7d', now, 'Asia/Ho_Chi_Minh')).toEqual({
      from: '2026-03-05',
      to: '2026-03-11',
      tz: 'Asia/Ho_Chi_Minh',
    })
  })

  it('covers N days inclusive and the current month', () => {
    expect(periodRange('30d', now, 'UTC')).toMatchObject({ from: '2026-02-09', to: '2026-03-10' })
    expect(periodRange('90d', now, 'UTC').from).toBe('2025-12-11')
    expect(periodRange('month', now, 'UTC')).toMatchObject({ from: '2026-03-01', to: '2026-03-10' })
  })

  it('adds days across month and leap-year boundaries', () => {
    expect(addDays('2024-02-28', 1)).toBe('2024-02-29')
    expect(addDays('2026-03-01', -1)).toBe('2026-02-28')
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01')
  })
})

describe('formatting', () => {
  it('formats numbers and dates the Vietnamese way', () => {
    expect(formatNumber(1_234_567)).toBe('1.234.567')
    expect(formatShortDate('2026-03-05')).toBe('05/03')
  })

  it('formats costs per currency, keeping tiny amounts visible', () => {
    expect(plain(formatCost(12.5, 'USD'))).toBe('12,50 US$')
    expect(plain(formatCost(0.00012, 'USD'))).toBe('0,00012 US$')
    expect(plain(formatCost(2500, 'VND'))).toBe('2.500 ₫')
    expect(plain(formatCost(1.5, 'ABC'))).toContain('1,5')
    expect(plain(formatCosts([]))).toBe('—')
    expect(plain(formatCosts([
      { currency: 'USD', amount: 1 },
      { currency: 'VND', amount: 2500 },
    ]))).toBe('1,00 US$ + 2.500 ₫')
  })

  it('reads the amount of one currency', () => {
    expect(costIn([{ currency: 'USD', amount: 0.5 }], 'USD')).toBe(0.5)
    expect(costIn([{ currency: 'USD', amount: 0.5 }], 'VND')).toBe(0)
  })
})

describe('chart scale', () => {
  it('rounds the axis up to a nice number', () => {
    expect(niceMax(0)).toBe(1)
    expect(niceMax(7)).toBe(10)
    expect(niceMax(1_800)).toBe(2_000)
    expect(niceMax(2_100)).toBe(2_500)
    expect(niceMax(0.0042)).toBeCloseTo(0.005)
    expect(axisTicks(1_800)).toEqual([0, 500, 1_000, 1_500, 2_000])
  })

  it('thins x-axis labels', () => {
    expect(labelIndexes(7)).toEqual([0, 1, 2, 3, 4, 5, 6])
    expect(labelIndexes(30)).toEqual([0, 4, 8, 12, 16, 20, 24, 28])
    expect(labelIndexes(0)).toEqual([])
  })
})

describe('prices', () => {
  it('parses prices per million tokens', () => {
    expect(parsePrice('2.5')).toEqual({ value: 2.5 })
    expect(parsePrice(' 0,15 ')).toEqual({ value: 0.15 })
    expect(parsePrice('0')).toEqual({ value: 0 })
    expect(parsePrice('-1')).toHaveProperty('error')
    expect(parsePrice('abc')).toHaveProperty('error')
    expect(parsePrice('0.0000001')).toHaveProperty('error')
    expect(parsePrice('1000001')).toHaveProperty('error')
  })

  it('suggests used-but-unpriced models first, then catalog models', () => {
    const prices = [{ model: 'gpt-x' } as ModelPrice]
    expect(priceSuggestions(['unpriced', 'gpt-x'], prices, ['gpt-x', 'claude', 'unpriced'])).toEqual([
      'unpriced',
      'claude',
    ])
  })
})

describe('CF-16 hạn mức token', () => {
  it('parseTokenLimit chấp nhận dấu phân tách hàng nghìn và kiểm tra giới hạn', () => {
    expect(parseTokenLimit('5.000.000')).toEqual({ value: 5_000_000 })
    expect(parseTokenLimit(' 1,000 000 ')).toEqual({ value: 1_000_000 })
    expect(parseTokenLimit('1000000000000')).toEqual({ value: 1_000_000_000_000 })
    expect(parseTokenLimit('1000000000001')).toEqual({ error: 'Tối đa 1.000.000.000.000 token' })
    expect(parseTokenLimit('0')).toEqual({ error: 'Tối thiểu 1 token' })
    expect('error' in parseTokenLimit('-5')).toBe(true)
    expect('error' in parseTokenLimit('2.5tr')).toBe(true)
    expect('error' in parseTokenLimit('')).toBe(true)
  })

  it('quotaPercent làm tròn xuống và chặn ở 100', () => {
    expect(quotaPercent(0, 100)).toBe(0)
    expect(quotaPercent(999, 1000)).toBe(99)
    expect(quotaPercent(1000, 1000)).toBe(100)
    expect(quotaPercent(5000, 1000)).toBe(100)
  })

  it('quotaLevel: vàng từ 80 %, đỏ khi chạm hạn mức', () => {
    expect(quotaLevel(79, 100)).toBe('ok')
    expect(quotaLevel(80, 100)).toBe('warning')
    expect(quotaLevel(99, 100)).toBe('warning')
    expect(quotaLevel(100, 100)).toBe('exceeded')
  })
})
