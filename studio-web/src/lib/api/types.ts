// DTO khớp platform-api (camelCase). Spec: chatbot-docs/architecture/07-api-contracts.md

export type ProviderType = 'OPENAI_COMPATIBLE' | 'ANTHROPIC' | 'MOCK'

export interface UserInfo {
  id: string
  email: string
  displayName: string
}

export interface WorkspaceInfo {
  id: string
  name: string | null
}

export interface AuthResponse {
  accessToken: string
  expiresIn: number
  user: UserInfo
  workspace: WorkspaceInfo
  role: string
}

export interface Profile {
  user: UserInfo
  workspace: WorkspaceInfo
  role: string
}

// CF-01 — thành viên & lời mời
export interface WorkspaceSummary {
  id: string
  name: string
  role: string
}

export interface Member {
  userId: string
  email: string
  displayName: string
  role: string
  joinedAt: string
}

export type InvitationStatus = 'PENDING' | 'ACCEPTED' | 'REVOKED' | 'EXPIRED'

export interface Invitation {
  id: string
  email: string
  role: string
  status: InvitationStatus
  expiresAt: string
  createdAt: string
}

export interface CreatedInvitation {
  invitation: Invitation
  inviteUrl: string
  emailSent: boolean
}

export interface InvitationPreview {
  workspaceName: string
  email: string
  role: string
  invitedBy: string | null
  expiresAt: string
  status: InvitationStatus
}

export interface AcceptedInvitation {
  workspaceId: string
  workspaceName: string
  role: string
}

export interface EmbeddingModelPreset {
  model: string
  dimensions: number
}

export interface ProviderPreset {
  id: string
  name: string
  type: ProviderType
  baseUrl: string | null
  requiresApiKey: boolean
  capabilities: string[]
  chatModels: string[]
  embeddingModels: EmbeddingModelPreset[]
  rerankModels: string[]
  notes: string | null
  docsUrl: string | null
}

export interface ProviderConnection {
  id: string
  name: string
  preset: string
  type: ProviderType
  baseUrl: string | null
  hasApiKey: boolean
  apiKeyHint: string | null
  defaultChatModel: string | null
  defaultEmbeddingModel: string | null
  extraHeaderNames: string[]
  createdAt: string
  updatedAt: string
}

export interface ProviderConnectionInput {
  name: string
  preset: string
  type: ProviderType
  baseUrl: string | null
  apiKey: string | null
  clearApiKey?: boolean
  defaultChatModel: string | null
  defaultEmbeddingModel: string | null
  extraHeaders: Record<string, string> | null
}

export interface ProviderTestResult {
  ok: boolean
  latencyMs: number
  message: string
}

export interface DocumentStats {
  total: number
  ready: number
  processing: number
  failed: number
}

export interface KnowledgeBase {
  id: string
  name: string
  description: string | null
  embeddingConnectionId: string
  embeddingModel: string
  embeddingDimensions: number
  chunkSize: number
  chunkOverlap: number
  documents: DocumentStats
  /** CF-23: lần đổi embedding đang chờ (null = không có). */
  reembed: ReembedState | null
  createdAt: string
  updatedAt: string
}

/** CF-23: RUNNING = đang nhúng lại (kho vẫn dùng model cũ, khoá thay đổi nội dung); FAILED = lỗi, thử lại hoặc huỷ. */
export type ReembedStatus = 'RUNNING' | 'FAILED'

export interface ReembedState {
  status: ReembedStatus
  embeddingConnectionId: string
  embeddingModel: string
  embeddingDimensions: number
  done: number
  total: number
  error: string | null
  startedAt: string | null
  updatedAt: string | null
}

export interface EmbeddingChangeInput {
  embeddingConnectionId: string
  embeddingModel: string
  embeddingDimensions: number
}

export interface KnowledgeBaseInput {
  name: string
  description: string | null
  embeddingConnectionId: string
  embeddingModel: string
  embeddingDimensions: number
  chunkSize?: number
  chunkOverlap?: number
}

export type DocumentStatus = 'QUEUED' | 'PROCESSING' | 'READY' | 'FAILED'

export interface KnowledgeDocument {
  id: string
  knowledgeBaseId: string
  filename: string
  contentType: string | null
  sizeBytes: number
  status: DocumentStatus
  chunkCount: number
  error: string | null
  ingestedAt: string | null
  createdAt: string
  updatedAt: string
  /** CF-24: loại văn bản (giữ cách viết hiển thị) — null = chưa phân loại. */
  docType: string | null
  /** CF-24: tag đã chuẩn hoá (lowercase, bỏ trùng). */
  tags: string[]
  /** CF-24: ngày hiệu lực `YYYY-MM-DD` (tính cả hai đầu) — null = không giới hạn phía đó. */
  effectiveFrom: string | null
  effectiveTo: string | null
}

/** CF-24: PUT /documents/{id}/metadata ghi đè toàn bộ — thiếu/null = xoá. */
export interface DocumentMetadataInput {
  docType: string | null
  tags: string[]
  effectiveFrom: string | null
  effectiveTo: string | null
}

/** CF-24: giá trị đang dùng trong một kho (gợi ý cho ô nhập). */
export interface DocumentFacets {
  docTypes: string[]
  tags: string[]
}

/** CF-24: bộ lọc tài liệu của trợ lý — tags/docTypes any-of (AND giữa hai nhóm); rỗng + false = không lọc. */
export interface DocumentFilter {
  tags: string[]
  docTypes: string[]
  effectiveOnly: boolean
}

export type AnswerMode = 'STRICT' | 'BALANCED'

export interface AssistantInput {
  name: string
  description: string | null
  systemPrompt: string
  chatConnectionId: string
  chatModel: string
  temperature: number | null
  maxTokens: number
  reasoningEffort: string | null
  answerMode: AnswerMode
  fallbackMessage: string | null
  knowledgeBaseIds: string[]
  topK: number
  scoreThreshold: number
  neighborWindow: number
  rerankConnectionId: string | null
  rerankModel: string | null
  /** CF-13: provider dự phòng khi provider chính lỗi/không phản hồi (cả hai cùng null hoặc cùng có giá trị). */
  backupConnectionId: string | null
  backupChatModel: string | null
  /** CF-24: null = bỏ lọc (PUT ghi đè — luôn gửi giá trị hiện tại để không xoá mất bộ lọc). */
  documentFilter: DocumentFilter | null
}

export interface Assistant extends AssistantInput {
  id: string
  fallbackMessage: string
  /** Luôn là object (danh sách rỗng + false = không lọc). */
  documentFilter: DocumentFilter
  createdAt: string
  updatedAt: string
}

export interface Conversation {
  id: string
  assistantId: string
  title: string
  createdAt: string
  updatedAt: string
}

/** CF-14: định dạng tệp xuất hội thoại. */
export type ConversationExportFormat = 'markdown' | 'json'

export interface Source {
  index: number
  chunkId: string
  documentId: string
  documentName: string
  page: number | null
  heading: string | null
  snippet: string
  score: number
}

export type MessageStatus = 'COMPLETED' | 'FALLBACK' | 'FAILED' | 'CANCELLED'

export interface ChatMessage {
  id: string
  role: 'USER' | 'ASSISTANT'
  content: string
  status: MessageStatus
  sources: Source[]
  citations: number[]
  model: string | null
  inputTokens: number | null
  outputTokens: number | null
  latencyMs: number | null
  feedback: 'UP' | 'DOWN' | null
  createdAt: string
}

/** CF-28: chunk đã lập chỉ mục của một tài liệu. */
export interface DocumentChunk {
  ordinal: number
  content: string
  contextHeader: string
  headingPath: string | null
  page: number | null
  tokenCount: number
  overlapChars: number
  /** CF-41: kết quả quét prompt injection lúc ingest. */
  injectionStatus: InjectionStatus
  injectionRules: string[]
}

export type InjectionStatus = 'clean' | 'injection_risk' | 'blocked' | 'unscanned'

export interface ChunkPage {
  total: number
  chunks: DocumentChunk[]
  /** CF-41: số đoạn bị chặn của cả tài liệu. */
  blockedCount: number
}

/** CF-27: kết quả lập chỉ mục lại hàng loạt (skipped: đang chờ/đang xử lý). */
export interface ReindexResult {
  queued: number
  skipped: number
}

/** CF-34: trace từng bước của chat run (do knowledge-engine tạo). */
export interface TraceCandidate {
  rank: number
  documentId: string
  documentName: string
  ordinal: number
  page: number | null
  score: number
  dense: number | null
  selected: boolean
  preview: string
}

export interface TraceStep {
  name: string
  ms: number
  topCandidates?: TraceCandidate[]
  [detail: string]: unknown
}

export interface RunTrace {
  version: number
  steps: TraceStep[]
}

// ---------------------------------------------------------------- CF-15: usage & chi phí

/** Số tiền theo một đơn vị tiền (backend làm tròn 6 chữ số thập phân). */
export interface CostAmount {
  currency: string
  amount: number
}

/** Khoảng ngày `[from, to]` (bao gồm, `yyyy-MM-dd`) theo múi giờ IANA. */
export interface UsageRange {
  from: string
  to: string
  tz: string
}

export interface UsageSummary {
  from: string
  to: string
  timeZone: string
  assistantMessages: number
  inputTokens: number
  outputTokens: number
  costs: CostAmount[]
  /** Model có token nhưng chưa có giá — không tính vào chi phí. */
  unpricedModels: string[]
}

export interface DailyUsage {
  date: string
  assistantMessages: number
  inputTokens: number
  outputTokens: number
  costs: CostAmount[]
}

export interface UsageDaily {
  from: string
  to: string
  timeZone: string
  days: DailyUsage[]
}

export type UsageDimension = 'model' | 'assistant' | 'user'

export interface UsageBreakdownItem {
  key: string
  label: string
  /** Email khi phân tích theo thành viên. */
  detail: string | null
  assistantMessages: number
  inputTokens: number
  outputTokens: number
  costs: CostAmount[]
  unpricedModels: string[]
}

export interface UsageBreakdown {
  by: UsageDimension
  from: string
  to: string
  timeZone: string
  items: UsageBreakdownItem[]
}

/** Giá theo một triệu token, do quản trị viên nhập. */
export interface ModelPrice {
  model: string
  inputPerMtok: number
  outputPerMtok: number
  currency: string
  updatedAt: string
}

/** CF-45: một bản ghi nhật ký thao tác quản trị. `actor` null = hệ thống. */
export interface AuditEvent {
  id: string
  createdAt: string
  actor: { id: string | null; email: string | null } | null
  action: string
  targetType: string | null
  targetId: string | null
  targetLabel: string | null
  details: Record<string, unknown>
  ip: string | null
}

export interface AuditPage {
  items: AuditEvent[]
  nextCursor: string | null
}

export interface AuditQuery {
  category?: string
  actorId?: string
  before?: string
  limit?: number
}

/** CF-16: hạn mức token tháng hiện tại (UTC). `monthlyTokenLimit`/`remainingTokens` null = không giới hạn. */
export interface TokenQuota {
  period: string
  periodStart: string
  resetsAt: string
  monthlyTokenLimit: number | null
  assistantMessages: number
  inputTokens: number
  outputTokens: number
  usedTokens: number
  remainingTokens: number | null
  exceeded: boolean
}

export interface ModelPriceInput {
  model: string
  inputPerMtok: number
  outputPerMtok: number
  currency: string
}

/** CF-60: khoá API cho tích hợp — danh sách không bao giờ chứa bí mật. */
export interface ApiKey {
  id: string
  name: string
  prefix: string
  assistantId: string
  assistantName: string | null
  createdAt: string
  lastUsedAt: string | null
  revokedAt: string | null
  createdBy: string | null
}

/** `secret` chỉ có trong response tạo khoá. */
export interface CreatedApiKey {
  apiKey: ApiKey
  secret: string
}

export interface ApiKeyInput {
  name: string
  assistantId: string
}

/** CF-37: phiên bản system prompt (mới nhất trước) + thử nghiệm A/B. */
export interface PromptVersion {
  id: string
  version: number
  systemPrompt: string
  createdAt: string
  createdBy: string | null
  current: boolean
}

export interface PromptExperiment {
  versionId: string
  version: number
  /** % hội thoại mới nhận phiên bản B (1–99). */
  percent: number
}

export interface PromptHistory {
  currentVersionId: string | null
  experiment: PromptExperiment | null
  versions: PromptVersion[]
}

export interface PromptVersionStats {
  versionId: string
  version: number
  current: boolean
  experiment: boolean
  replies: number
  thumbsUp: number
  thumbsDown: number
  fallbacks: number
  failures: number
  inputTokens: number
  outputTokens: number
}

/** CF-61: widget chat nhúng web — khoá công khai (không bí mật) + origin được phép. */
export interface ChatWidget {
  id: string
  name: string
  assistantId: string
  assistantName: string | null
  publicKey: string
  allowedOrigins: string[]
  title: string | null
  welcomeMessage: string | null
  color: string
  createdAt: string
  createdBy: string | null
  disabledAt: string | null
}

export interface ChatWidgetInput {
  name: string
  assistantId: string
  allowedOrigins: string[]
  title?: string | null
  welcomeMessage?: string | null
  color?: string | null
}
