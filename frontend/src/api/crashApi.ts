import type {
  CrashEventDetailResponse,
  CrashEventListResponse,
  CrashPayload,
  CrashIssueResponse,
  CrashIssuePage,
  IssuePaging,
  CrashOverviewResponse,
  CrashQueryFilters,
  CrashTrendResponse,
} from '../types/crash'
import { ApiError, errorMessage as sharedErrorMessage, isAbortError as sharedIsAbortError, pathSegment, requestJson as request } from './http'
import { validDiagnostics, validNativeCurrent, validStackFrame } from './crashDiagnostics'

export { ApiError as CrashApiError }

const queryKeys: Array<keyof CrashQueryFilters> = [
  'from',
  'to',
  'appVersion',
  'channel',
  'environment',
  'osVersion',
  'deviceModel',
  'fingerprint',
  'limit',
  'cursor',
  'timeoutMs',
]

export function buildQueryParams(filters: CrashQueryFilters = {}): URLSearchParams {
  const params = new URLSearchParams()
  for (const key of queryKeys) {
    const value = filters[key]
    if (value !== undefined && value !== null && value !== '') {
      params.set(key, String(value))
    }
  }
  return params
}

async function requestJson<T>(
  appId: string,
  path: string,
  filters: CrashQueryFilters = {},
  signal?: AbortSignal,
  extraParams: Record<string, string> = {},
): Promise<T> {
  const query = buildQueryParams(filters)
  for (const [key, value] of Object.entries(extraParams)) {
    query.set(key, value)
  }
  const queryText = query.toString()
  return request<T>(`${path}${queryText ? `?${queryText}` : ''}`, { signal })
}

/** 页码和游标响应使用相同的归组约束。 */
function validateIssues(result: CrashIssueResponse) {
  if (!Array.isArray(result.issues) || !result.issues.every(item => validGrouping(item.groupingKind) && (item.groupingKind !== 'temporary' || Boolean(item.buildId)))) throw protocolError()
}

export const crashApi = {
  /** 页码模式使用固定页长，不发送上报游标或自定义页长。 */
  async issuePage(appId: string, filters: CrashQueryFilters, paging: IssuePaging, signal?: AbortSignal) {
    /** 按服务器全局排序返回的单页。 */
    const result = await requestJson<CrashIssuePage>(
      appId, `/api/v1/apps/${pathSegment(appId)}/crashes/issues`,
      { ...filters, cursor: undefined, limit: undefined }, signal,
      { ...paging, page: String(paging.page) },
    )
    validateIssues(result)
    if (result.issues.length > 20 || [result.totalIssues, result.totalEvents, result.totalAffectedDevices]
      .some(value => !Number.isSafeInteger(value) || value < 0)) throw protocolError()
    return result
  },

  overview(appId: string, filters: CrashQueryFilters, signal?: AbortSignal) {
    return requestJson<CrashOverviewResponse>(
      appId,
      `/api/v1/apps/${pathSegment(appId)}/crashes/overview`,
      filters,
      signal,
    )
  },

  trend(
    appId: string,
    filters: CrashQueryFilters,
    interval: 'hour' | 'day' = 'hour',
    signal?: AbortSignal,
  ) {
    return requestJson<CrashTrendResponse>(
      appId,
      `/api/v1/apps/${pathSegment(appId)}/crashes/trend`,
      filters,
      signal,
      { interval },
    )
  },

  async issues(appId: string, filters: CrashQueryFilters, signal?: AbortSignal) {
    const result = await requestJson<CrashIssueResponse>(
      appId,
      `/api/v1/apps/${pathSegment(appId)}/crashes/issues`,
      filters,
      signal,
    )
    validateIssues(result)
    return result
  },

  async events(
    appId: string,
    fingerprint: string,
    filters: CrashQueryFilters,
    signal?: AbortSignal,
  ) {
    const result = await requestJson<CrashEventListResponse>(
      appId,
      `/api/v1/apps/${pathSegment(appId)}/crashes/issues/${pathSegment(fingerprint)}/events`,
      filters,
      signal,
    )
    if (!Array.isArray(result.events) || !result.events.every(item => validGrouping(item.groupingKind) && validStatus(item.symbolicationStatus))) throw protocolError()
    return result
  },

  async event(appId: string, eventId: string, signal?: AbortSignal) {
    const result = await requestJson<CrashEventDetailResponse>(
      appId,
      `/api/v1/apps/${pathSegment(appId)}/crashes/events/${pathSegment(eventId)}`,
      {},
      signal,
    )
    return requireCurrentCrash(result)
  },
}

export function isAbortError(error: unknown): boolean {
  return sharedIsAbortError(error)
}

export function errorMessage(error: unknown): string {
  return sharedErrorMessage(error)
}

/** 不对旧响应作字段转换，协调切换错误直接显示为协议错误。 */
function protocolError(): Error { return new ApiError({ status: 502, code: 'PROTOCOL_INVALID', message: '协议错误：服务端 Crash 契约不受支持，请核对组件版本。' }) }
/** 限定当前归组类别。 */
function validGrouping(value: unknown): boolean { return value === 'temporary' || value === 'resolved' }
/** 限定当前持久化三态。 */
function validStatus(value: unknown): boolean { return ['pending', 'failed', 'symbolicated'].includes(String(value)) }
/** 原始副本和当前原始链采用同一协议，不能包含重复诊断或 Native 材料。 */
function validChain(value: CrashPayload): boolean {
  return value?.kind === 'jvm' && value.fatal === true && !('nativeCrash' in value) && !('diagnostics' in value)
    && Array.isArray(value.throwableChain) && value.throwableChain.length > 0
    && value.throwableChain.every(node => typeof node?.type === 'string'
      && (node.message == null || typeof node.message === 'string')
      && Array.isArray(node.frames) && node.frames.every(validStackFrame))
}

/** 校验当前栈、可选原始副本及实际来源，拒绝旧格式。 */
export function requireCurrentCrash(value: CrashEventDetailResponse): CrashEventDetailResponse {
  if (!value || 'rawCrash' in value || 'symbolicatedStackText' in value || !validStatus(value.symbolicationStatus)
      || !validGrouping(value.groupingKind) || typeof value.crashKind !== 'string' || typeof value.fatal !== 'boolean') throw protocolError()
  if (value.crashKind === 'native') {
    if (value.rawStack != null || !value.fatal || value.groupingKind !== 'temporary' || value.symbolFileId != null || value.symbolFileRevision != null
        || value.symbolFileSha256 != null) throw protocolError()
    if (value.stack?.format === 'native_stack') {
      if (!validNativeCurrent(value.stack.content) || !validDiagnostics(value.diagnostics, value.stack.content)) throw protocolError()
      const frames = value.stack.content.backtrace.frames
      const waiting = frames.some(frame => frame.resolution.status === 'pending' || frame.resolution.retryAt != null)
      const expected = !frames.length || waiting ? 'pending' : frames.every(frame => frame.resolution.status === 'symbolicated') ? 'symbolicated' : 'failed'
      if (value.symbolicationStatus !== expected || !frames.length && value.symbolicationReason !== 'capture_stack_unavailable'
          || expected === 'symbolicated' && (!value.processedAt || !Number.isFinite(Date.parse(value.processedAt)))) throw protocolError()
      const counts = value.nativeFrameCounts
      if (!counts || counts.symbolicated !== frames.filter(frame => frame.resolution.status === 'symbolicated').length
          || counts.pending !== frames.filter(frame => frame.resolution.status === 'pending').length
          || counts.failed !== frames.filter(frame => frame.resolution.status === 'failed').length
          || counts.notApplicable !== frames.filter(frame => frame.resolution.status === 'not_applicable').length) throw protocolError()
    } else throw protocolError()
    return value
  }
  if (value.rawStack != null && !validChain(value.rawStack)) throw protocolError()
  if (value.crashKind !== 'jvm' || !value.fatal) throw protocolError()
  if (value.symbolicationStatus === 'symbolicated') {
    if (value.groupingKind !== 'resolved' || value.stack?.format !== 'retrace_text' || typeof value.stack.content !== 'string' || !value.stack.content.trim()
        || !value.symbolFileId || !Number.isInteger(value.symbolFileRevision) || (value.symbolFileRevision ?? 0) < 1
        || !/^[a-f0-9]{64}$/.test(value.symbolFileSha256 ?? '') || !value.processedAt) throw protocolError()
  } else if (value.groupingKind !== 'temporary' || value.stack?.format !== 'raw_chain'
      || !validChain(value.stack.content)) throw protocolError()
  if (!validDiagnostics(value.diagnostics)) throw protocolError()
  return value
}
