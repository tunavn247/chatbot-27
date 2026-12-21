import { useQuery } from '@tanstack/react-query'
import { assistantApi, knowledgeApi, providerApi } from './api/endpoints'

export const queryKeys = {
  catalog: ['provider-catalog'] as const,
  connections: ['provider-connections'] as const,
  knowledgeBases: ['knowledge-bases'] as const,
  knowledgeBase: (id: string) => ['knowledge-bases', id] as const,
  documents: (kbId: string) => ['knowledge-bases', kbId, 'documents'] as const,
  // CF-24: cùng tiền tố kho → làm mới danh sách tài liệu (invalidate 'knowledge-bases') cũng làm mới gợi ý.
  documentFacets: (kbId: string) => ['knowledge-bases', kbId, 'document-facets'] as const,
  chunks: (documentId: string, offset: number) => ['documents', documentId, 'chunks', offset] as const,
  assistants: ['assistants'] as const,
  conversations: ['conversations'] as const,
  // Cùng tiền tố 'conversations' → invalidate danh sách cũng làm mới kết quả tìm kiếm.
  conversationSearch: (assistantId: string, q: string) => ['conversations', 'search', assistantId, q] as const,
  messages: (conversationId: string) => ['conversations', conversationId, 'messages'] as const,
  trace: (messageId: string) => ['messages', messageId, 'trace'] as const,
  workspaces: ['workspaces'] as const,
  members: ['workspace', 'members'] as const,
  invitations: ['workspace', 'invitations'] as const,
  // Không chứa token mời (tránh lộ qua cache/devtools).
  invitationPreview: ['invitation-preview'] as const,
  // CF-15: cùng tiền tố 'usage' → lưu giá xong invalidate cả số liệu chi phí.
  usageSummary: (from: string, to: string, tz: string) => ['usage', 'summary', from, to, tz] as const,
  usageDaily: (from: string, to: string, tz: string) => ['usage', 'daily', from, to, tz] as const,
  usageBreakdown: (by: string, from: string, to: string, tz: string) => ['usage', 'breakdown', by, from, to, tz] as const,
  modelPrices: ['usage', 'prices'] as const,
  tokenQuota: ['usage', 'quota'] as const,
  auditEvents: (category: string, actorId: string) => ['audit-events', category, actorId] as const,
  apiKeys: ['api-keys'] as const,
  widgets: ['widgets'] as const,
  promptVersions: (assistantId: string) => ['prompt-versions', assistantId] as const,
  promptVersionStats: (assistantId: string) => ['prompt-versions', assistantId, 'stats'] as const,
}

export const useCatalog = () =>
  useQuery({ queryKey: queryKeys.catalog, queryFn: providerApi.catalog, staleTime: Number.POSITIVE_INFINITY })

export const useConnections = () => useQuery({ queryKey: queryKeys.connections, queryFn: providerApi.list })

export const useKnowledgeBases = () => useQuery({ queryKey: queryKeys.knowledgeBases, queryFn: knowledgeApi.list })

export const useAssistants = () => useQuery({ queryKey: queryKeys.assistants, queryFn: assistantApi.list })
