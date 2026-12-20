import { Field, Input, Select } from '@/components/ui'
import type { ProviderConnection, ProviderPreset } from '@/lib/api/types'
import { embeddingSuggestions, resolveEmbedding, type EmbeddingDraft } from '@/lib/embedding'

/** Chọn kết nối (chỉ loại hỗ trợ embedding) + model + số chiều — dùng khi tạo kho và khi đổi embedding (CF-23). */
export function EmbeddingFields({
  draft,
  onChange,
  usable,
  presets,
}: {
  draft: EmbeddingDraft
  onChange: (draft: EmbeddingDraft) => void
  usable: ProviderConnection[]
  presets: ProviderPreset[] | undefined
}) {
  const resolved = resolveEmbedding(draft, usable, presets)
  const connection = usable.find((c) => c.id === resolved.connectionId)
  const suggestions = embeddingSuggestions(connection, presets)

  function pickConnection(id: string) {
    const next = usable.find((c) => c.id === id)
    const nextSuggestions = embeddingSuggestions(next, presets)
    const model = next?.defaultEmbeddingModel ?? nextSuggestions[0]?.model ?? ''
    const dims = nextSuggestions.find((m) => m.model === model)?.dimensions
    onChange({ connectionId: id, model, dimensions: dims ? String(dims) : draft.dimensions })
  }

  function pickModel(model: string) {
    const dims = suggestions.find((m) => m.model === model)?.dimensions
    onChange({ ...draft, connectionId: resolved.connectionId, model, dimensions: dims ? String(dims) : draft.dimensions })
  }

  return (
    <>
      <Field label="Kết nối embedding" hint="Claude không có API embedding nên không xuất hiện ở đây.">
        {(id) => (
          <Select id={id} value={resolved.connectionId} onChange={(e) => pickConnection(e.target.value)}>
            {usable.map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
          </Select>
        )}
      </Field>
      <div className="grid grid-cols-3 gap-3">
        <div className="col-span-2">
          <Field label="Model embedding">
            {(id) => (
              <>
                <Input id={id} required list={`${id}-list`} value={resolved.model} onChange={(e) => pickModel(e.target.value)} />
                <datalist id={`${id}-list`}>
                  {suggestions.map((m) => (
                    <option key={m.model} value={m.model} />
                  ))}
                </datalist>
              </>
            )}
          </Field>
        </div>
        <Field label="Số chiều">
          {(id) => (
            <Input
              id={id}
              required
              type="number"
              min={1}
              max={16384}
              value={resolved.dimensions}
              onChange={(e) => onChange({ ...draft, connectionId: resolved.connectionId, dimensions: e.target.value })}
            />
          )}
        </Field>
      </div>
    </>
  )
}
