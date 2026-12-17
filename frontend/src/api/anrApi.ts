import type { AnrEventDetail, AnrEventPage, AnrFilters, AnrOverview, AnrIssues, AnrTrend, AnrGroup, AnrPage } from '../types/anr'
import { pathSegment, requestJson } from './http'

/** 所有接口只传递显式筛选。 */
export function anrQuery(filters: AnrFilters, cursor?: string): string {
  /** 已固定的绝对时间窗。 */
  const query = new URLSearchParams({ from: filters.from, to: filters.to })
  for (const key of ['appVersion', 'source', 'osVersion', 'deviceModel', 'fingerprint'] as const) {
    if (filters[key]) query.set(key, filters[key])
  }
  if (cursor) query.set('cursor', cursor)
  return query.toString()
}

/** 不将缺失计数显示成零。 */
function counts(...values: number[]) {
  return values.every(value => Number.isSafeInteger(value) && value >= 0)
}

/** 对不完整或错误的响应走区域重试流程。 */
function check(valid: unknown): asserts valid {
  if (!valid) throw new Error('ANR 查询响应无效')
}

/** 校验归组和链接标识。 */
function validGroup(group: AnrGroup) {
  return group && /^[0-9a-f]{64}$/.test(group.fingerprint) && typeof group.summary === 'string'
    && typeof group.fingerprintVersion === 'string' && ['formal', 'temporary', 'single'].includes(group.status)
}

/** 编码应用路径。 */
function base(appId: string) {
  return `/api/v1/apps/${pathSegment(appId)}/anrs`
}

/** 通过公共会话和取消信号读取 ANR。 */
export const anrApi = {
  /** 全窗口计数。 */
  async overview(appId: string, filters: AnrFilters, signal?: AbortSignal) {
    /** 原始统计。 */
    const data = await requestJson<AnrOverview>(`${base(appId)}/overview?${anrQuery(filters)}`, { signal })
    check(counts(data.eventCount, data.deviceCount, data.issueCount))
    return data
  },
  /** UTC 趋势。 */
  async trend(appId: string, filters: AnrFilters, signal?: AbortSignal) {
    /** 分桶结果。 */
    const data = await requestJson<AnrTrend>(`${base(appId)}/trend?${anrQuery(filters)}`, { signal })
    check(['hour', 'day'].includes(data.granularity) && Array.isArray(data.points) && data.points.length <= 49
      && data.points.every(p => Number.isFinite(Date.parse(p.start)) && counts(p.eventCount, p.deviceCount)))
    return data
  },
  /** 按全局顺序返回固定页。 */
  async issues(appId: string, filters: AnrFilters, page: AnrPage, signal?: AbortSignal) {
    /** 不向问题接口传递游标。 */
    const query = new URLSearchParams(anrQuery(filters))
    query.set('page', String(page.page))
    query.set('sortBy', page.sortBy)
    query.set('order', page.order)
    /** 分母和当前问题。 */
    const data = await requestJson<AnrIssues>(`${base(appId)}/issues?${query}`, { signal })
    check(counts(data.issueCount, data.eventCount, data.deviceCount) && Array.isArray(data.issues)
      && data.issues.every(row => validGroup(row.group) && Number.isFinite(Date.parse(row.lastSeenAt))
        && counts(row.eventCount, row.affectedDeviceCount)))
    return data
  },
  /** 上报栏首次与续页均使用 50 条。 */
  async events(appId: string, filters: AnrFilters, cursor?: string, signal?: AbortSignal) {
    /** 当前页不带诊断。 */
    const data = await requestJson<AnrEventPage>(`${base(appId)}/events?${anrQuery(filters, cursor)}&limit=50`, { signal })
    check(Array.isArray(data.events) && data.events.every(row => row.eventId && validGroup(row.group)
      && (!filters.fingerprint || row.group.fingerprint === filters.fingerprint) && Number.isFinite(Date.parse(row.occurredAt)))
      && (data.nextCursor == null || typeof data.nextCursor === 'string'))
    return data
  },
  /** 单独校验直达的事件身份。 */
  async event(appId: string, eventId: string, signal?: AbortSignal) {
    /** 已授权的现场。 */
    const data = await requestJson<AnrEventDetail>(`${base(appId)}/events/${pathSegment(eventId)}`, { signal })
    check(data.metadata?.eventId === eventId && data.anr && validGroup(data.group) && Number.isFinite(Date.parse(data.metadata.occurredAt)))
    return data
  },
}
