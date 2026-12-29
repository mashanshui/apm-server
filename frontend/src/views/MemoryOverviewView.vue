<script setup lang="ts">
import AppButton from '../components/common/AppButton.vue'
import { useLocalRange } from '../utils/localRange'

import { toDateTimeLocal } from '../utils/format'
import { cleanDimension } from '../utils/memoryDimensions'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import StatusMessage from '../components/StatusMessage.vue'
import MemoryMetricTrendChart from '../components/MemoryMetricTrendChart.vue'
import MemoryLeakTrendChart from '../components/MemoryLeakTrendChart.vue'
import TimeRangeBar from '../components/TimeRangeBar.vue'
import { memoryApi } from '../api/memoryApi'
import { memoryLeakApi } from '../api/memoryLeakApi'
import { createJankQueryRegion } from '../composables/useJankQuery'
import type { MemoryMetric, MemoryMetricsSummaryResponse, MemoryTrendResponse } from '../types/memory'
import type { MemoryLeakIssuesResponse, MemoryLeakTrendResponse } from '../types/memoryLeak'
import { parseMemoryMetricFilters } from '../utils/memoryQuery'

/** 本页沿用原查询跨度及输入精度。 */
const { readRange, rangeError } = useLocalRange()

/** 当前路由和应用。 */
const route = useRoute()
const router = useRouter()
const appId = computed(() => String(route.params.appId))
/** 公共条件不包含任一专项独有的维度。 */
const dimensions = { appVersion: '应用版本', deviceModel: '设备型号', processName: '进程名' }
const metrics = { pss: 'PSS', vss: 'VSS', java_heap: 'Java 堆' }
const metric = computed(() => parseMemoryMetricFilters(route.query).metric)
/** 固定绝对窗口，刷新不会发生漂移。 */
function read() {
  const defaults = parseMemoryMetricFilters(route.query)
  /** 重复参数取首个。 */
  function value(key: string, fallback = '') {
    const item = route.query[key]
    return cleanDimension(String((Array.isArray(item) ? item[0] : item) ?? fallback))
  }
  return { from: value('from', defaults.from), to: value('to', defaults.to), appVersion: value('appVersion'),
    deviceModel: value('deviceModel'), processName: value('processName') }
}
/** 输入和已提交值独立，跳转始终带已提交条件。 */
const applied = ref(read())
const draft = ref({ ...applied.value })
const interval = computed(() => Date.parse(applied.value.to) - Date.parse(applied.value.from) <= 86400000 ? 'hour' : 'day')
const ranking = computed(() => ({ ...applied.value, interval: interval.value, sort: 'affectedDevices', order: 'desc' }))
/** 校验失败时整组停止，不能退回无筛选查询。 */
const error = computed(() => {
  const { from, to } = applied.value
  const span = Date.parse(to) - Date.parse(from)
  if (![from,to].every(value => /Z$/i.test(value)) || !(span > 0 && span <= 31 * 86400000)) return '请填写有效的 UTC 时间，范围须大于零且不超过 31 天。'
  for (const key of Object.keys(dimensions) as (keyof typeof dimensions)[]) {
    const text = applied.value[key]
    const max = key === 'appVersion' ? 128 : 256
    if (text.length > max) return dimensions[key] + '最多 ' + max + ' 个字符，可在全部报告单独查询。'
    if (/[\x00-\x1f\x7f-\x9f]|\[(phone|url|email|path|id)\]/.test(text)) return dimensions[key] + '含控制字符或脱敏占位符，请填写原值。'
  }
  return ''
})
/** 互相独立的四个请求。 */
const summary = createJankQueryRegion<MemoryMetricsSummaryResponse>()
const peaks = createJankQueryRegion<MemoryTrendResponse>()
const issues = createJankQueryRegion<MemoryLeakIssuesResponse>()
const leaks = createJankQueryRegion<MemoryLeakTrendResponse>()
/** 共用取消和清空操作，重试由区域名指定。 */
const regions = { summary, peaks, issues, leaks }
/** 仅重试指定区域。 */
function load(name: keyof typeof regions) {
  regions[name].reset()
  if (error.value) return
  const params = applied.value
  const id = appId.value
  if (name === 'summary') void summary.run(signal => memoryApi.summary(id, params, signal))
  if (name === 'peaks') void peaks.run(signal => memoryApi.trend(id, metric.value, interval.value, params, signal))
  if (name === 'issues') void issues.run(signal => memoryLeakApi.issues(id, { ...params, sort: 'affectedDevices', order: 'desc', page: 1, pageSize: 5 }, signal))
  if (name === 'leaks') void leaks.run(signal => memoryLeakApi.trend(id, { ...params, interval: interval.value }, signal))
}
/** 提交时只传白名单条件，指标切换不触发全量查询。 */
function navigate(selected: MemoryMetric, range?: { from: string; to: string }) {
  /** 指标切换只使用已提交条件。 */
  const filters = range ? { ...draft.value, ...range } : applied.value
  void router.push({ query: { ...filters, appVersion: cleanDimension(filters.appVersion),
    deviceModel: cleanDimension(filters.deviceModel), processName: cleanDimension(filters.processName), metric: selected } })
}
/** 点击快捷时间预设后同步提交窗口。 */
function selectQuickRange(payload: { from: string; to: string }) {
  rangeError.value = ''
  navigate(metric.value, { from: payload.from, to: payload.to })
}
/** 提交时才转换，避免输入过程中自动跳过不存在的本地时刻。 */
function applyRange(event: Event) {
  /** 当前概述的绝对时间窗。 */
  const range = readRange(draft.value, applied.value, event.currentTarget as HTMLFormElement)
  if (range) navigate(metric.value, range)
}
/** 避免重复读取相同条件。 */
let previous = ''
watch(() => route.fullPath, () => {
  const next = read()
  if (route.query.from == null || route.query.to == null) {
    Object.values(regions).forEach(region => region.reset())
    previous = ''
    void router.replace({ query: { ...next, metric: metric.value } })
    return
  }
  const key = JSON.stringify([appId.value, next])
  if (key === previous) { load('peaks'); return }
  previous = key
  applied.value = next
  draft.value = { ...next, from: toDateTimeLocal(next.from), to: toDateTimeLocal(next.to) }
  rangeError.value = ''
  load('summary')
  load('peaks')
  load('issues')
  load('leaks')
}, { immediate: true })
onBeforeUnmount(() => Object.values(regions).forEach(region => region.cancel()))
/** 保留真实零值。 */
function mib(bytes?: number | null) {
  return bytes == null ? '—' : (bytes / 1048576).toFixed(2)
}
/** 每项卡片使用自身有效运行数。 */
function stats(key: MemoryMetric) {
  return summary.data.value?.[key === 'java_heap' ? 'javaHeap' : key]
}
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header"><div><h1>内存概述</h1><p class="subtitle">运行期观测峰值按最后采样时间统计，疑似泄漏按报告发生时间统计。两者不能推算泄漏率或因果。</p></div>
      <RouterLink class="button" :to="{ name: 'memory-leak-reports', params: { appId }, query: applied }">全部报告</RouterLink>
    </header>
    <form class="panel filter-panel overview-form" @submit.prevent="applyRange">
      <div class="overview-fields">
        <label class="field" v-for="key in (['from','to'] as const)" :key="key">{{ key === 'from' ? '开始时间（本地）' : '结束时间（本地，不含）' }}
          <input type="datetime-local" required step="60" v-model="draft[key]" /></label>
        <label class="field" v-for="(label,key) in dimensions" :key="key">{{ label }}<input v-model="draft[key]" :placeholder="'全部' + label" /></label>
      </div>
      <div class="filter-actions">
        <TimeRangeBar :from="applied.from" :to="applied.to" @select="selectQuickRange" />
        <AppButton variant="primary" type="submit">应用筛选</AppButton>
      </div>
      <p v-if="rangeError" role="alert">{{ rangeError }}</p>
    </form>
    <p v-if="error" role="alert" class="warning-state">{{ error }}</p>
    <template v-else>
      <p v-if="applied.appVersion || applied.deviceModel" class="memory-note">历史已脱敏记录可能无法精确匹配，空结果不能排除该版本存在运行。</p>
      <section class="panel jank-region peak-panel">
        <div class="panel-header"><div><h2>运行峰值</h2><p>单位 MiB · 仅统计有效采集期间保存的峰值，下次启动补报</p></div>
          <RouterLink class="button" :to="{ name: 'memory-metrics', params: {appId}, query: {...applied, metric, percentile: 'p95', interval} }">查看高峰值运行</RouterLink>
        </div>
        <StatusMessage v-if="summary.error.value" kind="error" :message="summary.error.value" @retry="load('summary')" />
        <div class="cards">
          <button v-for="(label,key) in metrics" :key="key" type="button" :aria-pressed="metric === key" @click="navigate(key)">
            <span class="metric-heading">
              <strong>{{ label }}</strong>
              <span>{{ stats(key)?.runCount ?? '—' }} 次有效运行</span>
            </span>
            <span v-if="stats(key)?.runCount" class="percentiles">
              <span>P50 <b>{{ mib(stats(key)?.p50Bytes) }}</b></span>
              <span class="primary-percentile">P95 <b>{{ mib(stats(key)?.p95Bytes) }}</b></span>
              <span>P99 <b>{{ mib(stats(key)?.p99Bytes) }}</b></span>
            </span>
            <span v-else class="metric-status">{{ summary.loading.value ? '正在计算…' : summary.error.value ? '加载失败' : '暂无数据' }}</span>
          </button>
        </div>
      </section>
      <div class="charts">
        <section class="panel jank-region chart-card">
          <div class="chart-card-head">
            <h2>{{ metrics[metric] }} · P95 趋势（UTC）</h2>
            <p class="subtitle">按最后采样时间分桶，纵轴采用规整 MiB 刻度。</p>
          </div>
          <StatusMessage v-if="peaks.error.value" kind="error" :message="peaks.error.value" @retry="load('peaks')" />
          <MemoryMetricTrendChart v-else-if="peaks.data.value?.points.some(p => p.runCount && p.p95Bytes != null)" :points="peaks.data.value.points" :metric="metric" percentile="p95" />
          <div v-else :class="peaks.loading.value ? 'loading-state' : 'empty-state'">{{ peaks.loading.value ? '正在加载…' : '暂无有效运行' }}</div>
        </section>
        <section class="panel jank-region chart-card">
          <div class="chart-card-head">
            <h2>疑似泄漏 · 发生趋势（UTC）</h2>
            <p class="subtitle">问题和趋势仅统计 Activity Leak 和 Fragment Leak。大数组、大图等记录可在「全部报告」查看。</p>
          </div>
          <StatusMessage v-if="leaks.error.value" kind="error" :message="leaks.error.value" @retry="load('leaks')" />
          <MemoryLeakTrendChart v-else-if="leaks.data.value?.points.some(p => p.occurrenceCount != null)" :points="leaks.data.value.points" metric="occurrences" />
          <div v-else :class="leaks.loading.value ? 'loading-state' : 'empty-state'">{{ leaks.loading.value ? '正在加载…' : '暂无发生记录' }}</div>
        </section>
      </div>
      <section class="panel jank-region">
        <div class="panel-header"><div><h2>泄漏问题 · 影响设备前五</h2>
          <p v-if="issues.data.value">{{ issues.data.value.total }} 个疑似问题　发生 {{ issues.data.value.totalOccurrences }} 次　影响 {{ issues.data.value.totalAffectedDevices }} 台设备（去重）</p></div>
          <RouterLink class="link-button" :to="{ name: 'memory-leaks', params: {appId}, query: ranking }">查看全部问题 →</RouterLink></div>
        <StatusMessage v-if="issues.error.value" kind="error" :message="issues.error.value" @retry="load('issues')" />
        <div v-else-if="issues.data.value?.items.length" class="table-wrap"><table class="data-table analysis-table"><thead><tr><th>疑似泄漏类</th><th>影响设备</th><th>发生次数</th></tr></thead>
          <tbody><tr v-for="item in issues.data.value.items" :key="item.signature">
            <td><RouterLink :to="{ name: 'memory-leak-issue-detail', params: {appId, signature: item.signature}, query: {...ranking, source: 'overview', metric} }">{{ item.leakClass || item.signature }}</RouterLink></td>
            <td>{{ item.affectedDevices }}</td><td>{{ item.occurrences }}</td></tr></tbody></table></div>
        <div v-else :class="issues.loading.value ? 'loading-state' : 'empty-state'">{{ issues.loading.value ? '正在加载…' : '暂无疑似问题，无引用链记录可在全部报告查看。' }}</div>
      </section>
    </template>
  </AppLayout>
</template>
<style scoped>
.cards,.charts { display:grid; gap:var(--space-14); grid-template-columns:repeat(3,minmax(0,1fr)); }
.overview-fields { display:grid; gap:var(--space-10) var(--space-12); grid-template-columns:repeat(2,minmax(205px,1.6fr)) repeat(3,minmax(110px,1fr)); align-items:end; }
input { width:100%; min-width:0; }
.peak-panel { container-type:inline-size; }
.cards button {
  display:grid; align-content:start; gap:var(--space-14); padding:var(--space-14) var(--space-16); min-width:0;
  text-align:left; background:var(--surface); border:1px solid var(--line); color:var(--muted-strong);
  border-radius:var(--radius-lg); cursor:pointer; font:inherit; font-size:var(--font-size-12); line-height:var(--leading-1-4);
}
.cards button:hover { border-color:var(--primary); }
.cards button[aria-pressed=true] { background:var(--primary-soft); border-color:var(--primary); }
.cards button:focus-visible { outline:2px solid var(--primary); outline-offset:2px; }
.metric-heading { display:flex; align-items:baseline; justify-content:space-between; gap:var(--space-6); flex-wrap:wrap; }
.metric-heading strong { color:var(--text-strong); font-size:var(--font-size-15); }
.percentiles {
  display:grid; grid-template-columns:repeat(3,minmax(0,1fr));
  font-variant-numeric:tabular-nums; white-space:nowrap;
}
.percentiles b { display:block; margin-top:var(--space-3); font-size:clamp(var(--font-size-14),1.6cqi,var(--font-size-17)); font-weight:500; color:var(--text); }
.primary-percentile { text-align:center; }
.percentiles > span:last-child { text-align:right; }
.primary-percentile, .primary-percentile b, .cards [aria-pressed=true] strong { color:var(--primary-dark); font-weight:700; }
.metric-status { align-self:center; }
@container (max-width: 890px) {
  .peak-panel .cards { grid-template-columns:1fr; gap:var(--space-8); }
  .cards button { grid-template-columns:1fr 2fr; align-items:center; }
  .metric-heading { flex-direction:column; }
}
@container (max-width: 480px) {
  .cards button { grid-template-columns:1fr; }
  .metric-heading { flex-direction:row; }
}
.charts { grid-template-columns:repeat(2,minmax(0,1fr)); align-items:stretch; }
.chart-card { display:flex; flex-direction:column; min-width:0; padding:var(--space-18) var(--space-16) var(--space-8); }
.chart-card-head { min-height: 58px; margin-bottom: var(--space-6); }
.chart-card-head h2 { margin-bottom: var(--space-4); }
.cards { padding:0 var(--space-16) var(--space-16); }
td { overflow-wrap:break-word; white-space:normal; }
@media(max-width:1380px){.overview-fields {grid-template-columns:repeat(3,minmax(0,1fr))}}
</style>
