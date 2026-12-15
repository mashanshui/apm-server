import { computed } from 'vue'
import { crashApi } from '../api/crashApi'
import type { CrashEventSummary, CrashFilterForm, CrashIssueSummary } from '../types/crash'
import { toApiFilters } from '../utils/query'
import { useCrashPage } from './useCrashPage'

/** 每个问题和筛选窗口各自拥有一组独立的摘要与记录请求。 */
export function useCrashIssueEvents(appId: string, fingerprint: string, filters: CrashFilterForm) {
  /** 路径限定的问题只作用于详情请求。 */
  const scope = { ...filters, fingerprint }
  /** 读取服务端全量统计，不按已加载的事件推算。 */
  const summary = useCrashPage<CrashIssueSummary>(async signal => {
    /** 精确匹配当前指纹，避免混用同类型异常。 */
    const result = await crashApi.issues(appId, toApiFilters(scope), signal)
    return { rows: result.issues.filter(issue => issue.fingerprint === fingerprint), nextCursor: null }
  }, issue => issue.fingerprint)
  /** 记录保留同设备的不同事件，按服务端顺序追加。 */
  const records = useCrashPage<CrashEventSummary>(async (signal, cursor) => {
    /** 当前问题的轻量上报记录。 */
    const result = await crashApi.events(appId, fingerprint, toApiFilters(scope, cursor), signal)
    return { rows: result.events.filter(row => row.fingerprint === fingerprint), nextCursor: result.nextCursor }
  }, row => row.eventId)
  return {
    ...records,
    issue: computed(() => summary.rows.value[0]),
    summaryError: summary.error,
    summaryLoading: summary.loading,
    loadSummary: summary.load,
  }
}
