import type { LocationQuery, RouteLocationRaw } from 'vue-router'
import { jankFiltersToQuery, jankMetricFiltersToQuery, parseJankFilters, parseJankMetricFilters } from './jankQuery'
import { memoryMetricFiltersToQuery, parseMemoryMetricFilters } from './memoryQuery'
import { memoryLeakFiltersToQuery, parseMemoryLeakFilters } from './memoryLeakQuery'

/** 切换应用时将分析页面映射为兼容的目标列表和筛选。 */
export function jankAppSwitchTarget(
  routeName: string | symbol | null | undefined,
  appId: string,
  query: LocationQuery,
): RouteLocationRaw | null {
  const name = String(routeName ?? '')
  if (name === 'jank-metrics') {
    return {
      name: 'jank-metrics',
      params: { appId },
      query: jankMetricFiltersToQuery(parseJankMetricFilters(query)),
    }
  }
  if (name === 'memory-metrics') {
    return {
      name: 'memory-metrics',
      params: { appId },
      query: memoryMetricFiltersToQuery(parseMemoryMetricFilters(query)),
    }
  }
  if (name === 'memory-leak-reports' || (name === 'memory-leak-report-detail' && !query.issueSignature)) {
    // 报告及问题签名属于原应用，其他公共筛选和分页可保留。
    const filters = parseMemoryLeakFilters(query)
    filters.signature = ''
    return {
      name: 'memory-leak-reports',
      params: { appId },
      query: memoryLeakFiltersToQuery(filters),
    }
  }
  if (['memory-leaks', 'memory-leak-issue-detail', 'memory-leak-report-detail'].includes(name)) {
    // 详情属于原应用，切换应用时返回列表并清除原问题签名。
    const filters = parseMemoryLeakFilters(query)
    if (name !== 'memory-leaks') filters.signature = ''
    return {
      name: 'memory-leaks',
      params: { appId },
      query: memoryLeakFiltersToQuery(filters),
    }
  }
  if (['jank-issues', 'jank-issue-events', 'jank-event-detail'].includes(name)) {
    return {
      name: 'jank-issues',
      params: { appId },
      query: jankFiltersToQuery({ ...parseJankFilters(query), fingerprint: '' }),
    }
  }
  return null
}
