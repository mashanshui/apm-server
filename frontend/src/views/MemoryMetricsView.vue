<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import AppButton from '../components/common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import MemoryRunsPanel from '../components/MemoryRunsPanel.vue'
import AppLayout from '../components/AppLayout.vue'
import MemoryMetricFilterBar from '../components/MemoryMetricFilterBar.vue'
import MemoryMetricSummary from '../components/MemoryMetricSummary.vue'
import MemoryMetricTrendChart from '../components/MemoryMetricTrendChart.vue'
import StatusMessage from '../components/StatusMessage.vue'
import { useMemoryMetrics } from '../composables/useMemoryMetrics'
import type { MemoryMetric, MemoryMetricFilterForm, MemoryPercentile } from '../types/memory'
import { memoryMetricFiltersToQuery, memoryMetricQueryWarning, normalizeMemoryMetricFilters, parseMemoryMetricFilters } from '../utils/memoryQuery'
import { formatDataSource } from '../utils/format'

const route = useRoute()
const router = useRouter()
const appId = computed(() => String(route.params.appId))
const filters = ref<MemoryMetricFilterForm>(parseMemoryMetricFilters(route.query))
const query = useMemoryMetrics(appId, filters)
const metrics: { value: MemoryMetric; label: string; description: string }[] = [
  { value: 'pss', label: 'PSS', description: '进程实际占用的物理内存' },
  { value: 'vss', label: 'VSS', description: '进程虚拟地址空间' },
  { value: 'java_heap', label: 'Java 堆', description: 'totalMemory 减 freeMemory' },
]

let previousDataQueryKey: string | null = null
watch(() => route.fullPath, () => {
  const next = parseMemoryMetricFilters(route.query)
  // 首次从导航进入时固化实际时间，选桶与浏览器返回不重新计算默认窗口。
  if (!route.query.from || !route.query.to) {
    void router.replace({ query: { ...route.query, from: next.from, to: next.to } })
  }
  const dataQueryKey = JSON.stringify({ appId: appId.value, ...next, percentile: undefined })
  filters.value = next
  if (previousDataQueryKey !== dataQueryKey) {
    previousDataQueryKey = dataQueryKey
    void query.load()
  }
}, { immediate: true })
onBeforeUnmount(query.cancel)

const selectedStats = computed(() => query.summary.value?.[filters.value.metric === 'java_heap' ? 'javaHeap' : filters.value.metric])
const hasTrendSamples = computed(() => query.trend.value?.points.some((point) => point.runCount > 0 && point[`${filters.value.percentile}Bytes`] != null) ?? false)
const queryWarning = computed(() => memoryMetricQueryWarning(route.query))

function navigate(next: MemoryMetricFilterForm): void {
  const normalized = normalizeMemoryMetricFilters(next)
  void router.push({ name: 'memory-metrics', params: { appId: appId.value }, query: memoryMetricFiltersToQuery(normalized) })
}

function switchMetric(metric: MemoryMetric): void { navigate({ ...filters.value, metric }) }
function switchPercentile(percentile: MemoryPercentile): void {
  void router.push({ query: { ...memoryMetricFiltersToQuery(filters.value), percentile, bucketStart: route.query.bucketStart } })
}

function correctQuery(): void {
  void router.replace({ name: 'memory-metrics', params: { appId: appId.value }, query: memoryMetricFiltersToQuery(filters.value) })
}

function statusMessage(status: string | undefined): string {
  return status === 'no_data' ? '当前筛选范围没有可展示的数据' : '当前筛选范围没有有效运行峰值'
}
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header"><div><h1>运行峰值</h1><p class="subtitle">按最后采样时间统计有效运行，下一次启动补报。场景和前后台条件按各指标达到峰值时的状态筛选。</p></div><AppBadge v-if="query.summary.value" tone="success">数据源 · {{ formatDataSource(query.summary.value.dataSource) }}</AppBadge></header>

    <div class="metric-tabs memory-tabs" role="tablist" aria-label="内存指标类型">
      <button v-for="item in metrics" :key="item.value" type="button" role="tab" :aria-selected="filters.metric === item.value" :class="{ active: filters.metric === item.value }" @click="switchMetric(item.value)"><strong>{{ item.label }}</strong><span>{{ item.description }}</span></button>
    </div>

    <div v-if="queryWarning" class="warning-state" role="alert"><p>{{ queryWarning }}</p><AppButton type="button" @click="correctQuery">修正地址参数</AppButton></div>

    <p v-if="filters.appVersion || filters.deviceModel" class="memory-note">历史已脱敏记录可能无法精确匹配，空结果不能排除该版本存在运行。</p>
    <MemoryMetricFilterBar :model-value="filters" :loading="query.loading.value" @submit="navigate" />

    <section class="panel jank-region">
      <div class="panel-header"><div><h2>查询范围汇总</h2><p>平均值与 P50/P90/P95/P99，单位 MiB</p></div><AppButton v-if="query.summaryError.value" type="button" @click="query.loadSummary">重试汇总</AppButton></div>
      <StatusMessage v-if="query.summaryError.value" kind="error" :message="query.summaryError.value" @retry="query.loadSummary" />
      <StatusMessage v-else-if="query.summaryLoading.value" kind="loading" message="正在计算内存汇总…" />
      <MemoryMetricSummary
        v-else-if="selectedStats"
        :metric="filters.metric"
        :stats="selectedStats"
        :active-percentile="filters.percentile"
        @select-percentile="switchPercentile"
      />
      <StatusMessage v-else kind="empty" :message="statusMessage(query.summary.value?.status)" />
    </section>

    <section class="panel jank-region">
      <div class="panel-header memory-trend-header"><div><h2>指标趋势</h2><p>按 UTC {{ filters.interval === 'hour' ? '小时' : '天' }}分桶，空桶断线，点击有数据的时间桶查看运行</p></div><div class="segmented-control" role="group" aria-label="趋势分位数"><button v-for="value in ['p50', 'p90', 'p95', 'p99']" :key="value" type="button" :class="{ active: filters.percentile === value }" @click="switchPercentile(value as MemoryPercentile)">{{ value.toUpperCase() }}</button></div></div>
      <StatusMessage v-if="query.trendError.value" kind="error" :message="query.trendError.value" @retry="query.loadTrend" />
      <StatusMessage v-else-if="query.trendLoading.value" kind="loading" message="正在加载内存趋势…" />
      <MemoryMetricTrendChart selectable v-else-if="query.trend.value && hasTrendSamples" :metric="filters.metric" :percentile="filters.percentile" :points="query.trend.value.points"
        @bucket="point => router.push({ query: { ...memoryMetricFiltersToQuery(filters), bucketStart: point.bucketStart } })" />
      <StatusMessage v-else kind="empty" :message="statusMessage(query.trend.value?.status)" />
    </section>
    <MemoryRunsPanel :app-id="appId" :filters="filters" :trend="query.trend.value" :trend-error="query.trendError.value" />
  </AppLayout>
</template>
