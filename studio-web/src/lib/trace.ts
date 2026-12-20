import type { TraceStep } from '@/lib/api/types'

export const STEP_LABELS: Record<string, string> = {
  intent: 'Phân loại câu hỏi',
  rewrite: 'Viết lại câu hỏi',
  retrieve: 'Truy xuất tài liệu',
  generate: 'Sinh câu trả lời',
  failover: 'Chuyển provider dự phòng',
  error: 'Lỗi',
}

const DETAIL_LABELS: Record<string, string> = {
  intent: 'Loại',
  historyTurns: 'Lượt lịch sử',
  skipped: 'Bỏ qua',
  changed: 'Đã đổi',
  query: 'Câu truy vấn',
  inputTokens: 'Token vào',
  outputTokens: 'Token ra',
  sources: 'Nguồn dùng',
  fallbackReason: 'Lý do fallback',
  topK: 'top_k',
  candidateK: 'candidate_k',
  candidates: 'Ứng viên',
  topDense: 'Điểm dense cao nhất',
  topRerank: 'Điểm rerank cao nhất',
  lexicalCoverage: 'Độ phủ từ khoá',
  threshold: 'Ngưỡng',
  reranked: 'Có rerank',
  embedMs: 'Embed (ms)',
  searchMs: 'Tìm kiếm (ms)',
  rerankMs: 'Rerank (ms)',
  kind: 'Kiểu',
  model: 'Model',
  ttftMs: 'Token đầu (ms)',
  finishReason: 'Kết thúc',
  answerChars: 'Độ dài (ký tự)',
  code: 'Mã lỗi',
  provider: 'Provider',
  fromModel: 'Từ model',
  toModel: 'Sang model',
}

const HIDDEN = new Set(['name', 'ms', 'topCandidates'])

export function stepLabel(name: string): string {
  return STEP_LABELS[name] ?? name
}

function formatValue(value: unknown): string {
  if (typeof value === 'boolean') return value ? 'có' : 'không'
  if (typeof value === 'number') return Number.isInteger(value) ? String(value) : value.toFixed(3)
  if (typeof value === 'string') return value
  return JSON.stringify(value)
}

/** Các cặp nhãn–giá trị của một bước, bỏ giá trị rỗng; khoá lạ vẫn hiện (engine có thể thêm trường mới). */
export function stepDetails(step: TraceStep): { label: string; value: string }[] {
  return Object.entries(step)
    .filter(([key, value]) => !HIDDEN.has(key) && value !== null && value !== undefined && value !== '')
    .map(([key, value]) => ({ label: DETAIL_LABELS[key] ?? key, value: formatValue(value) }))
}

/** Tổng thời gian các bước; bước `error` đo từ đầu run nên không cộng. */
export function totalMs(steps: TraceStep[]): number {
  return steps.reduce((sum, s) => (s.name === 'error' ? sum : sum + s.ms), 0)
}
