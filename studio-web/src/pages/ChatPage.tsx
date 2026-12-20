import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { clsx } from 'clsx'
import { Activity, AlertTriangle, Bot, MessageSquarePlus, SendHorizontal, Square, ThumbsDown, ThumbsUp } from 'lucide-react'
import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent, type KeyboardEvent } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { AnswerMarkdown } from '@/components/chat/AnswerMarkdown'
import { ConversationList } from '@/components/chat/ConversationList'
import { SourcesPanel } from '@/components/chat/SourcesPanel'
import { TraceModal } from '@/components/chat/TraceModal'
import { useAuth } from '@/auth/auth-context'
import { Button, EmptyState, ErrorNote, Select, Spinner } from '@/components/ui'
import { conversationApi } from '@/lib/api/endpoints'
import type { ChatMessage, MessageStatus, Source } from '@/lib/api/types'
import { streamChat } from '@/lib/chat-stream'
import { queryKeys, useAssistants } from '@/lib/queries'
import { isAdmin } from '@/lib/roles'

const TITLE_REFRESH_DELAY_MS = 5000

interface UiMessage {
  key: string
  id: string | null
  role: 'USER' | 'ASSISTANT'
  content: string
  status: MessageStatus | 'STREAMING'
  sources: Source[]
  citations: number[]
  feedback: 'UP' | 'DOWN' | null
  rewrite?: string
  meta?: string
}

const toUi = (m: ChatMessage): UiMessage => ({
  key: m.id,
  id: m.id,
  role: m.role,
  content: m.content,
  status: m.status,
  sources: m.sources ?? [],
  citations: m.citations ?? [],
  feedback: m.feedback,
  meta: m.model ? `${m.model}${m.latencyMs != null ? ` · ${(m.latencyMs / 1000).toFixed(1)}s` : ''}` : undefined,
})

/** Trang chat: chọn trợ lý + danh sách hội thoại (trái), hội thoại (giữa), nguồn trích dẫn (phải). */
export function ChatPage() {
  const { conversationId } = useParams()
  const { role } = useAuth()
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const assistants = useAssistants()
  const conversations = useQuery({ queryKey: queryKeys.conversations, queryFn: () => conversationApi.list() })
  // Hội thoại do chính view hiện tại tạo ra: giữ nguyên view (không remount) khi URL đổi sang id mới.
  const [adopted, setAdopted] = useState<{ id: string; key: string } | null>(null)
  const [newCounter, setNewCounter] = useState(0)

  const routeConversation = conversations.data?.find((c) => c.id === conversationId)
  const assistantId = routeConversation?.assistantId ?? params.get('assistant') ?? assistants.data?.[0]?.id ?? null
  const viewKey =
    conversationId && adopted?.id === conversationId ? adopted.key : (conversationId ?? `new:${assistantId}:${newCounter}`)

  const removeConversation = useMutation({
    mutationFn: conversationApi.remove,
    onSuccess: (_, id) => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.conversations })
      if (id === conversationId) navigate(`/chat?assistant=${assistantId ?? ''}`)
    },
  })

  const startNew = (id: string | null = assistantId) => {
    setNewCounter((n) => n + 1)
    navigate(id ? `/chat?assistant=${id}` : '/chat')
  }

  if (assistants.isPending || (conversationId && conversations.isPending)) return <Spinner />
  if (assistants.error) return <div className="p-6"><ErrorNote error={assistants.error} /></div>
  if (!assistants.data?.length || !assistantId) {
    return (
      <div className="p-6">
        <EmptyState icon={<Bot className="size-8" />} title="Chưa có trợ lý nào">
          {isAdmin(role) ? (
            <>
              Làm theo 3 bước: <Link className="text-brand-700 underline" to="/providers">thêm nhà cung cấp AI</Link> →{' '}
              <Link className="text-brand-700 underline" to="/knowledge-bases">tạo kho &amp; tải tài liệu</Link> →{' '}
              <Link className="text-brand-700 underline" to="/assistants">tạo trợ lý</Link>.
            </>
          ) : (
            'Quản trị viên của workspace chưa tạo trợ lý nào. Hãy liên hệ họ.'
          )}
        </EmptyState>
      </div>
    )
  }
  if (conversationId && conversations.data && !routeConversation && adopted?.id !== conversationId) {
    return <div className="p-6"><ErrorNote error={new Error('Không tìm thấy hội thoại')} /></div>
  }

  const list = conversations.data?.filter((c) => c.assistantId === assistantId) ?? []
  const assistant = assistants.data.find((a) => a.id === assistantId)

  return (
    <div className="flex h-full">
      <div className="flex w-64 shrink-0 flex-col border-r border-slate-200 bg-white">
        <div className="space-y-2 border-b border-slate-200 p-3">
          <Select value={assistantId} onChange={(e) => startNew(e.target.value)} aria-label="Trợ lý">
            {assistants.data.map((a) => (
              <option key={a.id} value={a.id}>
                {a.name}
              </option>
            ))}
          </Select>
          <Button variant="secondary" className="w-full" onClick={() => startNew()}>
            <MessageSquarePlus className="size-4" /> Cuộc trò chuyện mới
          </Button>
        </div>
        <ConversationList
          assistantId={assistantId}
          activeId={conversationId ?? null}
          conversations={list}
          onRemove={(id) => removeConversation.mutate(id)}
        />
      </div>
      <ChatView
        key={viewKey}
        assistantId={assistantId}
        assistantName={assistant?.name ?? 'Trợ lý'}
        conversationId={conversationId ?? null}
        onConversationCreated={(id) => {
          setAdopted({ id, key: viewKey })
          void queryClient.invalidateQueries({ queryKey: queryKeys.conversations })
          navigate(`/chat/${id}?assistant=${assistantId}`, { replace: true })
        }}
        onTurnFinished={() => {
          void queryClient.invalidateQueries({ queryKey: queryKeys.conversations })
          // CF-18: tiêu đề do LLM đặt được lưu nền sau lượt đầu — tải lại danh sách thêm một lần.
          window.setTimeout(
            () => void queryClient.invalidateQueries({ queryKey: queryKeys.conversations }),
            TITLE_REFRESH_DELAY_MS,
          )
        }}
      />
    </div>
  )
}

function ChatView({
  assistantId,
  assistantName,
  conversationId: initialConversationId,
  onConversationCreated,
  onTurnFinished,
}: {
  assistantId: string
  assistantName: string
  conversationId: string | null
  onConversationCreated: (id: string) => void
  onTurnFinished: () => void
}) {
  const [conversationId, setConversationId] = useState(initialConversationId)
  const history = useQuery({
    queryKey: queryKeys.messages(initialConversationId ?? 'none'),
    queryFn: () => conversationApi.messages(initialConversationId ?? ''),
    enabled: initialConversationId !== null,
    refetchOnMount: 'always',
    refetchOnReconnect: false,
  })
  const [local, setLocal] = useState<UiMessage[]>([])
  const [feedback, setFeedback] = useState<Record<string, 'UP' | 'DOWN'>>({})
  const [input, setInput] = useState('')
  const [streaming, setStreaming] = useState(false)
  const [selectedKey, setSelectedKey] = useState<string | null>(null)
  const [highlight, setHighlight] = useState<number | null>(null)
  const [traceFor, setTraceFor] = useState<string | null>(null)
  const abortRef = useRef<AbortController | null>(null)
  const bottomRef = useRef<HTMLDivElement>(null)

  const messages = useMemo(() => {
    const base = (history.data ?? []).map(toUi)
    const ids = new Set(base.map((m) => m.id))
    return [...base, ...local.filter((m) => !m.id || !ids.has(m.id))].map((m) =>
      m.id && feedback[m.id] ? { ...m, feedback: feedback[m.id] ?? m.feedback } : m,
    )
  }, [history.data, local, feedback])

  const lastWithSources = [...messages].reverse().find((m) => m.role === 'ASSISTANT' && m.sources.length > 0)
  const selected = messages.find((m) => m.key === selectedKey) ?? lastWithSources
  const lastContent = messages.at(-1)?.content

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: 'end' })
  }, [messages.length, lastContent])

  // Huỷ stream khi rời view.
  useEffect(() => () => abortRef.current?.abort(), [])

  const patch = useCallback((key: string, update: (m: UiMessage) => UiMessage) => {
    setLocal((all) => all.map((m) => (m.key === key ? update(m) : m)))
  }, [])

  const cite = useCallback((key: string, index: number) => {
    setSelectedKey(key)
    setHighlight(index)
  }, [])

  const rate = useMutation({
    mutationFn: ({ id, rating }: { id: string; rating: 'UP' | 'DOWN' }) => conversationApi.feedback(id, rating),
    onSuccess: (_, { id, rating }) => setFeedback((f) => ({ ...f, [id]: rating })),
  })

  async function send(text: string) {
    const question = text.trim()
    if (!question || streaming) return
    const userKey = crypto.randomUUID()
    const botKey = crypto.randomUUID()
    setLocal((all) => [
      ...all,
      { key: userKey, id: null, role: 'USER', content: question, status: 'COMPLETED', sources: [], citations: [], feedback: null },
      { key: botKey, id: null, role: 'ASSISTANT', content: '', status: 'STREAMING', sources: [], citations: [], feedback: null },
    ])
    setInput('')
    setSelectedKey(botKey)
    setHighlight(null)
    setStreaming(true)
    const controller = new AbortController()
    abortRef.current = controller

    try {
      await streamChat(
        { assistantId, conversationId, message: question },
        {
          onConversation: ({ conversationId: id, userMessageId }) => {
            patch(userKey, (m) => ({ ...m, id: userMessageId }))
            if (!conversationId) {
              setConversationId(id)
              onConversationCreated(id)
            }
          },
          onRewrite: (query) => patch(botKey, (m) => ({ ...m, rewrite: query })),
          onSources: (sources) => patch(botKey, (m) => ({ ...m, sources })),
          onToken: (delta) => patch(botKey, (m) => ({ ...m, content: m.content + delta })),
          onDone: (done) =>
            patch(botKey, (m) => ({
              ...m,
              id: done.messageId ?? null,
              content: done.answer, // bản cuối có thẩm quyền — thay phần đã stream
              status: done.status,
              citations: done.citations ?? [],
              meta: done.usage?.model
                ? `${done.usage.model}${done.latencyMs != null ? ` · ${(done.latencyMs / 1000).toFixed(1)}s` : ''}`
                : undefined,
            })),
          onError: (error) =>
            patch(botKey, (m) => ({ ...m, status: 'FAILED', content: m.content || error.message, meta: error.code })),
        },
        controller.signal,
      )
    } catch (error) {
      if (controller.signal.aborted) {
        patch(botKey, (m) => ({ ...m, status: 'CANCELLED' }))
      } else {
        const message = error instanceof Error ? error.message : 'Không gửi được câu hỏi'
        patch(botKey, (m) => ({ ...m, status: 'FAILED', content: m.content || message }))
      }
    } finally {
      abortRef.current = null
      setStreaming(false)
      onTurnFinished()
    }
  }

  const onSubmit = (e: FormEvent) => {
    e.preventDefault()
    void send(input)
  }
  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault()
      void send(input)
    }
  }

  return (
    <>
      <section className="flex min-w-0 flex-1 flex-col">
        <div className="flex-1 overflow-y-auto">
          <div className="mx-auto max-w-3xl space-y-6 px-4 py-6">
            {history.isPending && initialConversationId && <Spinner />}
            <ErrorNote error={history.error} />
            {messages.length === 0 && !history.isPending && (
              <div className="pt-16 text-center">
                <Bot className="mx-auto size-10 text-brand-600" />
                <p className="mt-3 text-lg font-semibold">{assistantName}</p>
                <p className="text-sm text-slate-500">Đặt câu hỏi về tài liệu — câu trả lời kèm trích dẫn nguồn.</p>
              </div>
            )}
            {messages.map((m) =>
              m.role === 'USER' ? (
                <div key={m.key} className="flex justify-end">
                  <div className="max-w-[85%] rounded-2xl rounded-br-md bg-brand-600 px-4 py-2 text-[15px] whitespace-pre-wrap text-white">
                    {m.content}
                  </div>
                </div>
              ) : (
                <div
                  key={m.key}
                  className={clsx('group rounded-xl', selected?.key === m.key && m.sources.length > 0 && 'lg:ring-1 lg:ring-brand-100')}
                >
                  <div className="flex gap-3">
                    <div className="flex size-7 shrink-0 items-center justify-center rounded-full bg-brand-100 text-brand-700">
                      <Bot className="size-4" />
                    </div>
                    <div className="min-w-0 flex-1" onClick={() => setSelectedKey(m.key)}>
                      {m.rewrite && <p className="mb-1 text-xs text-slate-400">Tìm theo: “{m.rewrite}”</p>}
                      {m.status === 'STREAMING' && !m.content ? (
                        <p className="animate-pulse text-sm text-slate-400">Đang tìm trong tài liệu…</p>
                      ) : (
                        <AnswerMarkdown content={m.content} sourceCount={m.sources.length} onCite={(i) => cite(m.key, i)} />
                      )}
                      <MessageFooter
                        message={m}
                        onRate={(rating) => m.id && rate.mutate({ id: m.id, rating })}
                        onTrace={() => m.id && setTraceFor(m.id)}
                      />
                    </div>
                  </div>
                </div>
              ),
            )}
            <div ref={bottomRef} />
          </div>
        </div>
        <form onSubmit={onSubmit} className="border-t border-slate-200 bg-white p-3">
          <div className="mx-auto flex max-w-3xl items-end gap-2">
            <textarea
              value={input}
              onChange={(e) => setInput(e.target.value)}
              onKeyDown={onKeyDown}
              rows={1}
              maxLength={8000}
              placeholder="Hỏi về tài liệu… (Enter để gửi, Shift+Enter xuống dòng)"
              className="max-h-48 min-h-11 flex-1 resize-y rounded-xl border border-slate-300 px-4 py-2.5 text-[15px] focus:border-brand-500 focus:ring-2 focus:ring-brand-100 focus:outline-none"
              aria-label="Câu hỏi"
            />
            {streaming ? (
              <Button variant="secondary" className="h-11" onClick={() => abortRef.current?.abort()} aria-label="Dừng">
                <Square className="size-4" /> Dừng
              </Button>
            ) : (
              <Button type="submit" className="h-11" disabled={!input.trim()} aria-label="Gửi">
                <SendHorizontal className="size-4" />
              </Button>
            )}
          </div>
        </form>
      </section>
      <SourcesPanel sources={selected?.sources ?? []} highlighted={selected ? highlight : null} />
      {traceFor && <TraceModal messageId={traceFor} onClose={() => setTraceFor(null)} />}
    </>
  )
}

function MessageFooter({
  message,
  onRate,
  onTrace,
}: {
  message: UiMessage
  onRate: (rating: 'UP' | 'DOWN') => void
  onTrace: () => void
}) {
  if (message.status === 'STREAMING') return null
  return (
    <div className="mt-2 flex flex-wrap items-center gap-3 text-xs text-slate-400">
      {message.status === 'FALLBACK' && (
        <span className="inline-flex items-center gap-1 text-amber-600">
          <AlertTriangle className="size-3.5" /> Không tìm thấy trong tài liệu
        </span>
      )}
      {message.status === 'FAILED' && (
        <span className="inline-flex items-center gap-1 text-red-600">
          <AlertTriangle className="size-3.5" /> Lỗi khi trả lời
        </span>
      )}
      {message.status === 'CANCELLED' && <span>Đã dừng</span>}
      {message.sources.length > 0 && <span>{message.sources.length} nguồn</span>}
      {message.meta && <span>{message.meta}</span>}
      {message.id && (
        <button
          type="button"
          aria-label="Xem trace"
          title="Xem từng bước xử lý (truy xuất, điểm, thời gian)"
          className="inline-flex items-center gap-1 rounded p-1 hover:bg-slate-100"
          onClick={onTrace}
        >
          <Activity className="size-3.5" /> Trace
        </button>
      )}
      {message.id && (message.status === 'COMPLETED' || message.status === 'FALLBACK') && (
        <span className="ml-auto flex gap-1">
          <button
            type="button"
            aria-label="Hữu ích"
            className={clsx('rounded p-1 hover:bg-slate-100', message.feedback === 'UP' && 'text-brand-600')}
            onClick={() => onRate('UP')}
          >
            <ThumbsUp className="size-3.5" />
          </button>
          <button
            type="button"
            aria-label="Chưa tốt"
            className={clsx('rounded p-1 hover:bg-slate-100', message.feedback === 'DOWN' && 'text-red-600')}
            onClick={() => onRate('DOWN')}
          >
            <ThumbsDown className="size-3.5" />
          </button>
        </span>
      )}
    </div>
  )
}
