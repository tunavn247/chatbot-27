import { describe, expect, it } from 'vitest'
import { actionLabel, actionTone, describeDetails } from './audit'

describe('CF-45 nhật ký', () => {
  it('nhãn hành động và hành động lạ', () => {
    expect(actionLabel('assistant.updated')).toBe('Sửa trợ lý')
    expect(actionLabel('future.thing')).toBe('future.thing')
    expect(actionTone('provider.deleted')).toBe('red')
    expect(actionTone('document.uploaded')).toBe('green')
    expect(actionTone('auth.login')).toBe('gray')
  })

  it('mô tả trường đã đổi và API key mà không cần giá trị', () => {
    expect(
      describeDetails({ action: 'provider.updated', details: { changed: ['name', 'baseUrl'], apiKeyChanged: true } }),
    ).toBe('đổi tên, base URL · thay API key')
    expect(describeDetails({ action: 'assistant.updated', details: { changed: ['systemPrompt', 'lạ'] } })).toBe(
      'đổi system prompt, lạ',
    )
    expect(describeDetails({ action: 'provider.updated', details: { changed: [], apiKeyChanged: false } })).toBe('')
  })

  it('widget nhúng (CF-61)', () => {
    expect(actionLabel('widget.disabled')).toBe('Tắt widget')
    expect(actionTone('widget.disabled')).toBe('red')
    expect(describeDetails({ action: 'widget.created', details: { origins: ['https://a.vn', 'https://b.vn'] } })).toBe(
      'nhúng ở https://a.vn, https://b.vn',
    )
    expect(describeDetails({ action: 'widget.updated', details: { changed: ['allowedOrigins', 'color'] } })).toBe(
      'đổi origin được phép, màu',
    )
  })

  it('phiên bản prompt và thử nghiệm A/B (CF-37)', () => {
    expect(actionLabel('assistant.experiment_started')).toBe('Thử nghiệm A/B')
    expect(describeDetails({ action: 'assistant.prompt_restored', details: { fromVersion: 3, toVersion: 1 } })).toBe('v3 → v1')
    expect(
      describeDetails({ action: 'assistant.experiment_started', details: { versionA: 2, versionB: 3, percent: 20 } }),
    ).toBe('A v2 · B v3 nhận 20% hội thoại mới')
    expect(describeDetails({ action: 'assistant.experiment_ended', details: { versionB: 3, adopted: true } })).toBe('chọn B v3')
    expect(describeDetails({ action: 'assistant.experiment_ended', details: { versionB: 3, adopted: false } })).toBe(
      'giữ A (bỏ v3)',
    )
  })

  it('vai trò, hạn mức, giá, embedding', () => {
    expect(describeDetails({ action: 'member.role_changed', details: { from: 'MEMBER', to: 'ADMIN' } })).toBe(
      'Thành viên → Quản trị viên',
    )
    expect(describeDetails({ action: 'usage.quota_set', details: { from: null, to: 5000000 } })).toBe(
      'không giới hạn → 5.000.000 token',
    )
    expect(
      describeDetails({
        action: 'usage.price_set',
        details: { model: 'gpt-4o-mini', inputPerMtok: '0.150000', outputPerMtok: '0.600000', currency: 'USD' },
      }),
    ).toBe('gpt-4o-mini: vào 0.150000 · ra 0.600000 USD / 1 triệu token')
    expect(
      describeDetails({
        action: 'knowledge_base.embedding_changed',
        details: { fromModel: 'a', fromDimensions: 256, toModel: 'b', toDimensions: 1024, reembedDocuments: 12 },
      }),
    ).toBe('a (256) → b (1024) · nhúng lại 12 tài liệu')
  })

  it('phân loại tài liệu', () => {
    expect(
      describeDetails({
        action: 'document.metadata_updated',
        details: { docType: 'Quy chế', tags: ['nhân sự'], effectiveFrom: '2026-01-01', effectiveTo: null },
      }),
    ).toBe('loại: Quy chế · tag: nhân sự · hiệu lực 2026-01-01 – …')
    expect(describeDetails({ action: 'document.metadata_updated', details: { tags: [] } })).toBe('xoá phân loại')
  })
})
