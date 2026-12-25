import { pathSegment, requestJson } from './http'
import type { ManagementPage } from '../types/platformUser'
import type { AppRole } from '../types/app'
import type { MemberQuery, AppMember } from '../types/appMember'

/** 按单个路径段编码。 */
function base(id: string) {
  return '/api/v1/apps/' + pathSegment(id) + '/members'
}

/** 仅操作指定应用的成员关系。 */
export const appMemberApi = {
  /** 管理页包含停用账号。 */
  list(id: string, { query, status, role, page }: MemberQuery, signal?: AbortSignal) {
    /** 仅提交已选条件。 */
    const params = new URLSearchParams({ page: String(page), size: '20' })
    if (query.trim()) params.set('query', query.trim())
    if (status) params.set('status', status)
    if (role) params.set('role', role)
    return requestJson<ManagementPage<AppMember>>(base(id) + '/manage?' + params, { signal })
  },
  /** 按精确邮箱添加。 */
  add(id: string, email: string, role: AppRole, signal?: AbortSignal) {
    return requestJson<AppMember>(base(id), { method: 'POST', body: JSON.stringify({ email, role }), signal })
  },
  /** 修改角色。 */
  change(id: string, user: string, role: AppRole, signal?: AbortSignal) {
    return requestJson<AppMember>(base(id) + '/' + pathSegment(user), {
      method: 'PATCH', body: JSON.stringify({ role }), signal,
    })
  },
  /** 移除成员。 */
  remove(id: string, user: string, signal?: AbortSignal) {
    return requestJson<void>(base(id) + '/' + pathSegment(user), { method: 'DELETE', signal })
  },
}
