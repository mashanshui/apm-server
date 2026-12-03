import type {
  MemoryLeakIssuesResponse,
  MemoryLeakReportDetail,
  MemoryLeakReportsResponse,
  MemoryLeakQueryFilters,
  MemoryLeakTrendResponse,
} from '../types/memoryLeak'
import {
  ApiError,
  errorMessage as sharedErrorMessage,
  isAbortError as sharedIsAbortError,
  pathSegment,
  requestJson as request,
} from './http'

export { ApiError as MemoryLeakApiError }

const commonQueryKeys = [
  'from', 'to', 'appVersion', 'deviceModel', 'processName', 'scene', 'manufacturer', 'sdkInt',
  'dumpReason', 'anonymousDeviceId', 'signature', 'keyword',
] as const

const issueQueryKeys = [...commonQueryKeys, 'page', 'pageSize', 'sort', 'order'] as const
const trendQueryKeys = [...commonQueryKeys, 'interval'] as const
/** 应用报告列表允许可选签名和关键词。 */
const allReportQueryKeys = [...commonQueryKeys, 'page', 'pageSize'] as const
/** 报告列表签名来自路径，只允许公共筛选和分页参数。 */
const reportQueryKeys = [...commonQueryKeys.filter((key) => key !== 'signature'), 'page', 'pageSize'] as const

type QueryEndpoint = 'issues' | 'trend' | 'reports' | 'allReports'

/** 将各查询入口支持的筛选编码为 URL 参数。 */
export function buildMemoryLeakQueryParams(
  filters: MemoryLeakQueryFilters = {}, endpoint: QueryEndpoint = 'issues',
): URLSearchParams {
  const params = new URLSearchParams()
  const values = filters as Record<string, unknown>
  const keys = endpoint === 'trend' ? trendQueryKeys : endpoint === 'reports' ? reportQueryKeys
    : endpoint === 'allReports' ? allReportQueryKeys : issueQueryKeys
  for (const key of keys) {
    const value = values[key]
    if (value !== undefined && value !== null && value !== '') {
      params.set(key, String(value))
    }
  }
  return params
}

/** 复用统一 HTTP 客户端发起带白名单参数的查询。 */
function query<T>(path: string, filters: MemoryLeakQueryFilters, endpoint: QueryEndpoint, signal?: AbortSignal): Promise<T> {
  const text = buildMemoryLeakQueryParams(filters, endpoint).toString()
  return request<T>(`${path}${text ? `?${text}` : ''}`, { signal })
}

export const memoryLeakApi = {
  issues(appId: string, filters: MemoryLeakQueryFilters, signal?: AbortSignal) {
    return query<MemoryLeakIssuesResponse>(
      `/api/v1/apps/${pathSegment(appId)}/memory-leaks/issues`, filters, 'issues', signal,
    )
  },

  trend(appId: string, filters: MemoryLeakQueryFilters, signal?: AbortSignal) {
    return query<MemoryLeakTrendResponse>(
      `/api/v1/apps/${pathSegment(appId)}/memory-leaks/trend`, filters, 'trend', signal,
    )
  },

  /** 查询当前应用的报告分页。 */
  allReports(appId: string, filters: MemoryLeakQueryFilters, signal?: AbortSignal) {
    return query<MemoryLeakReportsResponse>(
      `/api/v1/apps/${pathSegment(appId)}/memory-leaks/reports`, filters, 'allReports', signal,
    )
  },

  /** 查询指定问题下的报告分页。 */
  reports(appId: string, signature: string, filters: MemoryLeakQueryFilters, signal?: AbortSignal) {
    return query<MemoryLeakReportsResponse>(
      `/api/v1/apps/${pathSegment(appId)}/memory-leaks/issues/${pathSegment(signature)}/reports`, filters, 'reports', signal,
    )
  },

  /** 精确读取一份报告详情。 */
  report(appId: string, eventId: string, signal?: AbortSignal) {
    return request<MemoryLeakReportDetail>(
      `/api/v1/apps/${pathSegment(appId)}/memory-leaks/reports/${pathSegment(eventId)}`, { signal },
    )
  },
}

export function isAbortError(error: unknown): boolean {
  return sharedIsAbortError(error)
}

export function errorMessage(error: unknown): string {
  return sharedErrorMessage(error)
}
