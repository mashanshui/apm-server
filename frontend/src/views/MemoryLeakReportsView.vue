<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import MemoryLeakFilterBar from '../components/MemoryLeakFilterBar.vue'
import MemoryLeakIssueTable from '../components/MemoryLeakIssueTable.vue'
import MemoryLeakTrendChart from '../components/MemoryLeakTrendChart.vue'
import StatusMessage from '../components/StatusMessage.vue'
import { useMemoryLeakReports } from '../composables/useMemoryLeakReports'
import type { MemoryLeakFilterForm, MemoryLeakIssueSort, MemoryLeakTrendMetric } from '../types/memoryLeak'
import { formatDataSource, formatNumber } from '../utils/format'
import { memoryLeakFiltersToQuery, normalizeMemoryLeakFilters, parseMemoryLeakFilters } from '../utils/memoryLeakQuery'

const route = useRoute()
const router = useRouter()
const appId = computed(() => String(route.params.appId))
const filters = ref<MemoryLeakFilterForm>(parseMemoryLeakFilters(route.query))
const query = useMemoryLeakReports(appId, filters)

watch(() => route.fullPath, () => {
  filters.value = parseMemoryLeakFilters(route.query)
  void query.load()
}, { immediate: true })
onBeforeUnmount(query.cancel)

/** 筛选变化重置页码，分页交互保留目标页。 */
function navigate(next: MemoryLeakFilterForm, resetPage = true): void {
  const normalized = normalizeMemoryLeakFilters({ ...next, page: resetPage ? 1 : next.page })
  void router.push({ name: 'memory-leaks', params: { appId: appId.value }, query: memoryLeakFiltersToQuery(normalized) })
}

function updateQuery(partial: Partial<MemoryLeakFilterForm>): void {
  navigate({ ...filters.value, ...partial })
}

function switchTrendMetric(trendMetric: MemoryLeakTrendMetric): void { updateQuery({ trendMetric }) }
/** 前往上一问题页。 */
function previousPage(): void { if (filters.value.page > 1) navigate({ ...filters.value, page: filters.value.page - 1 }, false) }
/** 前往下一问题页，不重置筛选和排序。 */
function nextPage(): void {
  const total = query.issues.value?.total ?? 0
  const pageCount = Math.max(1, Math.ceil(total / filters.value.pageSize))
  if (filters.value.page < pageCount) navigate({ ...filters.value, page: filters.value.page + 1 }, false)
}
function sortBy(sort: MemoryLeakIssueSort): void {
  updateQuery({ sort, order: filters.value.sort === sort && filters.value.order === 'desc' ? 'asc' : 'desc' })
}

const trendPoints = computed(() => query.trend.value?.points ?? [])
const trendHasData = computed(() => query.trend.value?.status !== 'no_data' && trendPoints.value.length > 0)
const issueCount = computed(() => query.issues.value?.total ?? 0)
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header">
      <div><h1>泄漏问题</h1><p class="subtitle">问题和趋势仅统计 Activity Leak 和 Fragment Leak。大数组、大图等记录可在「全部报告」查看。</p></div>
      <div class="page-header-badges">
        <RouterLink class="button" :to="{ name: 'memory-leak-reports', params: {appId}, query: {...memoryLeakFiltersToQuery(filters), page: '1', signature: undefined, keyword: undefined} }">全部报告</RouterLink><AppBadge tone="warning">SDK 报告的疑似问题</AppBadge><AppBadge v-if="query.issues.value" tone="success">数据源 · {{ formatDataSource(query.issues.value.dataSource) }}</AppBadge></div>
    </header>

    <MemoryLeakFilterBar :model-value="filters" :loading="query.loading.value" @submit="navigate($event)" />

    <section class="panel jank-region memory-leak-trend-region" aria-labelledby="memory-leak-trend-heading">
      <div class="panel-header"><div><h2 id="memory-leak-trend-heading">问题趋势</h2><p>按 UTC {{ filters.interval === '5m' ? '5 分钟' : filters.interval === 'hour' ? '小时' : '天' }}分桶，空桶显示为 0</p></div><div class="segmented-control" role="group" aria-label="趋势指标"><button type="button" :class="{ active: filters.trendMetric === 'occurrences' }" @click="switchTrendMetric('occurrences')">发生次数</button><button type="button" :class="{ active: filters.trendMetric === 'affectedDevices' }" @click="switchTrendMetric('affectedDevices')">影响设备数</button></div></div>
      <StatusMessage v-if="query.trendError.value" kind="error" :message="query.trendError.value" @retry="query.loadTrend" />
      <StatusMessage v-else-if="query.trendLoading.value" kind="loading" message="正在加载泄漏趋势…" />
      <MemoryLeakTrendChart v-else-if="trendHasData" :points="trendPoints" :metric="filters.trendMetric" />
      <StatusMessage v-else kind="empty" message="当前筛选范围没有趋势数据" />
    </section>

    <section class="panel jank-region memory-leak-issues-region" aria-labelledby="memory-leak-issues-heading">
      <div class="panel-header"><div><h2 id="memory-leak-issues-heading">疑似问题</h2><p>发生次数和影响设备数均由服务端去重计算，分页不会改变占比的分母。</p></div><AppBadge>{{ formatNumber(issueCount) }} 个问题</AppBadge></div>
      <div class="memory-leak-summary"><span>总发生次数：{{ formatNumber(query.issues.value?.totalOccurrences) }}</span><span>总影响设备：{{ formatNumber(query.issues.value?.totalAffectedDevices) }}</span></div>
      <StatusMessage v-if="query.issuesError.value" kind="error" :message="query.issuesError.value" @retry="query.loadIssues" />
      <MemoryLeakIssueTable v-else :issues="query.issues.value?.items ?? []" :total="query.issues.value?.total ?? 0" :page="filters.page" :page-size="filters.pageSize" :app-id="appId" :query="memoryLeakFiltersToQuery(filters)" :loading="query.issuesLoading.value" @previous="previousPage" @next="nextPage" @sort="sortBy" />
    </section>
  </AppLayout>
</template>
