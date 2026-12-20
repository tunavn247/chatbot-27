/** Xác nhận thao tác phá huỷ (M0 dùng hộp thoại trình duyệt; M2 thay bằng modal riêng). */
export function confirmAction(message: string): boolean {
  return window.confirm(message)
}
