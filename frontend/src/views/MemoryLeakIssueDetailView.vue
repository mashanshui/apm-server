<script setup lang="ts">
import AppButton from '../components/common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { memoryLeakApi } from '../api/memoryLeakApi'
import type { MemoryLeakReportDetail } from '../types/memoryLeak'
import { readMemorySource, saveMemorySource } from '../utils/memorySource'
import CopyableValue from '../components/CopyableValue.vue'
import TruncatedId from '../components/TruncatedId.vue'
import MemoryTimelineButton from '../components/MemoryTimelineButton.vue'
import { isTrackedMemoryLeakReason, memoryReason } from '../utils/memoryLeakReport'
import MemoryReportContent from '../components/MemoryReportContent.vue'
import MemoryComparison from '../components/MemoryComparison.vue'
import ReportListToggle from '../components/ReportListToggle.vue'
import { ApiError } from '../api/http'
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
/** 左栏与主导航独立。 */
const expanded = ref(true)
/** 固定入口与普通选择分开，普通选择必须通过当前页核验。 */
const origin = computed(() => String(route.query.originEventId || ''))
const current = createJankQueryRegion<MemoryLeakReportDetail>()
const other = createJankQueryRegion<MemoryLeakReportDetail>()
const candidates = createJankQueryRegion<MemoryLeakReportsResponse>()
const comparing = ref(false)
const candidatePage = ref(1)
const visiblePage = computed(() => comparing.value ? candidatePage.value : reportPage.value)
const listing = computed(() => comparing.value ? candidates : reports)
const selected = ref('')
const alternative = ref('')
/** 趋势默认可见，收起时卸载图表。 */
const showTrend = ref(true)
/** 优先使用已解析的原因，旧报告兼容原始快照中的触发原因。 */
const historical = computed(() => {
  /** KOOM 原始运行信息允许字段缺失。 */
  const info = current.data.value?.report?.runningInfo
  return (current.data.value?.dumpReason || (info && typeof info === 'object' && 'dumpReason' in info && info.dumpReason)) === 'reanalysis'
})
const warning = ref('')
const denied = ref(false)
/** 路由来源只解析白名单，不能指定任意重定向。 */
const source = computed(() => readMemorySource(route.query, appId.value))
/** 原排行条件与详情当前筛选独立。 */
const entry = computed(() => source.value.filters)
const returnEvent = computed(() => String(route.query.returnEvent || origin.value))
const backToList = computed(() => {
  const params = { appId: appId.value }
  const query = { ...entry.value }
  if (returnEvent.value) return { name: 'memory-leak-report-detail', params: { ...params, eventId: returnEvent.value }, query }
  if (query.source === 'overview') {
    const { from, to, metric, appVersion, deviceModel, processName } = query
    return { name: 'memory-overview', params, query: { from, to, metric, appVersion, deviceModel, processName } }
  }
  for (const key of ['reportPage','eventId','issueSignature','originEventId','source']) delete query[key]
  return { name: 'memory-leaks', params, query }
})
const backLabel = computed(() => returnEvent.value ? '原报告' : entry.value.source === 'overview' ? '概述' : '问题列表')
/** 终止对比时丢弃候选分页与第二份正文。 */
function stopCompare() {
  comparing.value = false
  alternative.value = ''
  candidates.reset()
  other.reset()
}
/** 失权时撤销全部已授权数据。 */
function clearAll() {
  stopCompare()
  selected.value = ''
  warning.value = ''
  for (const region of [current, reports, summary, trend]) region.reset()
}
/** 执行单份读取，绝不使用代表链代替选中的路径。 */
async function readReport(id: string, compare = false) {
  const region = compare ? other : current
  const key = compare ? alternative : selected
  if (key.value === id && (region.loading.value || region.data.value)) return
  if (!compare) stopCompare()
  region.reset()
  key.value = id
  warning.value = ''
  const expected = signature.value
  await region.run(signal => logged(compare ? '对比' : '正文', async () => {
    const report = await memoryLeakApi.report(appId.value, id, signal)
    if (report.eventId !== id || !report.paths.some(path => path.signature === expected && isTrackedMemoryLeakReason(path.leakReason))) {
      throw new ApiError({ status: 409, message: '报告与当前问题签名不匹配' })
    }
    return report
  }, signal))
}
/** 分页选择模式下保留原列表和当前正文。 */
function comparePage(page: number) {
  if (page < 1 || page > reportPageCount.value) return
  comparing.value = true
  expanded.value = true
  candidatePage.value = page
  if (page === reportPage.value) {
    candidates.reset()
    candidates.data.value = reports.data.value
    return
  }
  candidates.reset()
  const query = { ...toMemoryLeakApiFilters(filters.value), page, pageSize: reportPageSize }
  void candidates.run(signal => logged('候选', () => memoryLeakApi.reports(appId.value, signature.value, query, signal), signal))
}
/** 只允许从可见列表选择，比较时禁止自身。 */
function choose(id: string) {
  if (!listing.value.data.value?.items.some(item => item.eventId === id)) return
  if (comparing.value) {
    if (id !== selected.value) void readReport(id, true)
    return
  }
  if (id === selected.value) return
  // 解除固定时沿用同组列表的实际条件，旧链接里的冲突筛选仅供返回原报告使用。
  if (origin.value) {
    void router.push({ query: { ...memoryLeakFiltersToQuery(filters.value), reportPage: String(reportPage.value),
      entry: source.value.deviceExpired ? route.query.entry : saveMemorySource(entry.value, appId.value, ''),
      returnEvent: returnEvent.value, eventId: id } })
    return
  }
  void router.push({ query: { ...route.query, eventId: id } })
}
/** 只对本页成员发起请求。 */
function selectMember() {
  if (origin.value || !reports.data.value) return
  const items = reports.data.value.items
  const event = String(route.query.eventId || '')
  if (!event && items.length) {
    void router.replace({ query: { ...route.query, eventId: items[0].eventId,
      entry: route.query.entry || saveMemorySource(route.query, appId.value) } })
    void readReport(items[0].eventId)
  } else if (event && items.some(row => row.eventId === event)) {
    void readReport(event)
  } else {
    stopCompare()
    current.reset()
    selected.value = ''
    warning.value = event ? '选中报告不在本页，请重新选择。' : ''
  }
}
/** 路由刷新时固定样本优先直查，再按实际发生时间重建同组范围。 */
async function restore() {
  const group = JSON.stringify([appId.value,signature.value,origin.value])
  if (denied.value && group === previousGroup) return
  if (group !== previousGroup) {
    previousGroup = group
    previousScope = ''
    denied.value = false
    clearAll()
  }
  const next = parseMemoryLeakFilters(route.query)
  if (origin.value) {
    await readReport(origin.value)
    if (group !== previousGroup || !current.data.value || current.data.value.eventId !== origin.value) return
    const time = Date.parse(current.data.value.occurredAt)
    const from = Date.parse(next.from)
    const to = Date.parse(next.to)
    const keep = route.query.from && route.query.to && from <= time && time < to && to - from <= 31 * 86400000
    const window = keep ? { from: next.from, to: next.to } : {
      from: new Date(Math.max(0,time - 86400000)).toISOString(), to: new Date(time + 86400000).toISOString() }
    if (!keep) {
      // 旧链接可能没有来源快照，覆盖时间窗前先保存原报告的返回条件。
      void router.replace({ query: { ...route.query, ...window,
        entry: route.query.entry || saveMemorySource(route.query, appId.value) } })
      return
    }
    filters.value = parseMemoryLeakFilters({ ...window, trendMetric: route.query.trendMetric })
  } else {
    if (!route.query.from || !route.query.to) {
      void router.replace({ query: { ...route.query, ...memoryLeakFiltersToQuery(next) } })
      return
    }
    filters.value = next
  }
  const scope = JSON.stringify({ ...filters.value, trendMetric: undefined })
  const page = reportPage.value
  if (scope !== previousScope) {
    previousScope = scope
    previousPage = 0
    summary.reset()
    trend.reset()
    void loadSummary()
    void loadTrend()
  }
  if (page !== previousPage) {
    previousPage = page
    stopCompare()
    reports.reset()
    if (!origin.value) { current.reset(); selected.value = ''; warning.value = '' }
    void loadReports()
  } else selectMember()
}
/** 只在对应的查询条件变化时重读。 */
let previousGroup = ''
let previousScope = ''
let previousPage = 0

/** 为每个请求记录成功和失败，不记录报告内容。 */
async function logged<T>(name: string, operation: () => Promise<T>, signal: AbortSignal): Promise<T> {
  try {
    /** 各区域的独立查询结果。 */
    const result = await operation()
    console.debug('[MemoryLeakIssueDetail] 查询完成', { region: name })
    return result
  } catch (error) {
    if (!signal.aborted) {
      console.warn('[MemoryLeakIssueDetail] 查询失败', { region: name })
      if (error instanceof ApiError && ([401,403].includes(error.status) || error.code === 'APP_NOT_FOUND')) {
        denied.value = true
        clearAll()
      }
    }
    throw error
  }
}

/** 加载单个签名的摘要；不得展示该查询的占比。 */
async function loadSummary(): Promise<void> {
  /** 摘要查询始终限定当前签名和一条记录。 */
  const query = { ...toMemoryLeakApiFilters(filters.value), signature: signature.value, page: 1, pageSize: 1 }
  await summary.run((signal) => logged('摘要', () => memoryLeakApi.issues(appId.value, query, signal), signal))
}
/** 加载单个签名的趋势。 */
async function loadTrend(): Promise<void> {
  /** 趋势沿用公共筛选并限定当前签名。 */
  const query = { ...toMemoryLeakApiFilters(filters.value), signature: signature.value }
  await trend.run((signal) => logged('趋势', () => memoryLeakApi.trend(appId.value, query, signal), signal))
}
/** 加载该问题的报告分页，签名只放在路径中。 */
async function loadReports(): Promise<void> {
  /** 报告列表使用单独的分页参数。 */
  const query = { ...toMemoryLeakApiFilters(filters.value), page: reportPage.value, pageSize: reportPageSize }
  const result = await reports.run((signal) => logged('报告', () => memoryLeakApi.reports(appId.value, signature.value, query, signal), signal))
  if (result) selectMember()
}
/** 应用新的筛选并从第一页开始查看报告。 */
function applyFilters(next: MemoryLeakFilterForm): void {
  void router.push({ name: 'memory-leak-issue-detail', params: { appId: appId.value, signature: signature.value },
    query: { ...memoryLeakFiltersToQuery(next), reportPage: '1',
      entry: source.value.deviceExpired ? route.query.entry : saveMemorySource(entry.value, appId.value, next.anonymousDeviceId), returnEvent: returnEvent.value || undefined } })
}
/** 保存趋势指标选择。 */
function selectMetric(metric: MemoryLeakTrendMetric): void {
  void router.push({ name: 'memory-leak-issue-detail', params: { appId: appId.value, signature: signature.value },
    query: { ...route.query, entry: route.query.entry || saveMemorySource(route.query, appId.value), trendMetric: metric } })
}
/** 修改报告页码，保留原问题列表查询。 */
function changeReportPage(page: number): void {
  if (page < 1) return
  /** 当当前页超过末页时，上一页直接回到最后一页。 */
  const targetPage = Math.min(page, reportPageCount.value)
  if (comparing.value) { comparePage(targetPage); return }
  void router.push({ name: 'memory-leak-issue-detail', params: { appId: appId.value, signature: signature.value },
    query: { ...route.query, eventId: undefined, reportPage: String(targetPage) } })
}
/** 构造报告详情链接及返回当前问题所需的上下文。 */
function reportTarget(eventId: string) {
  return { name: 'memory-leak-report-detail', params: { appId: appId.value, eventId },
    query: { ...route.query, reportPage: String(reportPage.value), issueSignature: signature.value } }
}
watch(() => route.fullPath, restore, { immediate: true })
onBeforeUnmount(clearAll)
</script>

<template>
  <AppLayout :app-id="appId">
    <p v-if="denied" role="alert">应用访问权限已失效</p>
    <template v-else>
    <p v-if="source.deviceExpired" role="status" class="warning-state">原设备筛选已失效，返回后请重新选择设备。</p>
    <div class="breadcrumb"><RouterLink :to="backToList">{{ backLabel }}</RouterLink><span class="breadcrumb-separator">/</span><span>问题详情</span></div>
    <header class="page-header"><div class="issue-header-main"><h1 :title="issue?.leakClass || ''">{{ issue?.leakClass?.split('.').pop() || '内存泄漏问题详情' }}</h1><p v-if="issue?.leakClass?.includes('.')" class="full-class-name"><code>{{ issue.leakClass }}</code></p><p class="subtitle">SDK 报告的疑似问题 <span v-if="issue?.leakReason">· {{ issue.leakReason }}</span></p><p class="issue-signature id-inline-row"><TruncatedId :value="signature" /><CopyableValue button-only label="签名" :value="signature" /></p></div><RouterLink class="button" :to="backToList">返回{{ backLabel }}</RouterLink></header>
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
    <div class="issue-tools">
      <details>
        <summary>筛选报告 · {{ formatDateTime(filters.from) }} 至 {{ formatDateTime(filters.to) }}（本地，结束不含）</summary>
        <MemoryLeakFilterBar :model-value="filters" :show-signature="false" :loading="summary.loading.value || trend.loading.value || reports.loading.value" @submit="applyFilters" />
      </details>
      <details open aria-label="问题趋势" @toggle="showTrend = ($event.target as HTMLDetailsElement).open">
        <summary>问题趋势（UTC）{{ trend.error.value ? ' · 加载失败' : '' }}</summary>
        <section class="panel issue-region"><div class="panel-header"><div><h2>问题趋势</h2><p>按当前问题及筛选范围统计</p></div><div class="segmented-control"><button type="button" :class="{ active: filters.trendMetric === 'occurrences' }" @click="selectMetric('occurrences')">发生次数</button><button type="button" :class="{ active: filters.trendMetric === 'affectedDevices' }" @click="selectMetric('affectedDevices')">影响设备</button></div></div>
      <StatusMessage v-if="trend.error.value" kind="error" :message="trend.error.value" @retry="loadTrend" /><StatusMessage v-else-if="trend.loading.value" kind="loading" message="正在加载趋势…" /><MemoryLeakTrendChart v-else-if="trendHasData && showTrend" :points="trend.data.value!.points" :metric="filters.trendMetric" /><StatusMessage v-else-if="!trendHasData" kind="empty" message="当前筛选范围没有趋势数据" />
    </section>
      </details>
      <details v-if="issue?.path.length" :open="!(reports.data.value?.items.length)" aria-label="完整引用链">
        <summary>代表引用链 · 最近报告 {{ formatDateTime(issue?.lastOccurredAt) }}（本地）<span v-if="reports.data.value?.items.length" class="rep-chain-hint">（下方已展示选中报告引用链，点击可展开对比）</span></summary>
        <MemoryLeakPathChain :path="issue.path" :package-name="packageName" />
      </details>
    </div>
    <div class="workspace" :class="{ collapsed: !expanded }">
      <section id="memory-group" v-show="expanded" class="panel samples" aria-label="关联报告">
        <h2>{{ comparing ? '选择对比报告' : '同组报告' }} · {{ reports.data.value?.total ?? '—' }}</h2>
        <StatusMessage v-if="listing.error.value" kind="error" :message="listing.error.value" @retry="comparing ? comparePage(candidatePage) : loadReports()" />
        <StatusMessage v-else-if="listing.loading.value" kind="loading" message="正在加载报告…" />
        <template v-else>
          <div class="sample-scroll">
            <button v-for="report in listing.data.value?.items" :key="report.eventId" type="button" class="report-row"
              :aria-pressed="report.eventId === selected || report.eventId === alternative"
              :disabled="comparing && report.eventId === selected" @click="choose(report.eventId)">
              <strong>{{ formatDateTime(report.occurredAt) }}</strong> · {{ report.appVersion || '—' }}<br>
              {{ report.deviceModel || '—' }} · {{ report.manufacturer || '—' }} · SDK {{ report.sdkInt ?? '—' }}<br>
              {{ report.scene || '—' }} · <span :title="report.dumpReason || ''">{{ memoryReason(report.dumpReason) }}</span><br>
              {{ report.processName || '—' }}
            </button>
          </div>
          <p v-if="!listing.data.value?.items.length">当前页没有关联报告</p>
          <div class="pagination-actions" v-if="reports.data.value?.total">
            <AppButton :disabled="visiblePage <= 1" @click="changeReportPage(visiblePage-1)">{{ visiblePage > reportPageCount ? '末页' : '上一页' }}</AppButton>
            第 {{ visiblePage }} / {{ reportPageCount }} 页
            <AppButton :disabled="visiblePage >= reportPageCount" @click="changeReportPage(visiblePage+1)">下一页</AppButton>
          </div>
        </template>
      </section>
      <section class="panel evidence">
        <ReportListToggle controls="memory-group" :expanded="expanded" @toggle="expanded = !expanded" />
        <p v-if="origin" class="warning-state">原报告 · 核验发生时间后使用覆盖窗口，仅按当前签名查同组，已移除其他筛选。</p>
        <p v-if="warning" role="alert">{{ warning }}</p>
        <StatusMessage v-if="current.error.value" kind="error" :message="current.error.value" @retry="origin ? restore() : readReport(selected)" />
        <StatusMessage v-else-if="current.loading.value" kind="loading" message="正在加载选中报告…" />
        <template v-else-if="current.data.value">
          <header class="sample-title"><strong>{{ formatDateTime(current.data.value.occurredAt) }} · {{ current.data.value.appVersion }} · {{ current.data.value.deviceModel || '—' }}</strong>
            <RouterLink class="button" :to="reportTarget(selected)">查看独立报告</RouterLink>
            <AppButton v-if="(reports.data.value?.total ?? 0) > 1" @click="comparing ? stopCompare() : comparePage(reportPage)">{{ comparing ? '退出比较' : '选择另一份报告比较' }}</AppButton>
            <MemoryTimelineButton :app-id="appId" :anchor="current.data.value.occurredAt" :device="current.data.value.anonymousDeviceId"
              :process="current.data.value.processId" :historical="historical" />
          </header>
          <StatusMessage v-if="other.error.value" kind="error" :message="other.error.value" @retry="readReport(alternative,true)" />
          <p v-if="other.loading.value">正在加载对比报告…</p>
          <MemoryComparison v-if="other.data.value" :key="alternative" :current="current.data.value" :other="other.data.value" :signature="signature" />
          <MemoryReportContent :key="selected" :report="current.data.value" :app-id="appId" :source-signature="signature" embedded />
        </template>
        <p v-else-if="!warning">请从同组列表选择报告</p>
      </section>
    </div>
    </template>
  </AppLayout>
</template>

<style scoped>
.issue-region { margin-top: var(--space-10); }
.issue-tools { display:flex; flex-wrap:wrap; gap:var(--space-8) var(--space-22); margin-top:var(--space-14); padding:var(--space-12) var(--space-16); background:var(--surface); border:1px solid var(--line); border-radius:var(--radius-lg); }
.issue-tools details { min-width:0; }
.issue-tools details[open] { width:100%; }
.issue-tools summary { font-size:var(--font-size-12); color:var(--primary-dark); cursor:pointer; }
.rep-chain-hint { color: var(--muted); font-weight: 400; }
.issue-tools summary + * { margin-top:var(--space-12); }
.sample-title strong { flex-basis:100%; }
.issue-stats .stat-card { padding:var(--space-12) var(--space-16); min-height:0; }
.full-class-name { margin: var(--space-6) 0; color: var(--muted); overflow-wrap: break-word; font-size: var(--font-size-13); }
.issue-header-main { min-width: 0; flex: 1 1 auto; }
.page-header h1 { overflow-wrap:break-word; }
.issue-signature { margin: var(--space-6) 0; color: var(--muted); }
.issue-root { color: var(--muted-strong); font-size: var(--font-size-13); }
.issue-stats { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: var(--space-12); }
.issue-stat-text { margin-top: var(--space-12); overflow-wrap: break-word; font-size: var(--font-size-15); color: var(--text-strong); }
.report-row { cursor: pointer; }
@media (max-width: 900px) { .issue-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 600px) { .issue-stats { grid-template-columns: 1fr; } }
.workspace { display:grid; grid-template-columns:280px minmax(0,1fr); gap:var(--space-14); margin-top:var(--space-16); align-items:start; }
.workspace.collapsed { grid-template-columns:minmax(0,1fr); }
.samples { min-width:0; padding:var(--space-14); }
.sample-scroll { max-height:68vh; overflow:auto; margin:var(--space-12) 0; }
.samples .report-row { width:100%; display:block; text-align:left; padding:var(--space-12); font-size:var(--font-size-12); line-height:var(--leading-1-7); overflow-wrap:break-word; border:1px solid var(--line); background:var(--surface); color:var(--muted-strong); border-radius:var(--radius-md); margin-bottom:var(--space-7); cursor:pointer; }
.samples .report-row[aria-pressed=true] { border-color:var(--primary); background:var(--primary-soft); color:var(--primary-dark); }
.sample-title,.pagination-actions { display:flex; align-items:center; flex-wrap:wrap; gap:var(--space-8); font-size:var(--font-size-13); }
.evidence { position:relative; padding:var(--space-20) var(--space-18) var(--space-20) var(--space-32); min-width:0; overflow-wrap:anywhere; }
.evidence :deep(.report-toggle) { top:36px; }
</style>
