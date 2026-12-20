import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Plus } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { Button, ErrorNote, Field, Input, Modal } from '@/components/ui'
import { knowledgeApi } from '@/lib/api/endpoints'
import type { KnowledgeDocument } from '@/lib/api/types'
import { MAX_LABELS, metadataFormOf, parseTags, toMetadataInput, type MetadataForm } from '@/lib/metadata'
import { queryKeys } from '@/lib/queries'

/** CF-24: sửa loại văn bản, tag, khoảng hiệu lực của một tài liệu (ghi đè toàn bộ; để trống = xoá). */
export function DocumentMetadataDialog({ document, onClose }: { document: KnowledgeDocument; onClose: () => void }) {
  const queryClient = useQueryClient()
  const [form, setForm] = useState<MetadataForm>(() => metadataFormOf(document))
  const [invalid, setInvalid] = useState<string | null>(null)
  const facets = useQuery({
    queryKey: queryKeys.documentFacets(document.knowledgeBaseId),
    queryFn: () => knowledgeApi.facets(document.knowledgeBaseId),
  })

  const save = useMutation({
    mutationFn: (input: Parameters<typeof knowledgeApi.updateMetadata>[1]) => knowledgeApi.updateMetadata(document.id, input),
    onSuccess: async () => {
      // Tiền tố 'knowledge-bases' gồm danh sách tài liệu và gợi ý (facets) của kho.
      await queryClient.invalidateQueries({ queryKey: queryKeys.knowledgeBases })
      onClose()
    },
  })

  const set = (key: keyof MetadataForm) => (e: { target: { value: string } }) => {
    setInvalid(null)
    setForm((f) => ({ ...f, [key]: e.target.value }))
  }
  const current = parseTags(form.tags)
  const suggestions = (facets.data?.tags ?? []).filter((t) => !current.includes(t))
  const addTag = (tag: string) => setForm((f) => ({ ...f, tags: [...parseTags(f.tags), tag].join(', ') }))

  function onSubmit(e: FormEvent) {
    e.preventDefault()
    const result = toMetadataInput(form)
    if ('error' in result) setInvalid(result.error)
    else save.mutate(result.input)
  }

  return (
    <Modal open title={`Phân loại: ${document.filename}`} onClose={onClose}>
      <form className="grid gap-4" onSubmit={onSubmit}>
        <Field label="Loại văn bản" hint="Ví dụ: Quy chế, Biểu mẫu, Thông báo. Để trống = chưa phân loại.">
          {(id) => (
            <>
              <Input id={id} list={`${id}-types`} maxLength={50} value={form.docType} onChange={set('docType')} />
              <datalist id={`${id}-types`}>
                {facets.data?.docTypes.map((t) => <option key={t} value={t} />)}
              </datalist>
            </>
          )}
        </Field>
        <Field label="Tag" hint={`Cách nhau bằng dấu phẩy, tối đa ${MAX_LABELS} tag; tự chuyển về chữ thường.`}>
          {(id) => <Input id={id} value={form.tags} onChange={set('tags')} placeholder="nhân sự, lương" />}
        </Field>
        {suggestions.length > 0 && (
          <div className="-mt-2 flex flex-wrap gap-1" aria-label="Tag đang dùng trong kho">
            {suggestions.slice(0, 15).map((t) => (
              <button
                key={t}
                type="button"
                className="inline-flex items-center gap-1 rounded-md border border-slate-200 px-2 py-0.5 text-xs text-slate-600 hover:bg-slate-50"
                onClick={() => addTag(t)}
              >
                <Plus className="size-3" aria-hidden /> {t}
              </button>
            ))}
          </div>
        )}
        <div className="grid grid-cols-2 gap-3">
          <Field label="Hiệu lực từ" hint="Trống = không giới hạn">
            {(id) => <Input id={id} type="date" value={form.effectiveFrom} onChange={set('effectiveFrom')} />}
          </Field>
          <Field label="Hiệu lực đến" hint="Tính cả ngày này">
            {(id) => <Input id={id} type="date" value={form.effectiveTo} onChange={set('effectiveTo')} />}
          </Field>
        </div>
        <p className="text-xs text-slate-500">
          Trợ lý có bật lọc theo loại/tag/hiệu lực sẽ dùng phân loại này khi truy xuất; thay đổi có hiệu lực sau vài giây.
        </p>
        <ErrorNote error={invalid ? new Error(invalid) : (save.error ?? facets.error)} />
        <div className="flex justify-end gap-2">
          <Button variant="secondary" onClick={onClose}>
            Huỷ
          </Button>
          <Button type="submit" loading={save.isPending}>
            Lưu
          </Button>
        </div>
      </form>
    </Modal>
  )
}
