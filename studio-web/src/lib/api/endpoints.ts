import { filenameFromContentDisposition } from '../download'
import { api, apiFetch } from './client'
import type {
  AcceptedInvitation,
  CreatedInvitation,
  Invitation,
  InvitationPreview,
  Member,
  WorkspaceSummary,
  ChunkPage,
  ReindexResult,
  RunTrace,
  Assistant,
  AssistantInput,
  AuthResponse,
  ChatMessage,
  Conversation,
  ConversationExportFormat,
  DocumentFacets,
  DocumentMetadataInput,
  EmbeddingChangeInput,
  KnowledgeBase,
  KnowledgeBaseInput,
  KnowledgeDocument,
  Profile,
  ProviderConnection,
  ProviderConnectionInput,
  ProviderPreset,
  ProviderTestResult,
  ModelPrice,
  ModelPriceInput,
  TokenQuota,
  AuditPage,
  ApiKey,
  ApiKeyInput,
  CreatedApiKey,
  AuditQuery,
  UsageBreakdown,
  UsageDaily,
  UsageDimension,
  UsageRange,
  UsageSummary,
  PromptHistory,
  ChatWidget,
  ChatWidgetInput,
  PromptVersionStats,
} from './types'

const V1 = '/api/v1'

export const authApi = {
  login: (email: string, password: string) =>
    api<AuthResponse>(`${V1}/auth/login`, { body: { email, password }, skipRefresh: true }),
  register: (email: string, password: string, displayName: string) =>
    api<AuthResponse>(`${V1}/auth/register`, { body: { email, password, displayName }, skipRefresh: true }),
  logout: () => api<void>(`${V1}/auth/logout`, { method: 'POST', skipRefresh: true }),
  me: () => api<Profile>(`${V1}/me`),
  workspaces: () => api<WorkspaceSummary[]>(`${V1}/workspaces`),
  switchWorkspace: (workspaceId: string) =>
    api<AuthResponse>(`${V1}/auth/switch-workspace`, { body: { workspaceId } }),
  // CF-03 — đổi mật khẩu trả phiên mới (mọi phiên khác bị thu hồi); quên/đặt lại không cần đăng nhập.
  changePassword: (currentPassword: string, newPassword: string) =>
    api<AuthResponse>(`${V1}/auth/change-password`, { body: { currentPassword, newPassword } }),
  forgotPassword: (email: string) =>
    api<void>(`${V1}/auth/password/forgot`, { body: { email }, skipRefresh: true }),
  resetPassword: (token: string, newPassword: string) =>
    api<void>(`${V1}/auth/password/reset`, { body: { token, newPassword }, skipRefresh: true }),
}

/** CF-01: quản trị thành viên workspace hiện tại (OWNER/ADMIN) + chấp nhận lời mời (mọi vai trò). */
export const teamApi = {
  members: () => api<Member[]>(`${V1}/workspace/members`),
  changeRole: (userId: string, role: string) =>
    api<void>(`${V1}/workspace/members/${userId}`, { method: 'PUT', body: { role } }),
  removeMember: (userId: string) => api<void>(`${V1}/workspace/members/${userId}`, { method: 'DELETE' }),
  invitations: () => api<Invitation[]>(`${V1}/workspace/invitations`),
  invite: (email: string, role: string) =>
    api<CreatedInvitation>(`${V1}/workspace/invitations`, { body: { email, role } }),
  revokeInvitation: (id: string) => api<void>(`${V1}/workspace/invitations/${id}`, { method: 'DELETE' }),
  // Token đi trong body (không lên URL → không vào log).
  preview: (token: string) => api<InvitationPreview>(`${V1}/invitations/preview`, { body: { token } }),
  accept: (token: string) => api<AcceptedInvitation>(`${V1}/invitations/accept`, { body: { token } }),
}

export const providerApi = {
  catalog: () => api<{ presets: ProviderPreset[] }>(`${V1}/provider-catalog`).then((r) => r.presets),
  list: () => api<ProviderConnection[]>(`${V1}/provider-connections`),
  create: (input: ProviderConnectionInput) => api<ProviderConnection>(`${V1}/provider-connections`, { body: input }),
  update: (id: string, input: ProviderConnectionInput) =>
    api<ProviderConnection>(`${V1}/provider-connections/${id}`, { method: 'PUT', body: input }),
  remove: (id: string) => api<void>(`${V1}/provider-connections/${id}`, { method: 'DELETE' }),
  test: (id: string, kind: 'chat' | 'embedding', model: string, dimensions?: number) =>
    api<ProviderTestResult>(`${V1}/provider-connections/${id}/test`, { body: { kind, model, dimensions } }),
  models: (id: string) => api<{ models: string[] }>(`${V1}/provider-connections/${id}/models`).then((r) => r.models),
}

export const knowledgeApi = {
  list: () => api<KnowledgeBase[]>(`${V1}/knowledge-bases`),
  get: (id: string) => api<KnowledgeBase>(`${V1}/knowledge-bases/${id}`),
  create: (input: KnowledgeBaseInput) => api<KnowledgeBase>(`${V1}/knowledge-bases`, { body: input }),
  update: (id: string, name: string, description: string | null) =>
    api<KnowledgeBase>(`${V1}/knowledge-bases/${id}`, { method: 'PUT', body: { name, description } }),
  remove: (id: string) => api<void>(`${V1}/knowledge-bases/${id}`, { method: 'DELETE' }),
  documents: (id: string) => api<KnowledgeDocument[]>(`${V1}/knowledge-bases/${id}/documents`),
  upload: (id: string, file: File) => {
    const form = new FormData()
    form.append('file', file)
    return api<KnowledgeDocument>(`${V1}/knowledge-bases/${id}/documents`, { method: 'POST', body: form })
  },
  removeDocument: (id: string) => api<void>(`${V1}/documents/${id}`, { method: 'DELETE' }),
  // CF-24 — ghi đè metadata (null/rỗng = xoá); 409 `reembed_in_progress` khi kho đang nhúng lại.
  updateMetadata: (id: string, input: DocumentMetadataInput) =>
    api<KnowledgeDocument>(`${V1}/documents/${id}/metadata`, { method: 'PUT', body: input }),
  facets: (id: string) => api<DocumentFacets>(`${V1}/knowledge-bases/${id}/document-facets`),
  reindex: (id: string) => api<KnowledgeDocument>(`${V1}/documents/${id}/reindex`, { method: 'POST' }),
  reindexKnowledgeBase: (id: string) => api<ReindexResult>(`${V1}/knowledge-bases/${id}/reindex`, { method: 'POST' }),
  reindexAll: () => api<ReindexResult>(`${V1}/knowledge-bases/reindex`, { method: 'POST' }),
  chunks: (id: string, offset: number, limit: number) =>
    api<ChunkPage>(`${V1}/documents/${id}/chunks?offset=${offset}&limit=${limit}`),
  // CF-23 — đổi model embedding: 200 = chuyển ngay, 202 = đang nhúng lại (xem `reembed`).
  changeEmbedding: (id: string, input: EmbeddingChangeInput) =>
    api<KnowledgeBase>(`${V1}/knowledge-bases/${id}/embedding`, { method: 'PUT', body: input }),
  retryEmbedding: (id: string) => api<KnowledgeBase>(`${V1}/knowledge-bases/${id}/embedding/retry`, { method: 'POST' }),
  cancelEmbedding: (id: string) =>
    api<KnowledgeBase>(`${V1}/knowledge-bases/${id}/embedding/pending`, { method: 'DELETE' }),
}

export const assistantApi = {
  list: () => api<Assistant[]>(`${V1}/assistants`),
  create: (input: AssistantInput) => api<Assistant>(`${V1}/assistants`, { body: input }),
  update: (id: string, input: AssistantInput) => api<Assistant>(`${V1}/assistants/${id}`, { method: 'PUT', body: input }),
  remove: (id: string) => api<void>(`${V1}/assistants/${id}`, { method: 'DELETE' }),
}

/** CF-61: widget chat nhúng web. */
export const widgetApi = {
  list: () => api<ChatWidget[]>(`${V1}/widgets`),
  create: (input: ChatWidgetInput) => api<ChatWidget>(`${V1}/widgets`, { body: input }),
  update: (id: string, input: ChatWidgetInput) => api<ChatWidget>(`${V1}/widgets/${id}`, { method: 'PUT', body: input }),
  disable: (id: string) => api<void>(`${V1}/widgets/${id}`, { method: 'DELETE' }),
}

/** CF-37: lịch sử system prompt + thử nghiệm A/B. */
export const promptVersionApi = {
  history: (assistantId: string) => api<PromptHistory>(`${V1}/assistants/${assistantId}/prompt-versions`),
  stats: (assistantId: string) => api<PromptVersionStats[]>(`${V1}/assistants/${assistantId}/prompt-versions/stats`),
  restore: (assistantId: string, versionId: string) =>
    api<PromptHistory>(`${V1}/assistants/${assistantId}/prompt-versions/${versionId}/restore`, { method: 'POST' }),
  startExperiment: (assistantId: string, versionId: string, percent: number) =>
    api<PromptHistory>(`${V1}/assistants/${assistantId}/experiment`, { method: 'PUT', body: { versionId, percent } }),
  endExperiment: (assistantId: string, adopt: boolean) =>
    api<PromptHistory>(`${V1}/assistants/${assistantId}/experiment?adopt=${adopt}`, { method: 'DELETE' }),
}

export const conversationApi = {
  list: (assistantId?: string) =>
    api<Conversation[]>(`${V1}/conversations${assistantId ? `?assistantId=${encodeURIComponent(assistantId)}` : ''}`),
  /** CF-14: tìm theo tiêu đề hoặc nội dung tin nhắn (phía máy chủ, tối đa 200 ký tự). */
  search: (q: string, assistantId?: string) => {
    const params = new URLSearchParams({ q })
    if (assistantId) params.set('assistantId', assistantId)
    return api<Conversation[]>(`${V1}/conversations?${params}`)
  },
  rename: (id: string, title: string) =>
    api<Conversation>(`${V1}/conversations/${id}`, { method: 'PATCH', body: { title } }),
  /** CF-14: tải tệp xuất (cần Bearer nên không dùng được `<a href>`); thời gian theo múi giờ của trình duyệt. */
  export: async (id: string, format: ConversationExportFormat) => {
    const params = new URLSearchParams({ format, tz: Intl.DateTimeFormat().resolvedOptions().timeZone })
    const response = await apiFetch(`${V1}/conversations/${id}/export?${params}`)
    const fallback = `hoi-thoai.${format === 'markdown' ? 'md' : 'json'}`
    return {
      blob: await response.blob(),
      filename: filenameFromContentDisposition(response.headers.get('Content-Disposition'), fallback),
    }
  },
  messages: (id: string) => api<ChatMessage[]>(`${V1}/conversations/${id}/messages`),
  remove: (id: string) => api<void>(`${V1}/conversations/${id}`, { method: 'DELETE' }),
  feedback: (messageId: string, rating: 'UP' | 'DOWN', comment?: string) =>
    api<void>(`${V1}/messages/${messageId}/feedback`, { body: { rating, comment } }),
  trace: (messageId: string) => api<RunTrace>(`${V1}/messages/${messageId}/trace`),
}

/** CF-45: nhật ký thao tác quản trị (OWNER/ADMIN), mới nhất trước, phân trang con trỏ. */
/** CF-60: khoá API (OWNER/ADMIN). */
export const apiKeyApi = {
  list: () => api<ApiKey[]>(`${V1}/api-keys`),
  create: (input: ApiKeyInput) => api<CreatedApiKey>(`${V1}/api-keys`, { body: input }),
  revoke: (id: string) => api<void>(`${V1}/api-keys/${id}`, { method: 'DELETE' }),
}

export const auditApi = {
  list: (query: AuditQuery) => {
    const params = new URLSearchParams()
    for (const [key, value] of Object.entries(query)) {
      if (value !== undefined && value !== '') params.set(key, String(value))
    }
    return api<AuditPage>(`${V1}/audit-events?${params}`)
  },
}

/** CF-15: usage & chi phí của workspace (OWNER/ADMIN). Tên model đi trong body/query vì có thể chứa "/". */
export const usageApi = {
  summary: (range: UsageRange) => api<UsageSummary>(`${V1}/usage/summary?${new URLSearchParams({ ...range })}`),
  daily: (range: UsageRange) => api<UsageDaily>(`${V1}/usage/daily?${new URLSearchParams({ ...range })}`),
  breakdown: (range: UsageRange, by: UsageDimension, limit = 20) =>
    api<UsageBreakdown>(`${V1}/usage/breakdown?${new URLSearchParams({ ...range, by, limit: String(limit) })}`),
  prices: () => api<ModelPrice[]>(`${V1}/usage/prices`),
  quota: () => api<TokenQuota>(`${V1}/usage/quota`),
  putQuota: (monthlyTokenLimit: number | null) =>
    api<TokenQuota>(`${V1}/usage/quota`, { method: 'PUT', body: { monthlyTokenLimit } }),
  putPrice: (input: ModelPriceInput) => api<ModelPrice>(`${V1}/usage/prices`, { method: 'PUT', body: input }),
  deletePrice: (model: string) =>
    api<void>(`${V1}/usage/prices?${new URLSearchParams({ model })}`, { method: 'DELETE' }),
}
