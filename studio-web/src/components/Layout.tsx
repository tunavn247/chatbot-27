import { clsx } from 'clsx'
import { useQuery } from '@tanstack/react-query'
import { BarChart3, Bot, BookOpen, KeyRound, KeySquare, LogOut, MessageSquare, ScrollText, UserCog, Users } from 'lucide-react'
import { Suspense } from 'react'
import { Link, NavLink, Outlet, useNavigate } from 'react-router'
import { useAuth } from '@/auth/auth-context'
import { Select, Spinner } from '@/components/ui'
import { authApi } from '@/lib/api/endpoints'
import { queryKeys } from '@/lib/queries'
import { isAdmin, roleLabel } from '@/lib/roles'

const nav = [
  { to: '/chat', label: 'Trò chuyện', icon: MessageSquare, adminOnly: false },
  { to: '/knowledge-bases', label: 'Kho tài liệu', icon: BookOpen, adminOnly: true },
  { to: '/assistants', label: 'Trợ lý', icon: Bot, adminOnly: true },
  { to: '/providers', label: 'Nhà cung cấp AI', icon: KeyRound, adminOnly: true },
  { to: '/members', label: 'Thành viên', icon: Users, adminOnly: true },
  { to: '/usage', label: 'Sử dụng & chi phí', icon: BarChart3, adminOnly: true },
  { to: '/api-keys', label: 'API & tích hợp', icon: KeySquare, adminOnly: true },
  { to: '/audit', label: 'Nhật ký hoạt động', icon: ScrollText, adminOnly: true },
]

export function Layout() {
  const { user, workspace, role, logout, switchWorkspace } = useAuth()
  const navigate = useNavigate()
  const workspaces = useQuery({ queryKey: queryKeys.workspaces, queryFn: authApi.workspaces })
  const items = nav.filter((item) => !item.adminOnly || isAdmin(role))
  return (
    <div className="flex h-full">
      <aside className="flex w-60 shrink-0 flex-col border-r border-slate-200 bg-white">
        <div className="flex items-center gap-2 px-4 py-4">
          <img src="/favicon.svg" alt="" className="size-7" />
          <div>
            <p className="text-sm font-semibold">Tuna Studio</p>
            <p className="max-w-40 truncate text-xs text-slate-500">{workspace?.name ?? 'Workspace'}</p>
            {role && <p className="text-[11px] text-slate-400">{roleLabel(role)}</p>}
          </div>
        </div>
        {(workspaces.data?.length ?? 0) > 1 && (
          <div className="px-4 pb-3">
            <Select
              aria-label="Chuyển workspace"
              value={workspace?.id ?? ''}
              onChange={(e) => {
                void switchWorkspace(e.target.value).then(() => navigate('/chat'))
              }}
            >
              {workspaces.data?.map((w) => (
                <option key={w.id} value={w.id}>
                  {w.name} · {roleLabel(w.role)}
                </option>
              ))}
            </Select>
          </div>
        )}
        <nav className="flex-1 space-y-1 px-2">
          {items.map(({ to, label, icon: Icon }) => (
            <NavLink
              key={to}
              to={to}
              className={({ isActive }) =>
                clsx(
                  'flex items-center gap-2 rounded-lg px-3 py-2 text-sm font-medium',
                  isActive ? 'bg-brand-50 text-brand-700' : 'text-slate-600 hover:bg-slate-100',
                )
              }
            >
              <Icon className="size-4" aria-hidden />
              {label}
            </NavLink>
          ))}
        </nav>
        <div className="border-t border-slate-200 p-3">
          <p className="truncate text-sm font-medium">{user?.displayName}</p>
          <p className="truncate text-xs text-slate-500">{user?.email}</p>
          <div className="mt-2 flex items-center gap-4">
            <Link to="/account" className="flex items-center gap-2 text-xs text-slate-500 hover:text-slate-900">
              <UserCog className="size-3.5" /> Tài khoản
            </Link>
            <button
              type="button"
              onClick={() => void logout()}
              className="flex items-center gap-2 text-xs text-slate-500 hover:text-slate-900"
            >
              <LogOut className="size-3.5" /> Đăng xuất
            </button>
          </div>
        </div>
      </aside>
      <main className="min-w-0 flex-1 overflow-y-auto">
        <Suspense fallback={<Spinner />}>
          <Outlet />
        </Suspense>
      </main>
    </div>
  )
}
