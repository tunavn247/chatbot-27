import type { KnowledgeBase, ProviderConnection, ProviderPreset, ReembedState } from '@/lib/api/types'

/** Giá trị form chọn embedding (chuỗi rỗng = dùng mặc định theo kết nối/preset). */
export interface EmbeddingDraft {
  connectionId: string
  model: string
  dimensions: string
}

export const EMPTY_EMBEDDING: EmbeddingDraft = { connectionId: '', model: '', dimensions: '' }

/** Claude không có API embedding. */
export function embeddingCapable(connections: ProviderConnection[] | undefined): ProviderConnection[] {
  return connections?.filter((c) => c.type !== 'ANTHROPIC') ?? []
}

export function embeddingSuggestions(connection: ProviderConnection | undefined, presets: ProviderPreset[] | undefined) {
  return presets?.find((p) => p.id === connection?.preset)?.embeddingModels ?? []
}

/** Giá trị thực sẽ gửi: ô trống lấy mặc định của kết nối/preset. */
export function resolveEmbedding(
  draft: EmbeddingDraft,
  usable: ProviderConnection[],
  presets: ProviderPreset[] | undefined,
): EmbeddingDraft {
  const connectionId = draft.connectionId || usable[0]?.id || ''
  const connection = usable.find((c) => c.id === connectionId)
  const suggestions = embeddingSuggestions(connection, presets)
  const model = draft.model || connection?.defaultEmbeddingModel || suggestions[0]?.model || ''
  const dimensions =
    draft.dimensions || String(suggestions.find((m) => m.model === model)?.dimensions ?? suggestions[0]?.dimensions ?? '')
  return { connectionId, model, dimensions }
}

/**
 * CF-23 — khớp KnowledgeBaseEmbeddingService: không đổi gì; chuyển ngay (kho chưa có tài liệu sẵn sàng, hoặc chỉ đổi
 * kết nối cùng model + số chiều); hoặc nhúng lại toàn bộ.
 */
export type EmbeddingChangePlan = 'unchanged' | 'immediate' | 'reembed'

export function embeddingChangePlan(kb: KnowledgeBase, target: EmbeddingDraft): EmbeddingChangePlan {
  const model = target.model.trim()
  const dimensions = Number(target.dimensions)
  const sameSpace = model === kb.embeddingModel && dimensions === kb.embeddingDimensions
  if (sameSpace && target.connectionId === kb.embeddingConnectionId) return 'unchanged'
  if (sameSpace || kb.documents.ready === 0) return 'immediate'
  return 'reembed'
}

export function describeEmbeddingChange(kb: KnowledgeBase, target: EmbeddingDraft): string {
  const label = `${target.model.trim()} · ${target.dimensions} chiều`
  switch (embeddingChangePlan(kb, target)) {
    case 'unchanged':
      return 'Kho đang dùng đúng kết nối, model và số chiều này.'
    case 'immediate':
      return kb.documents.ready === 0
        ? `Kho chưa có tài liệu sẵn sàng — chuyển ngay sang ${label}.`
        : `Cùng model và số chiều — chỉ đổi kết nối, chuyển ngay không cần nhúng lại.`
    case 'reembed':
      return (
        `Nhúng lại ${kb.documents.ready} tài liệu bằng ${label}: gọi lại API embedding (tốn phí, có thể mất vài phút). ` +
        `Trợ lý vẫn dùng model cũ (${kb.embeddingModel}) đến khi xong; trong lúc đó tạm khoá tải lên, xoá và lập chỉ mục lại.`
      )
  }
}

/** Phần trăm tiến độ (0–100). */
export function reembedPercent(state: Pick<ReembedState, 'done' | 'total'>): number {
  if (state.total <= 0) return 0
  return Math.min(100, Math.round((state.done / state.total) * 100))
}

export function describeReembed(state: ReembedState): string {
  const label = `${state.embeddingModel} · ${state.embeddingDimensions} chiều`
  if (state.status === 'FAILED') {
    return `Nhúng lại sang ${label} thất bại${state.error ? `: ${state.error}` : ''}. Kho vẫn dùng model cũ.`
  }
  return `Đang nhúng lại sang ${label} — ${state.done}/${state.total} tài liệu (${reembedPercent(state)}%).`
}
