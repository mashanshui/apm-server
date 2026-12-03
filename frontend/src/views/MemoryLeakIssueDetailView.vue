<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter, type LocationQueryRaw } from 'vue-router'
import { memoryLeakApi } from '../api/memoryLeakApi'
import AppLayout from '../components/AppLayout.vue'
import MemoryLeakFilterBar from '../components/MemoryLeakFilterBar.vue'
import MemoryLeakPathChain from '../components/MemoryLeakPathChain.vue'
import MemoryLeakTrendChart from '../components/MemoryLeakTrendChart.vue'
import StatusMessage from '../components/StatusMessage.vue'
import { createJankQueryRegion } from '../composables/useJankQuery'
import { useAppStore } from '../stores/apps'
import type { MemoryLeakFilterForm, MemoryLeakIssuesResponse, MemoryLeakReportsResponse, MemoryLeakTrendMetric, MemoryLeakTrendResponse } from '../types/memoryLeak'
import { formatDateTime, formatNumber } from '../utils/format'
import { memoryLeakFiltersToQuery, parseMemoryLeakFilters, toMemoryLeakApiFilters } from '../utils/memoryLeakQuery'

/** 当前路由。 */
const route = useRoute()
/** 页面导航器。 */
const router = useRouter()
/** 当前应用身份。 */
const appId = computed(() => String(route.params.appId))
/** 当前问题签名。 */
const signature = computed(() => String(route.params.signature))
/** 壳层加载的应用信息。 */
const apps = useAppStore()
/** 用于突出引用链节点的应用包名。 */
const packageName = computed(() => apps.apps.find((app) => app.appId === appId.value)?.packageName ?? null)
/** 列表筛选和原列表页码由 URL 恢复。 */
const filters = ref<MemoryLeakFilterForm>(parseMemoryLeakFilters(route.query))
/** 摘要请求状态。 */
const summary = createJankQueryRegion<MemoryLeakIssuesResponse>()
/** 趋势请求状态。 */
const trend = createJankQueryRegion<MemoryLeakTrendResponse>()
/** 报告列表请求状态。 */
const reports = createJankQueryRegion<MemoryLeakReportsResponse>()
/** 报告分页与问题列表页码分开保存。 */
const reportPage = computed(() => {
  /** 深链接中的目标报告页码。 */
  const value = Number(Array.isArray(route.query.reportPage) ? route.query.reportPage[0] : route.query.reportPage)
  return Number.isSafeInteger(value) && value > 0 && value <= 2147483647 ? value : 1
})
/** 每页报告数量。 */
const reportPageSize = 20
/** 当前问题摘要。 */
const issue = computed(() => summary.data.value?.items[0] ?? null)
/** 报告总页数。 */
const reportPageCount = computed(() => Math.max(1, Math.ceil((reports.data.value?.total ?? 0) / reportPageSize)))
/** 当前趋势是否有实际数据。 */
const trendHasData = computed(() => trend.data.value?.status !== 'no_data' && Boolean(trend.data.value?.points.length))
/** 返回问题列表时移除只属于报告分页的参数。 */
const listQuery = computed<LocationQueryRaw>(() => {
  /** 恢复列表时保留的公共查询参数。 */
  const query: LocationQueryRaw = { ...route.query }
  delete query.reportPage
  delete query.issueSignature
  return query
})
/** 返回问题列表的路由目标。 */
const backToList = computed(() => ({ name: 'memory-leaks', params: { appId: appId.value }, query: listQuery.value }))

/** 为每个请求记录成功和失败，不记录报告内容。 */
async function logged<T>(name: string, operation: () => Promise<T>): Promise<T> {
  try {
    /** 各区域的独立查询结果。 */
    const result = await operation()
    console.debug('[MemoryLeakIssueDetail] 查询完成', { region: name })
    return result
  } catch (error) {
    if (!(error instanceof DOMException && error.name === 'AbortError')) console.warn('[MemoryLeakIssueDetail] 查询失败', { region: name, error })
    throw error
  }
}

/** 加载单个签名的摘要；不得展示该查询的占比。 */
async function loadSummary(): Promise<void> {
  /** 摘要查询始终限定当前签名和一条记录。 */
  const query = { ...toMemoryLeakApiFilters(filters.value), signature: signature.value, page: 1, pageSize: 1 }
  await summary.run((signal) => logged('摘要', () => memoryLeakApi.issues(appId.value, query, signal)))
}
/** 加载单个签名的趋势。 */
async function loadTrend(): Promise<void> {
  /** 趋势沿用公共筛选并限定当前签名。 */
  const query = { ...toMemoryLeakApiFilters(filters.value), signature: signature.value }
  await trend.run((signal) => logged('趋势', () => memoryLeakApi.trend(appId.value, query, signal)))
}
/** 加载该问题的报告分页，签名只放在路径中。 */
async function loadReports(): Promise<void> {
  /** 报告列表使用单独的分页参数。 */
  const query = { ...toMemoryLeakApiFilters(filters.value), page: reportPage.value, pageSize: reportPageSize }
  await reports.run((signal) => logged('报告', () => memoryLeakApi.reports(appId.value, signature.value, query, signal)))
}
/** 应用新的筛选并从第一页开始查看报告。 */
function applyFilters(next: MemoryLeakFilterForm): void {
  void router.push({ name: 'memory-leak-issue-detail', params: { appId: appId.value, signature: signature.value },
    query: { ...memoryLeakFiltersToQuery(next), reportPage: '1' } })
}
/** 保存趋势指标选择。 */
function selectMetric(metric: MemoryLeakTrendMetric): void {
  void router.push({ name: 'memory-leak-issue-detail', params: { appId: appId.value, signature: signature.value },
    query: { ...route.query, trendMetric: metric } })
}
/** 修改报告页码，保留原问题列表查询。 */
function changeReportPage(page: number): void {
  if (page < 1) return
  /** 当当前页超过末页时，上一页直接回到最后一页。 */
  const targetPage = Math.min(page, reportPageCount.value)
  void router.push({ name: 'memory-leak-issue-detail', params: { appId: appId.value, signature: signature.value },
    query: { ...route.query, reportPage: String(targetPage) } })
}
/** 构造报告详情链接及返回当前问题所需的上下文。 */
function reportTarget(eventId: string) {
  return { name: 'memory-leak-report-detail', params: { appId: appId.value, eventId },
    query: { ...route.query, reportPage: String(reportPage.value), issueSignature: signature.value } }
}
/** 点击报告行或使用键盘打开报告详情。 */
function openReport(eventId: string): void {
  void router.push(reportTarget(eventId))
}
/** 复制问题签名。 */
async function copySignature(): Promise<void> {
  try {
    await navigator.clipboard.writeText(signature.value)
    console.debug('[MemoryLeakIssueDetail] 已复制问题签名')
  } catch (error) {
    console.warn('[MemoryLeakIssueDetail] 复制签名失败', error)
  }
}

watch(() => route.fullPath, () => {
  filters.value = parseMemoryLeakFilters(route.query)
  // 深链接缺少时间时把默认时间固定到 URL，刷新与返回使用同一范围。
  if (!route.query.from || !route.query.to) {
    void router.replace({ name: 'memory-leak-issue-detail', params: { appId: appId.value, signature: signature.value },
      query: { ...route.query, ...memoryLeakFiltersToQuery(filters.value) } })
    return
  }
  summary.reset(); trend.reset(); reports.reset()
  void Promise.all([loadSummary(), loadTrend(), loadReports()])
}, { immediate: true })
onBeforeUnmount(() => { summary.cancel(); trend.cancel(); reports.cancel() })
</script>

<template>
  <AppLayout :app-id="appId">
    <div class="breadcrumb"><RouterLink :to="backToList">Java 内存泄漏</RouterLink><span class="breadcrumb-separator">/</span><span>问题详情</span></div>
    <header class="page-header"><div><h1>{{ issue?.leakClass || '内存泄漏问题详情' }}</h1><p class="subtitle">SDK 报告的疑似问题 <span v-if="issue?.leakReason">· {{ issue.leakReason }}</span></p><p class="issue-signature"><code>{{ signature }}</code><button class="link-button" type="button" @click="copySignature">复制签名</button></p></div><RouterLink class="button" :to="backToList">返回问题列表</RouterLink></header>
    <MemoryLeakFilterBar :model-value="filters" :show-signature="false" :loading="summary.loading.value || trend.loading.value || reports.loading.value" @submit="applyFilters" />
    <section class="issue-region" aria-label="问题摘要">
      <StatusMessage v-if="summary.error.value" kind="error" :message="summary.error.value" @retry="loadSummary" />
      <StatusMessage v-else-if="summary.loading.value" kind="loading" message="正在加载问题摘要…" />
      <template v-else-if="issue"><p class="issue-root">GC Root：{{ issue.gcRoot || '—' }}</p><div class="issue-stats">
        <div class="panel stat-card"><span class="stat-label">发生次数</span><strong class="stat-value">{{ formatNumber(issue.occurrences) }}</strong></div>
        <div class="panel stat-card"><span class="stat-label">影响设备</span><strong class="stat-value">{{ formatNumber(issue.affectedDevices) }}</strong></div>
        <div class="panel stat-card"><span class="stat-label">最近发生</span><strong class="issue-stat-text">{{ formatDateTime(issue.lastOccurredAt) }}</strong></div>
        <div class="panel stat-card"><span class="stat-label">受影响版本</span><strong class="issue-stat-text">{{ issue.versions.length ? issue.versions.join('、') : '—' }}</strong></div>
      </div></template>
      <StatusMessage v-else kind="empty" message="当前筛选范围没有该问题" />
    </section>
    <section class="panel issue-region" aria-label="问题趋势"><div class="panel-header"><div><h2>问题趋势</h2><p>按当前问题及筛选范围统计</p></div><div class="segmented-control"><button type="button" :class="{ active: filters.trendMetric === 'occurrences' }" @click="selectMetric('occurrences')">发生次数</button><button type="button" :class="{ active: filters.trendMetric === 'affectedDevices' }" @click="selectMetric('affectedDevices')">影响设备</button></div></div>
      <StatusMessage v-if="trend.error.value" kind="error" :message="trend.error.value" @retry="loadTrend" /><StatusMessage v-else-if="trend.loading.value" kind="loading" message="正在加载趋势…" /><MemoryLeakTrendChart v-else-if="trendHasData" :points="trend.data.value!.points" :metric="filters.trendMetric" /><StatusMessage v-else kind="empty" message="当前筛选范围没有趋势数据" />
    </section>
    <section class="panel issue-region" aria-label="完整引用链"><div class="panel-header"><div><h2>完整引用链</h2><p>展示当前筛选范围内最近报告的代表路径</p></div></div>
      <StatusMessage v-if="summary.error.value" kind="error" :message="summary.error.value" @retry="loadSummary" /><StatusMessage v-else-if="summary.loading.value" kind="loading" message="正在加载引用链…" /><MemoryLeakPathChain v-else-if="issue?.path.length" :path="issue.path" :package-name="packageName" /><StatusMessage v-else kind="empty" message="当前筛选范围没有引用链" />
    </section>
    <section class="panel issue-region" aria-label="关联报告"><div class="panel-header"><div><h2>关联报告</h2><p>每份报告仅显示一次，按发生时间倒序</p></div><span v-if="reports.data.value" class="badge">{{ formatNumber(reports.data.value.total) }} 份报告</span></div>
      <StatusMessage v-if="reports.error.value" kind="error" :message="reports.error.value" @retry="loadReports" /><StatusMessage v-else-if="reports.loading.value" kind="loading" message="正在加载报告…" />
      <template v-else><div v-if="reports.data.value?.items.length" class="table-wrap"><table class="data-table"><thead><tr><th>发生时间</th><th>版本</th><th>机型</th><th>厂商</th><th>SDK</th><th>页面</th><th>触发原因</th><th>进程名</th><th>操作</th></tr></thead><tbody><tr v-for="report in reports.data.value.items" :key="report.eventId" class="report-row" tabindex="0" @click="openReport(report.eventId)" @keydown.enter="openReport(report.eventId)"><td><RouterLink :to="reportTarget(report.eventId)" @click.stop>{{ formatDateTime(report.occurredAt) }}</RouterLink></td><td>{{ report.appVersion || '—' }}</td><td>{{ report.deviceModel || '—' }}</td><td>{{ report.manufacturer || '—' }}</td><td>{{ report.sdkInt ?? '—' }}</td><td>{{ report.scene || '—' }}</td><td>{{ report.dumpReason || '—' }}</td><td>{{ report.processName || '—' }}</td><td><RouterLink class="link-button" :to="reportTarget(report.eventId)" @click.stop>查看详情</RouterLink></td></tr></tbody></table></div><StatusMessage v-else kind="empty" message="当前页没有关联报告" />
        <div v-if="reports.data.value?.total" class="pagination-bar"><span>第 {{ reportPage }} / {{ reportPageCount }} 页，共 {{ reports.data.value.total }} 份报告</span><div class="pagination-actions"><button class="button" type="button" :disabled="reportPage <= 1" @click="changeReportPage(reportPage - 1)">上一页</button><button class="button" type="button" :disabled="reportPage >= reportPageCount" @click="changeReportPage(reportPage + 1)">下一页</button></div></div>
      </template>
    </section>
  </AppLayout>
</template>

<style scoped>
.issue-region { margin-top: 16px; }
.issue-signature { display: flex; gap: 10px; align-items: center; overflow-wrap: anywhere; color: #65758a; }
.issue-root { color: #53677e; font-size: 13px; }
.issue-stats { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.issue-stat-text { margin-top: 12px; overflow-wrap: anywhere; font-size: 15px; color: #273b54; }
.report-row { cursor: pointer; }
@media (max-width: 900px) { .issue-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 600px) { .issue-stats { grid-template-columns: 1fr; } }
</style>
