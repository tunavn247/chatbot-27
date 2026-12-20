import { memo, useMemo } from 'react'
import Markdown, { type Components } from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { citationIndex, linkCitations } from '@/lib/citations'

/**
 * Render câu trả lời markdown (không cho HTML thô — react-markdown mặc định an toàn) và biến `[n]` thành chip
 * trích dẫn bấm được. Link ngoài mở tab mới với rel=noopener.
 */
export const AnswerMarkdown = memo(function AnswerMarkdown({
  content,
  sourceCount,
  onCite,
}: {
  content: string
  sourceCount: number
  onCite: (index: number) => void
}) {
  const text = useMemo(
    () => linkCitations(content, new Set(Array.from({ length: sourceCount }, (_, i) => i + 1))),
    [content, sourceCount],
  )
  const components = useMemo<Components>(
    () => ({
      a({ href, children }) {
        const index = citationIndex(href)
        if (index !== null) {
          return (
            <button
              type="button"
              onClick={() => onCite(index)}
              className="mx-0.5 inline-flex h-5 min-w-5 items-center justify-center rounded-md bg-brand-100 px-1 align-text-top text-[11px] font-semibold text-brand-700 hover:bg-brand-500 hover:text-white"
              aria-label={`Nguồn ${index}`}
            >
              {index}
            </button>
          )
        }
        return (
          <a href={href} target="_blank" rel="noopener noreferrer">
            {children}
          </a>
        )
      },
    }),
    [onCite],
  )
  return (
    <div className="prose-chat">
      <Markdown remarkPlugins={[remarkGfm]} components={components}>
        {text}
      </Markdown>
    </div>
  )
})
