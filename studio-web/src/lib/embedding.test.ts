import { describe, expect, it } from 'vitest'
import type { KnowledgeBase, ProviderConnection, ProviderPreset, ReembedState } from '@/lib/api/types'
import {
  describeEmbeddingChange,
  describeReembed,
  embeddingCapable,
  embeddingChangePlan,
  reembedPercent,
  resolveEmbedding,
} from './embedding'

const connection = (id: string, type: ProviderConnection['type'], preset = 'openai'): ProviderConnection => ({
  id,
  name: id,
  preset,
  type,
  baseUrl: null,
  hasApiKey: true,
  apiKeyHint: null,
  defaultChatModel: null,
  defaultEmbeddingModel: null,
  extraHeaderNames: [],
  createdAt: '',
  updatedAt: '',
})

const presets = [
  { id: 'openai', embeddingModels: [{ model: 'text-embedding-3-small', dimensions: 1536 }, { model: 'text-embedding-3-large', dimensions: 3072 }] },
] as unknown as ProviderPreset[]

const kb = (ready: number): KnowledgeBase => ({
  id: 'kb',
  name: 'KB',
  description: null,
  embeddingConnectionId: 'a',
  embeddingModel: 'text-embedding-3-small',
  embeddingDimensions: 1536,
  chunkSize: 500,
  chunkOverlap: 60,
  documents: { total: ready, ready, processing: 0, failed: 0 },
  reembed: null,
  createdAt: '',
  updatedAt: '',
})

const running: ReembedState = {
  status: 'RUNNING',
  embeddingConnectionId: 'b',
  embeddingModel: 'text-embedding-3-large',
  embeddingDimensions: 3072,
  done: 1,
  total: 3,
  error: null,
  startedAt: null,
  updatedAt: null,
}

describe('embedding helpers (CF-23)', () => {
  it('hides Anthropic connections and fills defaults from the preset', () => {
    const usable = embeddingCapable([connection('claude', 'ANTHROPIC', 'anthropic'), connection('a', 'OPENAI_COMPATIBLE')])
    expect(usable.map((c) => c.id)).toEqual(['a'])
    expect(resolveEmbedding({ connectionId: '', model: '', dimensions: '' }, usable, presets)).toEqual({
      connectionId: 'a',
      model: 'text-embedding-3-small',
      dimensions: '1536',
    })
    expect(resolveEmbedding({ connectionId: 'a', model: 'text-embedding-3-large', dimensions: '' }, usable, presets).dimensions).toBe('3072')
  })

  it('plans unchanged / immediate / reembed like the backend', () => {
    const same = { connectionId: 'a', model: 'text-embedding-3-small', dimensions: '1536' }
    const other = { connectionId: 'a', model: 'text-embedding-3-large', dimensions: '3072' }
    expect(embeddingChangePlan(kb(3), same)).toBe('unchanged')
    expect(embeddingChangePlan(kb(3), { ...same, connectionId: 'b' })).toBe('immediate')
    expect(embeddingChangePlan(kb(0), other)).toBe('immediate')
    expect(embeddingChangePlan(kb(3), other)).toBe('reembed')
    expect(describeEmbeddingChange(kb(3), other)).toContain('Nhúng lại 3 tài liệu')
    expect(describeEmbeddingChange(kb(3), other)).toContain('vẫn dùng model cũ (text-embedding-3-small)')
    expect(describeEmbeddingChange(kb(0), other)).toContain('chuyển ngay')
  })

  it('describes progress and failure', () => {
    expect(reembedPercent(running)).toBe(33)
    expect(reembedPercent({ done: 0, total: 0 })).toBe(0)
    expect(describeReembed(running)).toBe('Đang nhúng lại sang text-embedding-3-large · 3072 chiều — 1/3 tài liệu (33%).')
    expect(describeReembed({ ...running, status: 'FAILED', error: 'Sai API key' })).toContain('thất bại: Sai API key')
  })
})
