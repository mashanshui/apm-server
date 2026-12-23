import { pathSegment, requestJson } from './http'
import type { IssueKey, IssueMember, IssueTracking, IssueUpdate } from '../types/issueTracking'

/** 逐段编码，避免归组字段改变请求路径。 */
function path(key: IssueKey) {
  return `/api/v1/apps/${pathSegment(key.appId)}/issues/${[key.module, key.fingerprintVersion, key.fingerprint].map(pathSegment).join('/')}/tracking`
}

/** 复用会话、CSRF 和统一错误处理。 */
export const issueTrackingApi = {
  /** 当前应用成员。 */
  members(appId: string, signal?: AbortSignal) {
    return requestJson<IssueMember[]>(`/api/v1/apps/${pathSegment(appId)}/members`, { signal })
  },
  /** 最新状态与审计页。 */
  get(key: IssueKey, signal?: AbortSignal) {
    return requestJson<IssueTracking>(path(key), { signal })
  },
  /** 使用读取版本提交，保留服务端冲突错误。 */
  put(key: IssueKey, update: IssueUpdate, signal?: AbortSignal) {
    return requestJson<IssueTracking>(path(key), { method: 'PUT', body: JSON.stringify(update), signal })
  },
}
