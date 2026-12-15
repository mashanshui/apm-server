import { onScopeDispose, ref, type Ref } from 'vue'
import { crashApi, errorMessage, isAbortError } from '../api/crashApi'
import type {
  CrashFilterForm,
  CrashOverviewResponse,
  CrashTrendResponse,
} from '../types/crash'
import { toApiFilters } from '../utils/query'

/** 并发获取崩溃统计和趋势。 */
export function useCrashOverview(appId: Ref<string>, filters: Ref<CrashFilterForm>) {
  /** 统计结果。 */
  const overview = ref<CrashOverviewResponse | null>(null)
  /** 趋势结果。 */
  const trend = ref<CrashTrendResponse | null>(null)
  /** 加载状态。 */
  const loading = ref(false)
  /** 错误提示。 */
  const error = ref<string | null>(null)

  /** 请求序号。 */
  let requestToken = 0
  /** 请求控制器。 */
  let controller: AbortController | null = null

  /** 切换条件时取消上一轮概述查询。 */
  async function load() {
    /** 当前序号。 */
    const token = ++requestToken
    controller?.abort()
    controller = new AbortController()
    overview.value = null
    trend.value = null
    error.value = null
    loading.value = true

    try {
      /** 查询参数。 */
      const requestFilters = toApiFilters(filters.value)
      /** 本轮统计与趋势。 */
      const [overviewResult, trendResult] = await Promise.all([
        crashApi.overview(appId.value, requestFilters, controller.signal),
        crashApi.trend(appId.value, requestFilters, filters.value.interval, controller.signal),
      ])
      if (token !== requestToken) {
        return
      }
      overview.value = overviewResult
      trend.value = trendResult
      console.debug('[CrashOverview] 统计和趋势加载完成')
    } catch (requestError) {
      if (token === requestToken && !isAbortError(requestError)) {
        console.warn('[CrashOverview] 统计或趋势加载失败')
        error.value = errorMessage(requestError)
      }
    } finally {
      if (token === requestToken) {
        loading.value = false
      }
    }
  }

  onScopeDispose(() => {
    requestToken++
    controller?.abort()
  })

  return { overview, trend, loading, error, load }
}
