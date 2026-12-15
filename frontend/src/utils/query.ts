import type { LocationQuery, LocationQueryRaw } from 'vue-router'
import type { CrashFilterForm, CrashQueryFilters, IssuePaging } from '../types/crash'

const queryValue = (query: LocationQuery, key: string): string => {
  const value = query[key]
  return Array.isArray(value) ? String(value[0] ?? '') : String(value ?? '')
}

export function createDefaultFilters(now = new Date()): CrashFilterForm {
  const to = now.toISOString()
  const from = new Date(now.getTime() - 24 * 60 * 60 * 1000).toISOString()
  return {
    from,
    to,
    appVersion: '',
    channel: '',
    environment: '',
    osVersion: '',
    deviceModel: '',
    fingerprint: '',
    interval: 'hour',
  }
}

export function parseFilters(query: LocationQuery): CrashFilterForm {
  const defaults = createDefaultFilters()
  const interval = queryValue(query, 'interval')
  return {
    from: queryValue(query, 'from') || defaults.from,
    to: queryValue(query, 'to') || defaults.to,
    appVersion: queryValue(query, 'appVersion'),
    channel: queryValue(query, 'channel'),
    environment: queryValue(query, 'environment'),
    osVersion: queryValue(query, 'osVersion'),
    deviceModel: queryValue(query, 'deviceModel'),
    fingerprint: queryValue(query, 'fingerprint'),
    interval: interval === 'day' ? 'day' : 'hour',
  }
}

export function filtersToQuery(filters: CrashFilterForm): LocationQueryRaw {
  const query: LocationQueryRaw = {
    from: filters.from,
    to: filters.to,
    interval: filters.interval,
  }
  const optionalFields: Array<keyof Omit<CrashFilterForm, 'from' | 'to' | 'interval'>> = [
    'appVersion',
    'channel',
    'environment',
    'osVersion',
    'deviceModel',
    'fingerprint',
  ]
  for (const field of optionalFields) {
    if (filters[field]) {
      query[field] = filters[field]
    }
  }
  return query
}

export function toApiFilters(filters: CrashFilterForm, cursor?: string): CrashQueryFilters {
  const result: CrashQueryFilters = {
    from: filters.from,
    to: filters.to,
    limit: 50,
    timeoutMs: 2000,
  }
  const optionalFields: Array<keyof Omit<CrashFilterForm, 'from' | 'to' | 'interval'>> = [
    'appVersion',
    'channel',
    'environment',
    'osVersion',
    'deviceModel',
    'fingerprint',
  ]
  for (const field of optionalFields) {
    const value = filters[field]
    if (value) {
      result[field] = value
    }
  }
  if (cursor) {
    result.cursor = cursor
  }
  return result
}

export function cloneFilters(filters: CrashFilterForm): CrashFilterForm {
  return { ...filters }
}

/** 仅从允许的字段恢复列表，其他值回到最近发生时间降序。 */
export function parseIssuePaging(query: LocationQuery): IssuePaging {
  /** 路由中的一基页码。 */
  const page = Number(query.page)
  return {
    page: Number.isInteger(page) && page > 0 && page <= 2147483647 ? page : 1,
    sortBy: query.sortBy === 'eventCount' || query.sortBy === 'affectedDeviceCount' ? query.sortBy : 'lastSeenAt',
    order: query.order === 'asc' ? 'asc' : 'desc',
  }
}

/** 只保存原始筛选和受限来源，详情内改变筛选不会覆盖返回位置。 */
export function issueOrigin(filters: CrashFilterForm, paging?: IssuePaging): LocationQueryRaw {
  /** 保存为带前缀的查询字段，避免与详情筛选冲突。 */
  const original = { ...filtersToQuery(filters), ...paging }
  return { source: paging ? 'issues' : 'overview',
    ...Object.fromEntries(Object.entries(original).map(([key, value]) => ['source_' + key, value])) }
}

/** 限定返回目标和字段，不解析外部地址。 */
export function parseIssueOrigin(query: LocationQuery) {
  if (query.source !== 'overview' && query.source !== 'issues') return null
  /** 去除来源前缀后只提取已知的查询参数。 */
  const original = Object.fromEntries(Object.entries(query).filter(([key]) => key.startsWith('source_'))
    .map(([key, value]) => [key.slice(7), value]))
  if (!original.from || !original.to) return null
  return { filters: parseFilters(original), paging: query.source === 'issues' ? parseIssuePaging(original) : undefined }
}
