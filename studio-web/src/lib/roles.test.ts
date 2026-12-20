import { describe, expect, it } from 'vitest'
import { canChangeRole, canRemoveMember, invitableRoles, isAdmin, roleLabel } from './roles'

describe('roles', () => {
  it('only OWNER and ADMIN manage the workspace', () => {
    expect(isAdmin('OWNER')).toBe(true)
    expect(isAdmin('ADMIN')).toBe(true)
    expect(isAdmin('MEMBER')).toBe(false)
    expect(isAdmin(null)).toBe(false)
    expect(isAdmin('owner')).toBe(false)
  })

  it('labels roles in Vietnamese', () => {
    expect(roleLabel('MEMBER')).toBe('Thành viên')
    expect(roleLabel('UNKNOWN')).toBe('')
    expect(roleLabel(null)).toBe('')
  })
})

describe('member management rules', () => {
  it('lets only the owner invite admins', () => {
    expect(invitableRoles('OWNER')).toEqual(['MEMBER', 'ADMIN'])
    expect(invitableRoles('ADMIN')).toEqual(['MEMBER'])
    expect(invitableRoles('MEMBER')).toEqual([])
  })

  it('lets only the owner change roles, never of the owner or self', () => {
    expect(canChangeRole('OWNER', 'MEMBER', false)).toBe(true)
    expect(canChangeRole('OWNER', 'ADMIN', false)).toBe(true)
    expect(canChangeRole('OWNER', 'OWNER', true)).toBe(false)
    expect(canChangeRole('ADMIN', 'MEMBER', false)).toBe(false)
  })

  it('lets admins remove members but only the owner remove admins', () => {
    expect(canRemoveMember('ADMIN', 'MEMBER', false)).toBe(true)
    expect(canRemoveMember('ADMIN', 'ADMIN', false)).toBe(false)
    expect(canRemoveMember('OWNER', 'ADMIN', false)).toBe(true)
    expect(canRemoveMember('OWNER', 'OWNER', true)).toBe(false)
    expect(canRemoveMember('ADMIN', 'ADMIN', true)).toBe(false)
    expect(canRemoveMember('MEMBER', 'MEMBER', false)).toBe(false)
  })
})
