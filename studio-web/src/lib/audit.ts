import type { AuditEvent } from './api/types'
import { formatNumber } from './usage'

/** CF-45: loại hành động (phần trước dấu chấm) — khớp `AuditLog.CATEGORIES` của platform-api. */
export const AUDIT_CATEGORIES: { key: string; label: string }[] = [
  { key: 'provider', label: 'Nhà cung cấp AI' },
  { key: 'knowledge_base', label: 'Kho tài liệu' },
  { key: 'document', label: 'Tài liệu' },
  { key: 'assistant', label: 'Trợ lý' },
  { key: 'api_key', label: 'Khoá API' },
  { key: 'widget', label: 'Widget nhúng' },
  { key: 'member', label: 'Thành viên' },
  { key: 'invitation', label: 'Lời mời' },
  { key: 'usage', label: 'Bảng giá & hạn mức' },
  { key: 'auth', label: 'Đăng nhập & bảo mật' },
  { key: 'workspace', label: 'Workspace' },
]

const ACTION_LABELS: Record<string, string> = {
  'workspace.created': 'Tạo workspace',
  'auth.login': 'Đăng nhập',
  'auth.workspace_switched': 'Chuyển vào workspace',
  'auth.password_changed': 'Đổi mật khẩu',
  'member.role_changed': 'Đổi vai trò thành viên',
  'member.removed': 'Xoá thành viên',
  'invitation.created': 'Gửi lời mời',
  'invitation.revoked': 'Thu hồi lời mời',
  'invitation.accepted': 'Chấp nhận lời mời',
  'provider.created': 'Thêm nhà cung cấp',
  'provider.updated': 'Sửa nhà cung cấp',
  'provider.deleted': 'Xoá nhà cung cấp',
  'knowledge_base.created': 'Tạo kho tài liệu',
  'knowledge_base.updated': 'Sửa kho tài liệu',
  'knowledge_base.deleted': 'Xoá kho tài liệu',
  'knowledge_base.embedding_changed': 'Đổi model embedding',
  'knowledge_base.reembed_retried': 'Thử lại nhúng lại',
  'knowledge_base.reembed_cancelled': 'Huỷ nhúng lại',
  'knowledge_base.reindexed': 'Lập chỉ mục lại kho',
  'knowledge_base.reindexed_all': 'Lập chỉ mục lại mọi kho',
  'document.uploaded': 'Tải lên tài liệu',
  'document.deleted': 'Xoá tài liệu',
  'document.metadata_updated': 'Sửa phân loại tài liệu',
  'document.reindexed': 'Lập chỉ mục lại tài liệu',
  'assistant.created': 'Tạo trợ lý',
  'assistant.updated': 'Sửa trợ lý',
  'assistant.deleted': 'Xoá trợ lý',
  'assistant.prompt_restored': 'Khôi phục prompt',
  'assistant.experiment_started': 'Thử nghiệm A/B',
  'assistant.experiment_ended': 'Kết thúc A/B',
  'api_key.created': 'Tạo khoá API',
  'api_key.revoked': 'Thu hồi khoá API',
  'widget.created': 'Tạo widget',
  'widget.updated': 'Sửa widget',
  'widget.disabled': 'Tắt widget',
  'usage.price_set': 'Đặt giá model',
  'usage.price_deleted': 'Xoá giá model',
  'usage.quota_set': 'Đổi hạn mức token',
}

/** Hành động lạ (server mới hơn web) ⇒ hiện mã gốc. */
export function actionLabel(action: string): string {
  return ACTION_LABELS[action] ?? action
}

export type ActionTone = 'red' | 'green' | 'gray'

export function actionTone(action: string): ActionTone {
  const verb = action.split('.')[1] ?? ''
  if (verb === 'deleted' || verb === 'removed' || verb === 'revoked' || verb === 'disabled') return 'red'
  if (verb === 'created' || verb === 'uploaded' || verb === 'accepted') return 'green'
  return 'gray'
}

const FIELD_LABELS: Record<string, string> = {
  name: 'tên',
  description: 'mô tả',
  systemPrompt: 'system prompt',
  chatConnectionId: 'kết nối chat',
  chatModel: 'model chat',
  temperature: 'temperature',
  maxTokens: 'max tokens',
  reasoningEffort: 'mức suy luận',
  answerMode: 'chế độ trả lời',
  fallbackMessage: 'câu trả lời dự phòng',
  knowledgeBaseIds: 'kho tài liệu',
  topK: 'top K',
  scoreThreshold: 'ngưỡng điểm',
  neighborWindow: 'cửa sổ lân cận',
  rerankConnectionId: 'kết nối rerank',
  rerankModel: 'model rerank',
  backupConnectionId: 'kết nối dự phòng',
  backupChatModel: 'model dự phòng',
  documentFilter: 'bộ lọc tài liệu',
  preset: 'preset',
  type: 'loại',
  baseUrl: 'base URL',
  defaultChatModel: 'model chat mặc định',
  defaultEmbeddingModel: 'model embedding mặc định',
  extraHeaders: 'header bổ sung',
  assistantId: 'trợ lý',
  allowedOrigins: 'origin được phép',
  title: 'tiêu đề',
  welcomeMessage: 'lời chào',
  color: 'màu',
}

const ROLE_LABELS: Record<string, string> = { OWNER: 'Chủ sở hữu', ADMIN: 'Quản trị viên', MEMBER: 'Thành viên' }

function str(value: unknown): string | null {
  return typeof value === 'string' && value !== '' ? value : null
}

function num(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}

function role(value: unknown): string {
  const r = str(value)
  return r ? (ROLE_LABELS[r] ?? r) : '—'
}

function limit(value: unknown): string {
  const n = num(value)
  return n === null ? 'không giới hạn' : `${formatNumber(n)} token`
}

/** Tóm tắt `details` một dòng, tiếng Việt. Chỉ hiển thị những gì server đã ghi (không có secret). */
export function describeDetails(event: Pick<AuditEvent, 'action' | 'details'>): string {
  const d = event.details ?? {}
  const parts: string[] = []
  switch (event.action) {
    case 'member.role_changed':
      return `${role(d.from)} → ${role(d.to)}`
    case 'member.removed':
    case 'invitation.created':
    case 'invitation.revoked':
    case 'invitation.accepted':
      return `vai trò ${role(d.role)}`
    case 'usage.quota_set':
      return `${limit(d.from)} → ${limit(d.to)}`
    case 'usage.price_set':
      return `${str(d.model) ?? '?'}: vào ${str(d.inputPerMtok) ?? '?'} · ra ${str(d.outputPerMtok) ?? '?'} ${str(d.currency) ?? ''} / 1 triệu token`.trim()
    case 'usage.price_deleted':
      return str(d.model) ?? ''
    case 'api_key.created':
      return `trợ lý ${str(d.assistantName) ?? '?'} · tcb_${str(d.prefix) ?? '?'}…`
    case 'api_key.revoked':
      return `tcb_${str(d.prefix) ?? '?'}…`
    case 'widget.created': {
      const origins = Array.isArray(d.origins) ? d.origins.filter((o): o is string => typeof o === 'string') : []
      return origins.length > 0 ? `nhúng ở ${origins.join(', ')}` : ''
    }
    case 'assistant.prompt_restored':
      return `v${num(d.fromVersion) ?? '?'} → v${num(d.toVersion) ?? '?'}`
    case 'assistant.experiment_started':
      return `A v${num(d.versionA) ?? '?'} · B v${num(d.versionB) ?? '?'} nhận ${num(d.percent) ?? '?'}% hội thoại mới`
    case 'assistant.experiment_ended':
      return d.adopted === true ? `chọn B v${num(d.versionB) ?? '?'}` : `giữ A (bỏ v${num(d.versionB) ?? '?'})`
    case 'knowledge_base.embedding_changed': {
      const text = `${str(d.fromModel) ?? '?'} (${num(d.fromDimensions) ?? '?'}) → ${str(d.toModel) ?? '?'} (${num(d.toDimensions) ?? '?'})`
      const docs = num(d.reembedDocuments)
      return docs ? `${text} · nhúng lại ${formatNumber(docs)} tài liệu` : text
    }
    case 'knowledge_base.reembed_cancelled':
      return `huỷ ${str(d.model) ?? '?'} (${num(d.dimensions) ?? '?'})`
    case 'knowledge_base.reindexed':
    case 'knowledge_base.reindexed_all':
      return `xếp hàng ${formatNumber(num(d.queued) ?? 0)} · bỏ qua ${formatNumber(num(d.skipped) ?? 0)}`
    case 'document.metadata_updated': {
      const tags = Array.isArray(d.tags) ? d.tags.filter((t): t is string => typeof t === 'string') : []
      if (str(d.docType)) parts.push(`loại: ${str(d.docType)}`)
      if (tags.length > 0) parts.push(`tag: ${tags.join(', ')}`)
      if (str(d.effectiveFrom) || str(d.effectiveTo)) {
        parts.push(`hiệu lực ${str(d.effectiveFrom) ?? '…'} – ${str(d.effectiveTo) ?? '…'}`)
      }
      return parts.length > 0 ? parts.join(' · ') : 'xoá phân loại'
    }
  }
  if (Array.isArray(d.changed) && d.changed.length > 0) {
    const fields = d.changed.filter((f): f is string => typeof f === 'string').map((f) => FIELD_LABELS[f] ?? f)
    parts.push(`đổi ${fields.join(', ')}`)
  }
  if (d.apiKeyChanged === true) parts.push('thay API key')
  if (str(d.knowledgeBase)) parts.push(`kho ${str(d.knowledgeBase)}`)
  if (num(d.documents) !== null) parts.push(`${formatNumber(num(d.documents) ?? 0)} tài liệu`)
  if (str(d.chatModel)) parts.push(`model ${str(d.chatModel)}`)
  if (str(d.embeddingModel)) parts.push(`embedding ${str(d.embeddingModel)} (${num(d.embeddingDimensions) ?? '?'})`)
  if (str(d.preset)) parts.push(`preset ${str(d.preset)}`)
  return parts.join(' · ')
}
