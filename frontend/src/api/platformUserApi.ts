import { pathSegment, requestJson } from './http'
import type { ManagementPage, PlatformUser, UserQuery, UserStatus } from '../types/platformUser'

/** 平台管理入口。 */
const base = '/api/v1/admin/users'

/** 平台用户管理请求，不缓存凭据。 */
export const platformUserApi = {
  /** 查询单页。 */
  list({ query, status, page }: UserQuery, signal?: AbortSignal) {
    /** 省略未选的过滤项。 */
    const params = new URLSearchParams({ page: String(page), size: '20' })
    if (query.trim()) params.set('query', query.trim())
    if (status) params.set('status', status)
    return requestJson<ManagementPage<PlatformUser>>(base + '?' + params, { signal })
  },
  /** 创建账号。 */
  create(email: string, displayName: string, password: string, signal?: AbortSignal) {
    return requestJson<PlatformUser>(base, { method: 'POST', body: JSON.stringify({ email, displayName, password }), signal })
  },
  /** 修改名称。 */
  rename(id: string, displayName: string, signal?: AbortSignal) {
    return requestJson<PlatformUser>(base + '/' + pathSegment(id), { method: 'PATCH', body: JSON.stringify({ displayName }), signal })
  },
  /** 重置登录密码。 */
  reset(id: string, password: string, signal?: AbortSignal) {
    return requestJson<void>(base + '/' + pathSegment(id) + '/reset-password', {
      method: 'POST', body: JSON.stringify({ password }), signal,
    })
  },
  /** 切换状态。 */
  status(id: string, status: UserStatus, signal?: AbortSignal) {
    return requestJson<PlatformUser>(base + '/' + pathSegment(id) + '/status', {
      method: 'PATCH', body: JSON.stringify({ status }), signal,
    })
  },
}
