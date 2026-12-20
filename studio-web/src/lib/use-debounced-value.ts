import { useEffect, useState } from 'react'

/** Giá trị trễ `delayMs` sau lần đổi cuối (vd. ô tìm kiếm — chỉ gọi API khi người dùng ngừng gõ). */
export function useDebouncedValue<T>(value: T, delayMs: number): T {
  const [debounced, setDebounced] = useState(value)
  useEffect(() => {
    const timer = window.setTimeout(() => setDebounced(value), delayMs)
    return () => window.clearTimeout(timer)
  }, [value, delayMs])
  return debounced
}
