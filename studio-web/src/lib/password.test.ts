import { describe, expect, it } from 'vitest'
import { changePasswordSchema, fieldErrors, newPasswordSchema } from './password'

function errorsOf(result: ReturnType<typeof newPasswordSchema.safeParse>) {
  return result.success ? {} : fieldErrors(result.error)
}

describe('newPasswordSchema', () => {
  it('accepts a matching password of 8+ characters', () => {
    expect(newPasswordSchema.safeParse({ newPassword: 'mat-khau-1', confirm: 'mat-khau-1' }).success).toBe(true)
  })

  it('rejects short or mismatched passwords', () => {
    expect(errorsOf(newPasswordSchema.safeParse({ newPassword: 'short', confirm: 'short' }))).toEqual({
      newPassword: 'Mật khẩu tối thiểu 8 ký tự',
    })
    expect(errorsOf(newPasswordSchema.safeParse({ newPassword: 'mat-khau-1', confirm: 'mat-khau-2' }))).toEqual({
      confirm: 'Mật khẩu nhập lại không khớp',
    })
  })
})

describe('changePasswordSchema', () => {
  it('requires the current password and a different new one', () => {
    const missing = changePasswordSchema.safeParse({ currentPassword: '', newPassword: 'mat-khau-1', confirm: 'mat-khau-1' })
    expect(missing.success ? {} : fieldErrors(missing.error)).toEqual({ currentPassword: 'Nhập mật khẩu hiện tại' })

    const same = changePasswordSchema.safeParse({
      currentPassword: 'mat-khau-1',
      newPassword: 'mat-khau-1',
      confirm: 'mat-khau-1',
    })
    expect(same.success ? {} : fieldErrors(same.error)).toEqual({
      newPassword: 'Mật khẩu mới phải khác mật khẩu hiện tại',
    })
  })
})
