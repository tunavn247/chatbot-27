/** CF-02: OWNER/ADMIN quản trị, MEMBER chỉ chat (khớp SecurityConfig của platform-api). */
export type WorkspaceRole = 'OWNER' | 'ADMIN' | 'MEMBER'

const LABELS: Record<WorkspaceRole, string> = {
  OWNER: 'Chủ sở hữu',
  ADMIN: 'Quản trị viên',
  MEMBER: 'Thành viên',
}

export function isAdmin(role: string | null | undefined): boolean {
  return role === 'OWNER' || role === 'ADMIN'
}

export function roleLabel(role: string | null | undefined): string {
  return role && role in LABELS ? LABELS[role as WorkspaceRole] : ''
}

// Quy tắc UI khớp TeamService (backend vẫn là nơi quyết định): ADMIN mời/xoá MEMBER; chỉ OWNER mời ADMIN, đổi vai trò,
// xoá ADMIN; không ai đổi/xoá OWNER hay chính mình.
export function invitableRoles(actor: string | null | undefined): WorkspaceRole[] {
  if (actor === 'OWNER') return ['MEMBER', 'ADMIN']
  return isAdmin(actor) ? ['MEMBER'] : []
}

export function canChangeRole(actor: string | null | undefined, target: string, isSelf: boolean): boolean {
  return actor === 'OWNER' && !isSelf && target !== 'OWNER'
}

export function canRemoveMember(actor: string | null | undefined, target: string, isSelf: boolean): boolean {
  if (!isAdmin(actor) || isSelf || target === 'OWNER') return false
  return target !== 'ADMIN' || actor === 'OWNER'
}
