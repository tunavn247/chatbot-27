import { lazy, Suspense, type ReactNode } from 'react'
import { Navigate, Route, Routes, useLocation } from 'react-router'
import { useAuth } from './auth/auth-context'
import { Layout } from './components/Layout'
import { Spinner } from './components/ui'
import { isAdmin } from './lib/roles'
import { ForgotPasswordPage } from './pages/ForgotPasswordPage'
import { LoginPage } from './pages/LoginPage'
import { ResetPasswordPage } from './pages/ResetPasswordPage'

// Tách bundle theo trang (react-markdown chỉ tải khi vào trang chat).
const ChatPage = lazy(() => import('./pages/ChatPage').then((m) => ({ default: m.ChatPage })))
const KnowledgeBasesPage = lazy(() => import('./pages/KnowledgeBasesPage').then((m) => ({ default: m.KnowledgeBasesPage })))
const KnowledgeBaseDetailPage = lazy(() =>
  import('./pages/KnowledgeBaseDetailPage').then((m) => ({ default: m.KnowledgeBaseDetailPage })),
)
const AssistantsPage = lazy(() => import('./pages/AssistantsPage').then((m) => ({ default: m.AssistantsPage })))
const MembersPage = lazy(() => import('./pages/MembersPage').then((m) => ({ default: m.MembersPage })))
const InvitePage = lazy(() => import('./pages/InvitePage').then((m) => ({ default: m.InvitePage })))
const AccountPage = lazy(() => import('./pages/AccountPage').then((m) => ({ default: m.AccountPage })))
const ProvidersPage = lazy(() => import('./pages/ProvidersPage').then((m) => ({ default: m.ProvidersPage })))
const UsagePage = lazy(() => import('./pages/UsagePage').then((m) => ({ default: m.UsagePage })))
const AuditPage = lazy(() => import('./pages/AuditPage').then((m) => ({ default: m.AuditPage })))
const ApiKeysPage = lazy(() => import('./pages/ApiKeysPage').then((m) => ({ default: m.ApiKeysPage })))

function RequireAuth({ children }: { children: ReactNode }) {
  const { status } = useAuth()
  const location = useLocation()
  if (status === 'loading') return <Spinner label="Đang khôi phục phiên đăng nhập…" />
  // Giữ cả query và fragment (link mời /invite#token=… — CF-01).
  if (status === 'anonymous') {
    return <Navigate to="/login" replace state={{ from: location.pathname + location.search + location.hash }} />
  }
  return <Suspense fallback={<Spinner />}>{children}</Suspense>
}

/** CF-02: trang quản trị — MEMBER bị đưa về trang chat (API cũng trả 403). */
function RequireAdmin({ children }: { children: ReactNode }) {
  const { role } = useAuth()
  if (!isAdmin(role)) return <Navigate to="/chat" replace />
  return children
}

export function App() {
  return (
    <Routes>
      <Route path="/login" element={<LoginPage mode="login" />} />
      <Route path="/register" element={<LoginPage mode="register" />} />
      <Route path="/forgot-password" element={<ForgotPasswordPage />} />
      <Route path="/reset-password" element={<ResetPasswordPage />} />
      <Route
        element={
          <RequireAuth>
            <Layout />
          </RequireAuth>
        }
      >
        <Route index element={<Navigate to="/chat" replace />} />
        <Route path="/chat" element={<ChatPage />} />
        <Route path="/chat/:conversationId" element={<ChatPage />} />
        <Route path="/knowledge-bases" element={<RequireAdmin><KnowledgeBasesPage /></RequireAdmin>} />
        <Route path="/knowledge-bases/:id" element={<RequireAdmin><KnowledgeBaseDetailPage /></RequireAdmin>} />
        <Route path="/assistants" element={<RequireAdmin><AssistantsPage /></RequireAdmin>} />
        <Route path="/providers" element={<RequireAdmin><ProvidersPage /></RequireAdmin>} />
        <Route path="/members" element={<RequireAdmin><MembersPage /></RequireAdmin>} />
        <Route path="/usage" element={<RequireAdmin><UsagePage /></RequireAdmin>} />
        <Route path="/api-keys" element={<RequireAdmin><ApiKeysPage /></RequireAdmin>} />
        <Route path="/audit" element={<RequireAdmin><AuditPage /></RequireAdmin>} />
        <Route path="/invite" element={<InvitePage />} />
        <Route path="/account" element={<AccountPage />} />
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  )
}
