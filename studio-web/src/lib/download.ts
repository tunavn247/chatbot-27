/**
 * CF-14: tên tệp từ header `Content-Disposition`. Ưu tiên `filename*` (RFC 5987, UTF-8 — giữ tiếng Việt), sau đó
 * `filename`; bỏ ký tự đường dẫn để tên an toàn khi lưu. Không có/không đọc được → `fallback`.
 */
export function filenameFromContentDisposition(header: string | null, fallback: string): string {
  if (!header) return fallback
  const extended = /filename\*\s*=\s*([^']*)'[^']*'([^;]+)/i.exec(header)
  if (extended) {
    const charset = extended[1]?.trim().toLowerCase()
    const value = extended[2]?.trim() ?? ''
    if (charset === 'utf-8') {
      try {
        return sanitize(decodeURIComponent(value)) || fallback
      } catch {
        // percent-encoding hỏng → thử `filename`
      }
    }
  }
  const plain = /filename\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^;]+))/i.exec(header)
  const value = plain?.[1]?.replace(/\\(.)/g, '$1') ?? plain?.[2]?.trim()
  return (value && sanitize(value)) || fallback
}

function sanitize(name: string): string {
  return name.replace(/[/\\]/g, '-').trim()
}

/** Lưu blob thành tệp tải về (link tạm + object URL, thu hồi ngay sau khi kích hoạt). */
export function saveBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob)
  try {
    const link = document.createElement('a')
    link.href = url
    link.download = filename
    document.body.append(link)
    link.click()
    link.remove()
  } finally {
    // Trình duyệt đã nhận yêu cầu tải khi click() trả về; trì hoãn một nhịp cho chắc với Safari cũ.
    window.setTimeout(() => URL.revokeObjectURL(url), 0)
  }
}
