<script setup lang="ts">
import AnalysisReturn from '../components/AnalysisReturn.vue'
import { computed, onBeforeUnmount, watch } from 'vue'
import { useRoute, type LocationQueryRaw } from 'vue-router'
import { memoryLeakApi } from '../api/memoryLeakApi'
import AppLayout from '../components/AppLayout.vue'
import CopyableValue from '../components/CopyableValue.vue'
import MemoryReportContent from '../components/MemoryReportContent.vue'
import StatusMessage from '../components/StatusMessage.vue'
import TruncatedId from '../components/TruncatedId.vue'
import { createJankQueryRegion } from '../composables/useJankQuery'
import type { MemoryLeakReportDetail } from '../types/memoryLeak'
import { isTrackedMemoryLeakReason } from '../utils/memoryLeakReport'
import { formatDateTime } from '../utils/format'

/** 当前路由。 */
const route = useRoute()
/** 当前应用身份。 */
const appId = computed(() => String(route.params.appId))
/** 当前报告事件身份。 */
const eventId = computed(() => String(route.params.eventId))
/** 独立请求区域，避免路由变化后旧响应覆盖当前报告。 */
const detail = createJankQueryRegion<MemoryLeakReportDetail>()
/** 从问题详情进入时记住原问题，不能把列表筛选签名误认为来源问题。 */
const sourceSignature = computed(() => {
  /** 从路由查询中取得来源签名。 */
  const value = route.query.issueSignature
  /** 旧链接可能指向已排除的阈值告警，只恢复当前报告中有效的问题入口。 */
  const signature = Array.isArray(value) ? value[0] : value
  return signature && detail.data.value?.paths.some(path =>
    path.signature === signature && isTrackedMemoryLeakReason(path.leakReason)) ? signature : undefined
})
/** 应用报告列表使用独立来源标记。 */
const fromReportList = computed(() => {
  /** 对重复查询参数只读取首个值。 */
  const value = route.query.fromReportList
  return (Array.isArray(value) ? value[0] : value) === '1'
})
/** 返回上级页面时保留的筛选。 */
const returnQuery = computed<LocationQueryRaw>(() => {
  /** 剔除报告页私有的来源签名。 */
  const query: LocationQueryRaw = { ...route.query }
  delete query.issueSignature
  delete query.fromReportList
  return query
})
/** 按来源优先返回问题详情、应用报告列表或问题列表。 */
const backTarget = computed(() => sourceSignature.value
  ? { name: 'memory-leak-issue-detail', params: { appId: appId.value, signature: sourceSignature.value }, query: returnQuery.value }
  : fromReportList.value
  ? { name: 'memory-leak-reports', params: { appId: appId.value }, query: returnQuery.value }
  : { name: 'memory-leaks', params: { appId: appId.value }, query: returnQuery.value })
/** 返回入口的页面名称，按真实来源区分问题详情、全部报告或泄漏问题。 */
const backLabel = computed(() => sourceSignature.value ? '问题详情' : fromReportList.value ? '全部报告' : '泄漏问题')

/** 加载单份报告并记录结果，不输出报告正文。 */
async function load(): Promise<void> {
  await detail.run(async (signal) => {
    try {
      /** 后端返回的报告详情。 */
      const result = await memoryLeakApi.report(appId.value, eventId.value, signal)
      console.debug('[MemoryLeakReportDetail] 报告已加载', { paths: result.paths.length })
      return result
    } catch (error) {
      if (!(error instanceof DOMException && error.name === 'AbortError')) console.warn('[MemoryLeakReportDetail] 报告加载失败', error)
      throw error
    }
  })
}
watch([appId, eventId], () => { detail.reset(); void load() }, { immediate: true })
onBeforeUnmount(detail.cancel)
</script>

<template>
  <AppLayout :app-id="appId">
    <div class="breadcrumb"><RouterLink :to="backTarget">{{ backLabel }}</RouterLink><span class="breadcrumb-separator">/</span><span>报告详情</span></div>
    <header class="page-header">
      <div class="report-header-main">
        <h1>内存报告详情</h1>
        <p class="subtitle report-header-sub">
          <span class="id-inline-row-compact">
            <TruncatedId :value="eventId" class="report-event-id" />
            <CopyableValue button-only label="事件 ID" :value="eventId" />
          </span>
          <template v-if="detail.data.value">
            <span>· {{ formatDateTime(detail.data.value.occurredAt) }}（本地） · {{ detail.data.value.appVersion }} · {{ detail.data.value.deviceModel || '—' }}</span>
          </template>
        </p>
      </div>
      <AnalysisReturn :app-id="appId">
        <RouterLink class="button" :to="backTarget">返回{{ backLabel }}</RouterLink>
      </AnalysisReturn>
    </header>
    <StatusMessage v-if="detail.error.value" kind="error" :message="detail.error.value" @retry="load" />
    <StatusMessage v-else-if="detail.loading.value" kind="loading" message="正在加载报告详情…" />
    <StatusMessage v-else-if="!detail.data.value" kind="empty" message="没有报告数据" />
    <MemoryReportContent v-else :key="eventId" :app-id="appId" :report="detail.data.value" :source-signature="sourceSignature" />
  </AppLayout>
</template>

<style scoped>
.report-header-main { min-width: 0; flex: 1 1 auto; }
.report-header-sub { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-6); min-width: 0; }
.report-event-id { max-width: 320px; }
</style>
