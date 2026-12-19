import { computed, type Ref } from 'vue'
import { jankApi } from '../api/jankApi'
import type { JankFilterForm, JankIssueResponse, JankOverviewResponse, JankTrendResponse } from '../types/jank'
import { issueOrder, toJankApiFilters } from '../utils/jankQuery'
import { createJankQueryRegion } from './useJankQuery'

/** 三个区域独立取消、重试和清空。 */
export function useJankIssues(
  app: Ref<string>,
  filters: Ref<JankFilterForm>,
  order: Ref<ReturnType<typeof issueOrder>>,
  summary: Ref<boolean>,
) {
  /** 概述。 */
  const overview = createJankQueryRegion<JankOverviewResponse>()
  /** 趋势。 */
  const trend = createJankQueryRegion<JankTrendResponse>()
  /** 当前页。 */
  const page = createJankQueryRegion<JankIssueResponse>()
  /** 共享筛选条件。 */
  const params = computed(() => ({ ...toJankApiFilters(filters.value), limit: undefined }))
  /** 独立刷新概述。 */
  function loadOverview() {
    if (!overview.loading.value) return overview.run((signal) => jankApi.overview(app.value, params.value, signal))
  }
  /** 独立刷新趋势。 */
  function loadTrend() {
    if (!trend.loading.value)
      return trend.run((signal) => jankApi.trend(app.value, params.value, filters.value.interval, signal))
  }
  /** 页码请求不传游标或 limit。 */
  function loadIssues() {
    if (!page.loading.value)
      return page.run((signal) => jankApi.issues(app.value, { ...params.value, ...order.value }, signal))
  }
  /** 清除上一应用和上一筛选的内容。 */
  function cancel() {
    overview.reset()
    trend.reset()
    page.reset()
  }
  /** 概述并发请求，列表只加载一页。 */
  function load() {
    cancel()
    console.debug('[卡顿] 加载问题页', order.value.page)
    return Promise.all(summary.value ? [loadOverview(), loadTrend(), loadIssues()] : [loadIssues()])
  }
  return {
    overview: overview.data,
    overviewLoading: overview.loading,
    overviewError: overview.error,
    trend: trend.data,
    trendLoading: trend.loading,
    trendError: trend.error,
    issues: computed(() => page.data.value?.issues ?? []),
    count: computed(() => page.data.value?.issueCount ?? 0),
    issuesLoading: page.loading,
    issuesError: page.error,
    loading: page.loading,
    load,
    loadOverview,
    loadTrend,
    loadIssues,
    cancel,
  }
}
