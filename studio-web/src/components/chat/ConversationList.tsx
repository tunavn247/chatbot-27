import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { clsx } from 'clsx'
import { Download, Loader2, Pencil, Search, Trash2, X } from 'lucide-react'
import { useState, type ButtonHTMLAttributes, type FocusEvent, type FormEvent, type KeyboardEvent, type ReactNode } from 'react'
import { Link } from 'react-router'
import { ErrorNote, Input } from '@/components/ui'
import { conversationApi } from '@/lib/api/endpoints'
import type { Conversation, ConversationExportFormat } from '@/lib/api/types'
import { confirmAction } from '@/lib/confirm'
import { saveBlob } from '@/lib/download'
import { queryKeys } from '@/lib/queries'
import { useDebouncedValue } from '@/lib/use-debounced-value'

const SEARCH_DELAY_MS = 300
const MAX_LENGTH = 200

const EXPORT_FORMATS: { format: ConversationExportFormat; label: string }[] = [
  { format: 'markdown', label: 'Markdown (.md)' },
  { format: 'json', label: 'JSON (.json)' },
]

/**
 * Lịch sử hội thoại của một trợ lý. CF-14: tìm kiếm phía máy chủ (tiêu đề + nội dung tin nhắn), đổi tên tại chỗ
 * (Enter lưu, Esc huỷ) và xuất Markdown/JSON.
 */
export function ConversationList({
  assistantId,
  activeId,
  conversations,
  onRemove,
}: {
  assistantId: string
  activeId: string | null
  conversations: Conversation[]
  onRemove: (id: string) => void
}) {
  const queryClient = useQueryClient()
  const [query, setQuery] = useState('')
  const term = useDebouncedValue(query.trim(), SEARCH_DELAY_MS)
  const [editingId, setEditingId] = useState<string | null>(null)
  const [menuFor, setMenuFor] = useState<string | null>(null)
  const [exportingId, setExportingId] = useState<string | null>(null)
  const [actionError, setActionError] = useState<unknown>(null)

  const search = useQuery({
    queryKey: queryKeys.conversationSearch(assistantId, term),
    queryFn: () => conversationApi.search(term, assistantId),
    enabled: term !== '',
    placeholderData: keepPreviousData,
  })
  const searching = term !== ''
  const shown = searching ? (search.data ?? []) : conversations

  const rename = useMutation({
    mutationFn: ({ id, title }: { id: string; title: string }) => conversationApi.rename(id, title),
    onMutate: () => setActionError(null),
    onSuccess: (updated) => {
      queryClient.setQueryData<Conversation[]>(queryKeys.conversations, (all) =>
        all?.map((c) => (c.id === updated.id ? updated : c)),
      )
      void queryClient.invalidateQueries({ queryKey: queryKeys.conversations })
      setEditingId(null)
    },
    onError: setActionError,
  })

  async function exportAs(id: string, format: ConversationExportFormat) {
    setMenuFor(null)
    setActionError(null)
    setExportingId(id)
    try {
      const { blob, filename } = await conversationApi.export(id, format)
      saveBlob(blob, filename)
    } catch (error) {
      setActionError(error)
    } finally {
      setExportingId(null)
    }
  }

  return (
    <>
      <div className="relative border-b border-slate-200 p-2">
        <Search className="pointer-events-none absolute top-1/2 left-4 size-3.5 -translate-y-1/2 text-slate-400" aria-hidden />
        <Input
          type="search"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          onKeyDown={(e) => e.key === 'Escape' && setQuery('')}
          maxLength={MAX_LENGTH}
          placeholder="Tìm hội thoại…"
          aria-label="Tìm hội thoại theo tiêu đề hoặc nội dung"
          className="py-1.5 pr-8 pl-7 [&::-webkit-search-cancel-button]:hidden"
        />
        {query && (
          <button
            type="button"
            aria-label="Xoá từ khoá tìm kiếm"
            className="absolute top-1/2 right-3 -translate-y-1/2 rounded p-1 text-slate-400 hover:text-slate-700"
            onClick={() => setQuery('')}
          >
            <X className="size-3.5" />
          </button>
        )}
      </div>
      <nav className="flex-1 overflow-y-auto p-2" aria-label="Lịch sử hội thoại" aria-busy={search.isFetching}>
        {actionError ? (
          <div className="mb-2">
            <ErrorNote error={actionError} />
          </div>
        ) : null}
        {searching && search.error ? <ErrorNote error={search.error} /> : null}
        {searching && search.isPending && <p className="p-2 text-xs text-slate-400">Đang tìm…</p>}
        {shown.length === 0 && !(searching && (search.isPending || search.error)) && (
          <p className="p-2 text-xs text-slate-400" role={searching ? 'status' : undefined}>
            {searching ? 'Không tìm thấy hội thoại' : 'Chưa có hội thoại'}
          </p>
        )}
        {shown.map((c) =>
          editingId === c.id ? (
            <RenameForm
              key={c.id}
              initial={c.title}
              saving={rename.isPending}
              onSave={(title) => (title === c.title ? setEditingId(null) : rename.mutate({ id: c.id, title }))}
              onCancel={() => setEditingId(null)}
            />
          ) : (
            <div
              key={c.id}
              className={clsx(
                'group relative flex items-center rounded-lg text-sm',
                c.id === activeId ? 'bg-brand-50 text-brand-700' : 'text-slate-700 hover:bg-slate-100',
              )}
              onBlur={(e: FocusEvent<HTMLDivElement>) => {
                if (menuFor === c.id && !e.currentTarget.contains(e.relatedTarget)) setMenuFor(null)
              }}
              onKeyDown={(e) => e.key === 'Escape' && menuFor === c.id && setMenuFor(null)}
            >
              <Link to={`/chat/${c.id}`} className="min-w-0 flex-1 truncate px-3 py-2" title={c.title}>
                {c.title}
              </Link>
              <div
                className={clsx(
                  'flex shrink-0 items-center group-focus-within:visible group-hover:visible',
                  menuFor === c.id || exportingId === c.id ? 'visible' : 'invisible',
                )}
              >
                <IconButton
                  label="Đổi tên hội thoại"
                  onClick={() => {
                    setActionError(null)
                    setEditingId(c.id)
                  }}
                >
                  <Pencil className="size-3.5" />
                </IconButton>
                <IconButton
                  label="Xuất hội thoại"
                  aria-haspopup="menu"
                  aria-expanded={menuFor === c.id}
                  disabled={exportingId === c.id}
                  onClick={() => setMenuFor(menuFor === c.id ? null : c.id)}
                >
                  {exportingId === c.id ? <Loader2 className="size-3.5 animate-spin" /> : <Download className="size-3.5" />}
                </IconButton>
                <IconButton
                  label="Xoá hội thoại"
                  danger
                  onClick={() => confirmAction('Xoá hội thoại này?') && onRemove(c.id)}
                >
                  <Trash2 className="size-3.5" />
                </IconButton>
              </div>
              {menuFor === c.id && (
                <div
                  role="menu"
                  aria-label="Định dạng xuất"
                  className="absolute top-full right-0 z-10 mt-1 w-40 rounded-lg border border-slate-200 bg-white py-1 shadow-lg"
                >
                  {EXPORT_FORMATS.map(({ format, label }) => (
                    <button
                      key={format}
                      type="button"
                      role="menuitem"
                      className="block w-full px-3 py-1.5 text-left text-sm text-slate-700 hover:bg-slate-100"
                      onClick={() => void exportAs(c.id, format)}
                    >
                      {label}
                    </button>
                  ))}
                </div>
              )}
            </div>
          ),
        )}
      </nav>
    </>
  )
}

function RenameForm({
  initial,
  saving,
  onSave,
  onCancel,
}: {
  initial: string
  saving: boolean
  onSave: (title: string) => void
  onCancel: () => void
}) {
  const [title, setTitle] = useState(initial)
  const onSubmit = (e: FormEvent) => {
    e.preventDefault()
    const next = title.trim()
    if (next) onSave(next)
  }
  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'Escape') {
      e.preventDefault()
      onCancel()
    }
  }
  return (
    <form onSubmit={onSubmit} className="flex items-center gap-1 py-0.5">
      <Input
        autoFocus
        value={title}
        onChange={(e) => setTitle(e.target.value)}
        onKeyDown={onKeyDown}
        onFocus={(e) => e.currentTarget.select()}
        maxLength={MAX_LENGTH}
        disabled={saving}
        aria-label="Tên hội thoại (Enter để lưu, Esc để huỷ)"
        className="py-1.5"
      />
      {saving && <Loader2 className="size-3.5 shrink-0 animate-spin text-slate-400" aria-label="Đang lưu" />}
    </form>
  )
}

function IconButton({
  label,
  danger = false,
  children,
  ...props
}: {
  label: string
  danger?: boolean
  children: ReactNode
} & Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'aria-label' | 'className' | 'type'>) {
  return (
    <button
      type="button"
      aria-label={label}
      title={label}
      className={clsx('rounded p-1.5 text-slate-400 disabled:cursor-wait', danger ? 'hover:text-red-600' : 'hover:text-slate-700')}
      {...props}
    >
      {children}
    </button>
  )
}
