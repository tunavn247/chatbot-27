import { createContext, useContext } from 'react'
import type { UserInfo, WorkspaceInfo } from '@/lib/api/types'

export interface AuthState {
  status: 'loading' | 'authenticated' | 'anonymous'
  user: UserInfo | null
  workspace: WorkspaceInfo | null
  role: string | null
}

export interface AuthContextValue extends AuthState {
  login: (email: string, password: string) => Promise<void>
  register: (email: string, password: string, displayName: string) => Promise<void>
  logout: () => Promise<void>
  /** CF-01: đổi workspace — phiên mới, xoá cache (dữ liệu theo workspace). */
  switchWorkspace: (workspaceId: string) => Promise<void>
  /** CF-03: đổi mật khẩu — mọi thiết bị khác bị đăng xuất, thiết bị này nhận phiên mới. */
  changePassword: (currentPassword: string, newPassword: string) => Promise<void>
}

export const AuthContext = createContext<AuthContextValue | null>(null)

export function useAuth(): AuthContextValue {
  const value = useContext(AuthContext)
  if (!value) throw new Error('useAuth phải nằm trong <AuthProvider>')
  return value
}
