import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ArrowLeft, FileText, ListTree, RefreshCw, Repeat, Tags, Trash2, Upload } from 'lucide-react'
import { useMemo, useRef, useState, type ChangeEvent, type DragEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { ChangeEmbeddingDialog } from '@/components/knowledge/ChangeEmbeddingDialog'
import { ChunkPreviewModal } from '@/components/knowledge/ChunkPreviewModal'
import { DocumentMetadataDialog } from '@/components/knowledge/DocumentMetadataDialog'
import { Badge, Button, Card, EmptyState, ErrorNote, PageHeader, Select, Spinner } from '@/components/ui'
import { confirmAction } from '@/lib/confirm'
import { ApiError } from '@/lib/api/client'
import { knowledgeApi } from '@/lib/api/endpoints'
import type { DocumentStatus, KnowledgeBase, KnowledgeDocument } from '@/lib/api/types'
import { describeReembed, reembedPercent } from '@/lib/embedding'
import { formatBytes, formatDateTime } from '@/lib/format'
import { describeEffectiveRange, effectiveness, filterDocuments, listFacets, localToday, type DocumentListFilter } from '@/lib/metadata'
import { describeReindex } from '@/lib/reindex'
import { queryKeys } from '@/lib/queries'

const ACCEPT = '.pdf,.docx,.xlsx,.txt,.md,.markdown,.html,.htm,.csv'

const STATUS: Record<DocumentStatus, { label: string; tone: 'gray' | 'yellow' | 'green' | 'red' }> = {
  QUEUED: { label: 'Chờ xử lý', tone: 'gray' },
  PROCESSING: { label: 'Đang xử lý', tone: 'yellow' },
  READY: { label: 'Sẵn sàng', tone: 'green' },
  FAILED: { label: 'Lỗi', tone: 'red' },
}

interface UploadResult {
  name: string
  ok: boolean
  message?: string
}

export function KnowledgeBaseDetailPage() {
  const { id = '' } = useParams()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const fileInput = useRef<HTMLInputElement>(null)
  const [uploading, setUploading] = useState<string | null>(null)
  const [results, setResults] = useState<UploadResult[]>([])
  const [dragging, setDragging] = useState(false)
  const [previewing, setPreviewing] = useState<KnowledgeDocument | null>(null)
  const [changingEmbedding, setChangingEmbedding] = useState(false)
  const [labeling, setLabeling] = useState<KnowledgeDocument | null>(null)
  const [listFilter, setListFilter] = useState<DocumentListFilter>({ tag: '', docType: '' })

  const kb = useQuery({
    queryKey: queryKeys.knowledgeBase(id),
    queryFn: () => knowledgeApi.get(id),
    // CF-23: theo dõi tiến độ nhúng lại.
    refetchInterval: (query) => (query.state.data?.reembed?.status === 'RUNNING' ? 2500 : false),
  })
  const documents = useQuery({
    queryKey: queryKeys.documents(id),
    queryFn: () => knowledgeApi.documents(id),
    // Tự làm mới khi còn tài liệu đang xử lý.
    refetchInterval: (query) =>
      query.state.data?.some((d) => d.status === 'QUEUED' || d.status === 'PROCESSING') ? 2500 : false,
  })

  // CF-24: lọc danh sách phía client theo tag/loại; gợi ý lấy từ chính các tài liệu của kho.
  const facets = useMemo(() => listFacets(documents.data ?? []), [documents.data])
  const shown = useMemo(() => filterDocuments(documents.data ?? [], listFilter), [documents.data, listFilter])
  const today = localToday()

  const refresh = () => {
    void queryClient.invalidateQueries({ queryKey: queryKeys.documents(id) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.knowledgeBases })
  }

  const removeDoc = useMutation({ mutationFn: knowledgeApi.removeDocument, onSuccess: refresh })
  const reindex = useMutation({ mutationFn: knowledgeApi.reindex, onSuccess: refresh })
  const reindexKb = useMutation({ mutationFn: () => knowledgeApi.reindexKnowledgeBase(id), onSuccess: refresh })
  const removeKb = useMutation({
    mutationFn: () => knowledgeApi.remove(id),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: queryKeys.knowledgeBases })
      navigate('/knowledge-bases')
    },
  })

  async function upload(files: FileList | File[]) {
    const list = Array.from(files)
    const out: UploadResult[] = []
    for (const file of list) {
      setUploading(file.name)
      try {
        await knowledgeApi.upload(id, file)
        out.push({ name: file.name, ok: true })
      } catch (e) {
        out.push({ name: file.name, ok: false, message: e instanceof ApiError ? e.message : 'Tải lên thất bại' })
      }
    }
    setUploading(null)
    setResults(out)
    refresh()
  }

  const onPick = (e: ChangeEvent<HTMLInputElement>) => {
    if (e.target.files?.length) void upload(e.target.files)
    e.target.value = ''
  }
  const onDrop = (e: DragEvent) => {
    e.preventDefault()
    setDragging(false)
    if (e.dataTransfer.files.length) void upload(e.dataTransfer.files)
  }

  if (kb.isPending) return <Spinner />
  if (kb.error) return <div className="p-6"><ErrorNote error={kb.error} /></div>
  // CF-23: đang nhúng lại ⇒ backend trả 409 cho mọi thay đổi nội dung; chỉ đọc + chat.
  const locked = kb.data.reembed?.status === 'RUNNING'
  const lockedHint = locked ? 'Đang nhúng lại bằng model mới — tạm khoá đến khi xong hoặc huỷ' : undefined

  return (
    <div className="mx-auto max-w-5xl p-6">
      <Link to="/knowledge-bases" className="mb-3 inline-flex items-center gap-1 text-sm text-slate-500 hover:text-slate-900">
        <ArrowLeft className="size-4" /> Kho tài liệu
      </Link>
      <PageHeader
        title={kb.data.name}
        description={`${kb.data.embeddingModel} · ${kb.data.embeddingDimensions} chiều · đoạn ${kb.data.chunkSize} token, chồng lấn ${kb.data.chunkOverlap}`}
        actions={
          <>
            <Button
              variant="secondary"
              disabled={kb.data.reembed !== null}
              title={kb.data.reembed ? 'Hoàn tất, thử lại hoặc huỷ lần đổi đang chờ trước' : 'Nhúng lại toàn bộ tài liệu bằng model khác'}
              onClick={() => setChangingEmbedding(true)}
            >
              <Repeat className="size-4" /> Đổi model embedding
            </Button>
            <Button
              variant="secondary"
              disabled={locked}
              loading={reindexKb.isPending}
              title={lockedHint ?? 'Embed lại mọi tài liệu — dùng sau khi khôi phục Qdrant hoặc khi câu trả lời có dấu hiệu thiếu dữ liệu'}
              onClick={() =>
                confirmAction(`Lập chỉ mục lại toàn bộ tài liệu trong "${kb.data.name}"? Việc này gọi lại API embedding (tốn phí).`) &&
                reindexKb.mutate()
              }
            >
              <RefreshCw className="size-4" /> Lập chỉ mục lại cả kho
            </Button>
            <Button
              variant="secondary"
              disabled={locked}
              title={lockedHint}
              loading={removeKb.isPending}
              onClick={() => confirmAction(`Xoá kho "${kb.data.name}" cùng toàn bộ tài liệu?`) && removeKb.mutate()}
            >
              <Trash2 className="size-4" /> Xoá kho
            </Button>
          </>
        }
      />

      {kb.data.reembed && <ReembedPanel kb={kb.data} />}

      <div
        onDragOver={(e) => {
          e.preventDefault()
          if (!locked) setDragging(true)
        }}
        onDragLeave={() => setDragging(false)}
        onDrop={(e) => (locked ? e.preventDefault() : onDrop(e))}
        className={`mb-4 flex flex-col items-center gap-2 rounded-xl border-2 border-dashed p-8 text-center ${dragging ? 'border-brand-500 bg-brand-50' : 'border-slate-300 bg-white'} ${locked ? 'opacity-60' : ''}`}
      >
        <Upload className="size-6 text-slate-400" />
        <p className="text-sm text-slate-600">{locked ? 'Tạm khoá tải lên trong lúc nhúng lại' : 'Kéo thả tệp vào đây hoặc'}</p>
        <Button onClick={() => fileInput.current?.click()} loading={uploading !== null} disabled={locked}>
          {uploading ? `Đang tải ${uploading}…` : 'Chọn tệp'}
        </Button>
        <p className="text-xs text-slate-400">PDF, DOCX, XLSX, TXT, MD, HTML, CSV · tối đa 50 MB/tệp</p>
        <input ref={fileInput} type="file" multiple accept={ACCEPT} className="hidden" onChange={onPick} />
      </div>

      {results.some((r) => !r.ok) && (
        <div className="mb-4 space-y-1">
          {results
            .filter((r) => !r.ok)
            .map((r) => (
              <ErrorNote key={r.name} error={new Error(`${r.name}: ${r.message}`)} />
            ))}
        </div>
      )}
      <ErrorNote error={removeDoc.error ?? reindex.error ?? reindexKb.error ?? removeKb.error} />
      {reindexKb.data && <p className="mb-3 text-sm text-slate-600">{describeReindex(reindexKb.data)}</p>}

      {documents.isPending ? (
        <Spinner />
      ) : documents.data?.length === 0 ? (
        <EmptyState icon={<FileText className="size-8" />} title="Kho chưa có tài liệu" />
      ) : (
        <>
          <ListFilterBar
            facets={facets}
            value={listFilter}
            onChange={setListFilter}
            shown={shown.length}
            total={documents.data?.length ?? 0}
          />
          <Card className="overflow-hidden">
            <table className="w-full text-sm">
              <thead className="bg-slate-50 text-left text-xs text-slate-500 uppercase">
                <tr>
                  <th className="px-4 py-2">Tệp</th>
                  <th className="px-4 py-2">Trạng thái</th>
                  <th className="px-4 py-2">Phân loại</th>
                  <th className="px-4 py-2">Đoạn</th>
                  <th className="px-4 py-2">Kích thước</th>
                  <th className="px-4 py-2">Tải lên</th>
                  <th className="px-4 py-2" />
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {shown.length === 0 && (
                  <tr>
                    <td colSpan={7} className="px-4 py-6 text-center text-slate-500">
                      Không có tài liệu khớp bộ lọc.
                    </td>
                  </tr>
                )}
                {shown.map((d) => (
                  <tr key={d.id}>
                    <td className="max-w-72 px-4 py-2">
                      <p className="truncate font-medium" title={d.filename}>
                        {d.filename}
                      </p>
                      {d.error && <p className="truncate text-xs text-red-600" title={d.error}>{d.error}</p>}
                    </td>
                    <td className="px-4 py-2">
                      <Badge tone={STATUS[d.status].tone}>{STATUS[d.status].label}</Badge>
                    </td>
                    <td className="max-w-72 min-w-44 px-4 py-2">
                      <DocumentLabels document={d} today={today} />
                    </td>
                    <td className="px-4 py-2">{d.status === 'READY' ? d.chunkCount : '—'}</td>
                    <td className="px-4 py-2">{formatBytes(d.sizeBytes)}</td>
                    <td className="px-4 py-2 text-slate-500">{formatDateTime(d.createdAt)}</td>
                    <td className="px-4 py-2 text-right whitespace-nowrap">
                      <Button
                        variant="ghost"
                        aria-label="Xem các đoạn"
                        title="Xem các đoạn"
                        disabled={d.status !== 'READY'}
                        onClick={() => setPreviewing(d)}
                      >
                        <ListTree className="size-4" />
                      </Button>
                      <Button
                        variant="ghost"
                        aria-label="Sửa phân loại"
                        title={lockedHint ?? 'Sửa phân loại (loại, tag, hiệu lực)'}
                        disabled={locked}
                        onClick={() => setLabeling(d)}
                      >
                        <Tags className="size-4" />
                      </Button>
                      <Button
                        variant="ghost"
                        aria-label="Lập chỉ mục lại"
                        title={lockedHint ?? 'Lập chỉ mục lại'}
                        disabled={locked || d.status === 'PROCESSING'}
                        onClick={() => reindex.mutate(d.id)}
                      >
                        <RefreshCw className="size-4" />
                      </Button>
                      <Button
                        variant="ghost"
                        aria-label="Xoá"
                        title={lockedHint}
                        disabled={locked}
                        onClick={() => confirmAction(`Xoá "${d.filename}"?`) && removeDoc.mutate(d.id)}
                      >
                        <Trash2 className="size-4" />
                      </Button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        </>
      )}
      {labeling && <DocumentMetadataDialog document={labeling} onClose={() => setLabeling(null)} />}
      {previewing && <ChunkPreviewModal document={previewing} onClose={() => setPreviewing(null)} />}
      {changingEmbedding && <ChangeEmbeddingDialog kb={kb.data} onClose={() => setChangingEmbedding(false)} />}
    </div>
  )
}

/** CF-24: lọc danh sách tài liệu theo loại/tag (phía client). Ẩn khi kho chưa có tài liệu nào được phân loại. */
function ListFilterBar({
  facets,
  value,
  onChange,
  shown,
  total,
}: {
  facets: { tags: string[]; docTypes: string[] }
  value: DocumentListFilter
  onChange: (next: DocumentListFilter) => void
  shown: number
  total: number
}) {
  if (facets.tags.length === 0 && facets.docTypes.length === 0) return null
  const filtering = value.tag !== '' || value.docType !== ''
  return (
    <div className="mb-3 flex flex-wrap items-center gap-2 text-sm">
      <span className="text-slate-500">Lọc:</span>
      <div className="w-48">
        <Select aria-label="Lọc theo loại văn bản" value={value.docType} onChange={(e) => onChange({ ...value, docType: e.target.value })}>
          <option value="">Mọi loại</option>
          {facets.docTypes.map((t) => (
            <option key={t} value={t}>
              {t}
            </option>
          ))}
        </Select>
      </div>
      <div className="w-48">
        <Select aria-label="Lọc theo tag" value={value.tag} onChange={(e) => onChange({ ...value, tag: e.target.value })}>
          <option value="">Mọi tag</option>
          {facets.tags.map((t) => (
            <option key={t} value={t}>
              #{t}
            </option>
          ))}
        </Select>
      </div>
      {filtering && (
        <>
          <span className="text-slate-500">
            {shown}/{total} tài liệu
          </span>
          <Button variant="ghost" onClick={() => onChange({ tag: '', docType: '' })}>
            Bỏ lọc
          </Button>
        </>
      )}
    </div>
  )
}

const EFFECT_BADGE = {
  upcoming: { label: 'Chưa hiệu lực', tone: 'yellow' },
  expired: { label: 'Hết hiệu lực', tone: 'red' },
} as const

/** CF-24: loại văn bản, tag, hiệu lực (so với ngày hôm nay theo giờ máy). */
function DocumentLabels({ document: d, today }: { document: KnowledgeDocument; today: string }) {
  const state = effectiveness(d, today)
  const range = describeEffectiveRange(d)
  if (!d.docType && d.tags.length === 0 && !range) return <span className="text-slate-400">—</span>
  return (
    <div className="flex flex-wrap items-center gap-1">
      {d.docType && <Badge tone="blue">{d.docType}</Badge>}
      {d.tags.map((t) => (
        <Badge key={t}>
          <span className="whitespace-nowrap">#{t}</span>
        </Badge>
      ))}
      {(state === 'upcoming' || state === 'expired') && <Badge tone={EFFECT_BADGE[state].tone}>{EFFECT_BADGE[state].label}</Badge>}
      {range && <span className="text-xs text-slate-500">{range}</span>}
    </div>
  )
}

/** CF-23: tiến độ / lỗi của lần đổi embedding đang chờ, kèm thử lại / huỷ. */
function ReembedPanel({ kb }: { kb: KnowledgeBase }) {
  const queryClient = useQueryClient()
  const onSuccess = (updated: KnowledgeBase) => {
    queryClient.setQueryData(queryKeys.knowledgeBase(kb.id), updated)
    void queryClient.invalidateQueries({ queryKey: queryKeys.knowledgeBases })
  }
  const retry = useMutation({ mutationFn: () => knowledgeApi.retryEmbedding(kb.id), onSuccess })
  const cancel = useMutation({ mutationFn: () => knowledgeApi.cancelEmbedding(kb.id), onSuccess })
  const state = kb.reembed
  if (!state) return null
  const failed = state.status === 'FAILED'
  const percent = reembedPercent(state)

  return (
    <Card className={`mb-4 p-4 ${failed ? 'border-red-200 bg-red-50' : 'border-sky-200 bg-sky-50'}`}>
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0 flex-1">
          <p className={`text-sm font-medium ${failed ? 'text-red-800' : 'text-sky-900'}`}>{describeReembed(state)}</p>
          <p className="mt-1 text-xs text-slate-600">
            {failed
              ? 'Thử lại sẽ nhúng lại từ đầu; huỷ sẽ giữ model hiện tại và dọn dữ liệu nhúng dở.'
              : `Trợ lý vẫn dùng ${kb.embeddingModel} đến khi xong. Tạm khoá tải lên, xoá và lập chỉ mục lại.`}
          </p>
        </div>
        <div className="flex gap-2">
          {failed && (
            <Button loading={retry.isPending} onClick={() => retry.mutate()}>
              <RefreshCw className="size-4" /> Thử lại
            </Button>
          )}
          <Button
            variant="secondary"
            loading={cancel.isPending}
            onClick={() =>
              confirmAction(`Huỷ đổi sang ${state.embeddingModel}? Kho tiếp tục dùng ${kb.embeddingModel}.`) && cancel.mutate()
            }
          >
            Huỷ đổi model
          </Button>
        </div>
      </div>
      {!failed && (
        <div
          className="mt-3 h-2 overflow-hidden rounded-full bg-sky-100"
          role="progressbar"
          aria-label="Tiến độ nhúng lại"
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={percent}
        >
          <div className="h-full bg-sky-500 transition-all" style={{ width: `${percent}%` }} />
        </div>
      )}
      <ErrorNote error={retry.error ?? cancel.error} />
    </Card>
  )
}
