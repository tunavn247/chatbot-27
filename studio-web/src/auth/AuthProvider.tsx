import { useQueryClient } from '@tanstack/react-query'
import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react'
import { refreshSession, setAccessToken, setSessionListener } from '@/lib/api/client'
import { authApi } from '@/lib/api/endpoints'
import type { AuthResponse } from '@/lib/api/types'
import { AuthContext, type AuthContextValue, type AuthState } from './auth-context'

const ANONYMOUS: AuthState = { status: 'anonymous', user: null, workspace: null, role: null }

function fromSession(session: AuthResponse): AuthState {
  return { status: 'authenticated', user: session.user, workspace: session.workspace, role: session.role }
}

/**
 * Access token chỉ sống trong bộ nhớ; khi tải trang, khôi phục phiên bằng cookie HttpOnly qua /auth/refresh.
 * Refresh định kỳ trước khi access token hết hạn.
 */
export function AuthProvider({ children }: { children: ReactNode }) {
  const [state, setState] = useState<AuthState>({ ...ANONYMOUS, status: 'loading' })
  const [expiresIn, setExpiresIn] = useState<number | null>(null)
  const queryClient = useQueryClient()

  const apply = useCallback((session: AuthResponse | null) => {
    if (session) {
      setAccessToken(session.accessToken)
      setState(fromSession(session))
      setExpiresIn(session.expiresIn ?? null)
    } else {
      setAccessToken(null)
      setState(ANONYMOUS)
      setExpiresIn(null)
    }
  }, [])

  useEffect(() => {
    setSessionListener(apply)
    void refreshSession().then((session) => apply(session))
    return () => setSessionListener(null)
  }, [apply])

  // Làm mới chủ động ở ~80% thời gian sống của access token.
  useEffect(() => {
    if (!expiresIn) return
    const timer = window.setTimeout(() => void refreshSession(), Math.max(30, expiresIn * 0.8) * 1000)
    return () => window.clearTimeout(timer)
  }, [expiresIn])

  const value = useMemo<AuthContextValue>(
    () => ({
      ...state,
      login: async (email, password) => apply(await authApi.login(email, password)),
      register: async (email, password, displayName) => apply(await authApi.register(email, password, displayName)),
      switchWorkspace: async (workspaceId) => {
        const session = await authApi.switchWorkspace(workspaceId)
        queryClient.clear()
        apply(session)
      },
      changePassword: async (currentPassword, newPassword) =>
        apply(await authApi.changePassword(currentPassword, newPassword)),
      logout: async () => {
        try {
          await authApi.logout()
        } finally {
          apply(null)
          queryClient.clear()
        }
      },
    }),
    [state, apply, queryClient],
  )

  return <AuthContext value={value}>{children}</AuthContext>
}
