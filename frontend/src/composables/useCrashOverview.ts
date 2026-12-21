import { computed, onScopeDispose, type Ref } from 'vue'
import { crashApi } from '../api/crashApi'
import type { CrashFilterForm, CrashOverviewResponse, CrashTrendResponse } from '../types/crash'
import { toApiFilters } from '../utils/query'
import { createJankQueryRegion } from './useJankQuery'

/** 统计与趋势独立取消、重试和清空，榜单仍由自己的组件负责。 */
export function useCrashOverview(appId: Ref<string>, filters: Ref<CrashFilterForm>) {
  /** 当前窗口统计。 */
  const summary = createJankQueryRegion<CrashOverviewResponse>()
  /** 当前窗口趋势。 */
  const trend = createJankQueryRegion<CrashTrendResponse>()

  /** 只重试当前统计。 */
  function loadSummary() {
    return summary.run(signal => crashApi.overview(appId.value, toApiFilters(filters.value), signal))
  }

  /** 使用已提交粒度重试趋势。 */
  function loadTrend() {
    return trend.run(signal => crashApi.trend(appId.value, toApiFilters(filters.value), filters.value.interval, signal))
  }

  /** 切换窗口或离开时使旧结果失效。 */
  function reset() {
    summary.reset()
    trend.reset()
  }

  /** 新窗口仅并发读取两区一次。 */
  async function load() {
    reset()
    await Promise.all([loadSummary(), loadTrend()])
    if (summary.error.value || trend.error.value) console.warn('[崩溃概述] 部分区域加载失败')
    else if (summary.data.value && trend.data.value) console.debug('[崩溃概述] 统计和趋势加载完成')
  }

  onScopeDispose(reset)
  return {
    overview: summary.data, trend: trend.data, error: summary.error, trendError: trend.error,
    summaryLoading: summary.loading, trendLoading: trend.loading,
    loading: computed(() => summary.loading.value || trend.loading.value),
    load, loadSummary, loadTrend, reset,
  }
}
