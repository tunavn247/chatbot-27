import { z } from 'zod'

/** CF-03: khớp ràng buộc máy chủ (8–128 ký tự) + nhập lại trùng khớp. */
export const newPasswordSchema = z
  .object({
    newPassword: z.string().min(8, 'Mật khẩu tối thiểu 8 ký tự').max(128, 'Mật khẩu tối đa 128 ký tự'),
    confirm: z.string(),
  })
  .refine((v) => v.newPassword === v.confirm, { message: 'Mật khẩu nhập lại không khớp', path: ['confirm'] })

export const changePasswordSchema = z
  .object({ currentPassword: z.string().min(1, 'Nhập mật khẩu hiện tại') })
  .and(newPasswordSchema)
  .refine((v) => v.newPassword !== v.currentPassword, {
    message: 'Mật khẩu mới phải khác mật khẩu hiện tại',
    path: ['newPassword'],
  })

/** Lỗi zod → `{ field: message }` (lỗi đầu tiên của mỗi trường). */
export function fieldErrors(error: z.ZodError): Record<string, string> {
  const result: Record<string, string> = {}
  for (const issue of error.issues) {
    const key = String(issue.path[0])
    result[key] ??= issue.message
  }
  return result
}
