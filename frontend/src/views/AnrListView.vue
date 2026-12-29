<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import AppButton from '../components/common/AppButton.vue'
import { useLocalRange, localMillis } from '../utils/localRange'
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import StatCard from '../components/StatCard.vue'
import StatusMessage from '../components/StatusMessage.vue'
import AnrTrendChart from '../components/AnrTrendChart.vue'
import { createJankQueryRegion } from '../composables/useJankQuery'
import { useSessionStore } from '../stores/session'
import { anrApi } from '../api/anrApi'
import { anrFiltersToQuery, anrPage, parseAnrFilters } from '../utils/anrQuery'
import { formatDateTime, formatNumber } from '../utils/format'
import type { AnrIssues, AnrOverview, AnrTrend, AnrSort, AnrPage } from '../types/anr'
import CopyableValue from '../components/CopyableValue.vue'
import TruncatedId from '../components/TruncatedId.vue'
import AdvancedFilters from '../components/AdvancedFilters.vue'
import AppSelect from '../components/AppSelect.vue'
import TimeRangeBar from '../components/TimeRangeBar.vue'

/** ANR 判定来源筛选项。 */
const sourceOptions = [
  { value: '', label: '全部来源' },
  { value: 'message_timeout', label: '主线程消息超时' },
  { value: 'process_error_state', label: '系统进程错误状态' },
]

/** 本页沿用原查询跨度及输入精度。 */
const { readRange, rangeError } = useLocalRange(30, true)

/** 路由是已提交状态的唯一来源。 */
const route = useRoute()
/** 导航控制器。 */
const router = useRouter()
/** 登录状态。 */
const session = useSessionStore()
/** 应用身份。 */
const appId = computed(() => String(route.params.appId))
/** 概述和问题页共用筛选表单。 */
const listing = computed(() => route.name === 'anr-issues')
/** 已提交的绝对窗口。 */
const filters = computed(() => parseAnrFilters(route.query))
/** 草稿独立于 URL。 */
/** 仅编辑本地副本。 */
const draft = reactive({ ...filters.value })
/** 会话过期标记。 */
const expired = ref(false)
/** 概述固定按次数读取第一页。 */
const page = computed<AnrPage>(() => listing.value ? anrPage(route.query) : { page: 1, sortBy: 'eventCount', order: 'desc' })
/** 独立统计。 */
const stats = reactive(createJankQueryRegion<AnrOverview>())
/** 独立趋势。 */
const trend = reactive(createJankQueryRegion<AnrTrend>())
/** 问题和分母。 */
const result = reactive(createJankQueryRegion<AnrIssues>())
/** 可排序列。 */
const columns = { lastSeenAt: '最近上报', eventCount: '发生次数', affectedDeviceCount: '影响设备' } as const
/** 实际页数。 */
const pages = computed(() => Math.ceil((result.data?.issueCount ?? 0) / 20))
/** 跳转草稿。 */
const jump = ref('')
/** 跳转校验。 */
const jumpError = ref('')
/** 展示当前页附近最多五个页码。 */
const numbers = computed(() => Array.from({ length: Math.min(5, pages.value) },
  (_, i) => Math.max(1, Math.min(page.value.page - 2, pages.value - 4)) + i))

/** 点击快捷时间预设后直接提交查询窗口。 */
function selectQuickRange(payload: { from: string; to: string }) {
  rangeError.value = ''
  void router.push({
    name: route.name!,
    params: { appId: appId.value },
    query: {
      ...anrFiltersToQuery({ ...draft, from: payload.from, to: payload.to }),
      ...(listing.value ? { ...page.value, page: 1 } : {}),
    },
  })
}

/** 提交后回到首页。 */
function applyFilters(event: Event) {
  /** 保留路由未编辑端点。 */
  const range = readRange(draft, filters.value, event.currentTarget as HTMLFormElement)
  if (!range) return
  void router.push({ name: route.name!, params: { appId: appId.value }, query: {
    ...anrFiltersToQuery({ ...draft, ...range }), ...(listing.value ? { ...page.value, page: 1 } : {}),
  } })
}

/** 按区域重试统计。 */
function loadStats() { return stats.run(signal => anrApi.overview(appId.value, filters.value, signal)) }
/** 按区域重试趋势。 */
function loadTrend() { return trend.run(signal => anrApi.trend(appId.value, filters.value, signal)) }
/** 重试当前排序及页码。 */
function loadIssues() { return result.run(signal => anrApi.issues(appId.value, filters.value, page.value, signal)) }
/** 撤销全部请求并清空敏感结果。 */
function reset() {
  stats.reset()
  trend.reset()
  result.reset()
}
/** 仅对已提交筛选发起请求。 */
function refresh() {
  reset()
  if (expired.value) return
  if (route.query.from !== filters.value.from || route.query.to !== filters.value.to) {
    void router.replace({ query: { ...route.query, ...anrFiltersToQuery(filters.value) } })
    return
  }
  rangeError.value = ''
  Object.assign(draft, filters.value, { from: localMillis(filters.value.from), to: localMillis(filters.value.to) })
  if (!listing.value) {
    void loadStats()
    void loadTrend()
  }
  void loadIssues()
  console.info('[ANR] 已提交窗口查询', { page: page.value.page })
}
/** 会话失效后丢弃旧请求。 */
function invalidate() {
  expired.value = true
  reset()
}
watch(() => route.fullPath, refresh, { immediate: true })
watch(() => session.isAuthenticated, (ok, old) => {
  if (!ok && old) invalidate()
  if (ok && expired.value) { expired.value = false; refresh() }
}, { flush: 'sync' })
window.addEventListener('apm:auth-expired', invalidate)
onBeforeUnmount(() => {
  reset()
  window.removeEventListener('apm:auth-expired', invalidate)
})

/** 排序、页码只改 URL，不在浏览器内重排。 */
function navigate(next: AnrPage) {
  void router.push({ name: 'anr-issues', params: { appId: appId.value }, query: { ...anrFiltersToQuery(filters.value), ...next } })
}
/** 新列首次降序，再次激活反向。 */
function sort(sortBy: AnrSort) {
  navigate({ sortBy, page: 1, order: page.value.sortBy === sortBy && page.value.order === 'desc' ? 'asc' : 'desc' })
}
/** 验证跳页，拒绝小数及越界。 */
function go(target: string | number) {
  if (!/^\d+$/.test(String(target)) || Number(target) < 1 || Number(target) > pages.value) {
    jumpError.value = '请输入有效页码'
    return
  }
  jumpError.value = ''
  navigate({ ...page.value, page: Number(target) })
}
/** 分母来自同一次全窗口去重。 */
function share(count: number, total: number) {
  return total ? Number((count * 100 / total).toFixed(2)) + '%' : '—'
}
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header"><h1>ANR {{ listing ? '问题列表' : '概述' }}</h1></header>
    <form class="panel filter-panel" @submit.prevent="applyFilters">
      <div class="filter-grid">
        <div class="field"><label for="anr-from">开始时间（本地）</label><input id="anr-from" v-model="draft.from" type="datetime-local" step="0.001" required /></div>
        <div class="field"><label for="anr-to">结束时间（本地，不含）</label><input id="anr-to" v-model="draft.to" type="datetime-local" step="0.001" required /></div>
        <div class="field"><label for="anr-version">应用版本</label><input id="anr-version" maxlength="128" v-model="draft.appVersion" placeholder="例如 3.2.0" /></div>
        <div class="field"><label for="anr-source">判定来源</label><AppSelect id="anr-source" v-model="draft.source" :options="sourceOptions" aria-label="判定来源" size="sm" /></div>
      </div>
      <AdvancedFilters :applied="{ 系统: filters.osVersion, 机型: filters.deviceModel }">
        <div class="field"><label for="anr-os">Android 版本</label><input id="anr-os" v-model="draft.osVersion" maxlength="128" placeholder="全部版本" /></div>
        <div class="field"><label for="anr-model">机型</label><input id="anr-model" v-model="draft.deviceModel" maxlength="128" placeholder="全部机型" /></div>
      </AdvancedFilters>
      <div class="filter-actions"><TimeRangeBar :from="filters.from" :to="filters.to" @select="selectQuickRange" /><AppButton variant="primary" type="submit">应用筛选</AppButton></div>
      <p v-if="rangeError" class="notice notice-warning" role="alert">{{ rangeError }}</p>
    </form>
    <p v-if="expired" role="alert">登录状态已失效，请重新登录。</p>
    <template v-else>
      <template v-if="!listing">
        <StatusMessage v-if="stats.error" kind="error" :message="stats.error" @retry="loadStats" />
        <StatusMessage v-else-if="stats.loading" kind="loading" message="正在加载统计…" />
        <div v-else-if="stats.data" class="stats-grid analysis-stats anr-stats">
          <StatCard label="发生次数" :value="formatNumber(stats.data.eventCount)" footnote="窗口内的 ANR 上报" tone="warning" />
          <StatCard label="影响设备" :value="formatNumber(stats.data.deviceCount)" footnote="按设备去重" />
          <StatCard label="问题数" :value="formatNumber(stats.data.issueCount)" footnote="按主线程调用归组" />
        </div>
        <section class="panel">
          <div class="panel-header"><h2>ANR 趋势</h2><AppBadge v-if="trend.data">{{ trend.data.granularity === 'hour' ? '每小时' : '每天' }} · UTC 分桶</AppBadge></div>
          <StatusMessage v-if="trend.error" kind="error" :message="trend.error" @retry="loadTrend" />
          <StatusMessage v-else-if="trend.loading" kind="loading" message="正在加载趋势…" />
          <AnrTrendChart v-else-if="trend.data?.points.length" :points="trend.data.points" :interval="trend.data.granularity" />
          <StatusMessage v-else kind="empty" message="当前范围暂无趋势数据" />
        </section>
      </template>
      <section class="panel">
        <div class="panel-header"><h2>{{ listing ? '主线程问题' : '高频问题 Top 20' }}</h2>
          <RouterLink v-if="!listing" class="link-button" :to="{ name: 'anr-issues', params: { appId }, query: anrFiltersToQuery(filters) }">查看全部问题 →</RouterLink>
        </div>
        <StatusMessage v-if="result.error" kind="error" :message="result.error" @retry="loadIssues" />
        <StatusMessage v-else-if="result.loading" kind="loading" message="正在加载 ANR 问题…" />
        <StatusMessage v-else-if="!result.data?.issueCount" kind="empty" message="当前筛选范围没有 ANR 事件" />
        <div v-else-if="page.page > pages" class="notice">结果已变化，当前页已失效。<button class="link-button" @click="go(pages)">返回第 {{ pages }} 页</button></div>
        <template v-else>
          <div class="table-wrap"><table class="data-table analysis-table">
            <thead><tr><th>问题摘要 / 指纹</th>
              <th v-for="(label, key) in columns" :key="key" :aria-sort="page.sortBy === key ? (page.order === 'asc' ? 'ascending' : 'descending') : 'none'">
                <button v-if="listing" class="link-button" @click="sort(key)">{{ label }} {{ page.sortBy !== key ? '↕' : page.order === 'asc' ? '↑' : '↓' }}</button>
                <template v-else>{{ label }}</template>
              </th>
            </tr></thead>
            <tbody><tr v-for="row in result.data.issues.slice(0, 20)" :key="row.group.fingerprint">
              <td><RouterLink class="link-button summary" :to="{ name: 'anr-issue-events', params: { appId, fingerprint: row.group.fingerprint },
                query: { ...anrFiltersToQuery(filters), origin: listing ? 'issues' : 'overview', ...(listing ? page : {}) } }">{{ row.group.summary }}</RouterLink>
                <div class="anr-group-meta">
                  <AppBadge>{{ { temporary: '临时', formal: '正式', single: '独立事件' }[row.group.status] }}</AppBadge>
                  <template v-if="row.group.status === 'temporary'">
                    <small class="anr-group-version">{{ row.appVersion }} ({{ row.versionCode }}) ·</small>
                    <TruncatedId :value="row.buildId" class="anr-build-id" />
                  </template>
                </div>
                <div class="fingerprint-row">
                  <TruncatedId :value="row.group.fingerprint" class="fingerprint" />
                  <CopyableValue button-only label="指纹" :value="row.group.fingerprint" />
                </div>
              </td>
              <td>{{ formatDateTime(row.lastSeenAt) }}</td>
              <td>{{ formatNumber(row.eventCount) }}（{{ share(row.eventCount, result.data.eventCount) }}）</td>
              <td>{{ formatNumber(row.affectedDeviceCount) }}（{{ share(row.affectedDeviceCount, result.data.deviceCount) }}）</td>
            </tr></tbody>
          </table></div>
          <form v-if="listing" class="pagination-bar" @submit.prevent="go(jump)">
            <span>共 {{ result.data.issueCount }} 个问题 · {{ page.page }} / {{ pages }} 页</span>
            <AppButton type="button" :disabled="page.page === 1" @click="go(page.page - 1)">上一页</AppButton>
            <AppButton v-for="n in numbers" :key="n" type="button" :aria-current="n === page.page ? 'page' : undefined" @click="go(n)">{{ n }}</AppButton>
            <AppButton type="button" :disabled="page.page === pages" @click="go(page.page + 1)">下一页</AppButton>
            <input v-model="jump" aria-label="指定页码" inputmode="numeric" pattern="[0-9]+" /><AppButton type="submit">跳转</AppButton>
            <span v-if="jumpError" role="alert">{{ jumpError }}</span>
          </form>
        </template>
      </section>
    </template>
  </AppLayout>
</template>

<style scoped>
.anr-stats { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.filter-grid { grid-template-columns: repeat(2, minmax(215px, 1.4fr)) repeat(2, minmax(125px, 1fr)); }
.panel, .anr-stats { margin-bottom: var(--space-18); }
td:first-child { width: 46%; white-space: normal; overflow-wrap: break-word; }
.summary { font-weight: 600; text-align: left; white-space: normal; overflow-wrap: break-word; }
code, small { font-size: var(--font-size-12); color: var(--muted); }
.anr-group-meta { display: flex; align-items: center; gap: var(--space-6); min-width: 0; margin-top: var(--space-4); }
.anr-group-version { flex-shrink: 0; white-space: nowrap; }
.anr-build-id { flex: 0 1 auto; min-width: 0; font-size: var(--font-size-12); }
.fingerprint-row { margin-top: var(--space-5); }
.pagination-bar { display: flex; flex-wrap: wrap; gap: var(--space-8); align-items: center; }
.pagination-bar input { width: 65px; padding: var(--space-7) var(--space-8); border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
[aria-current="page"] { background: var(--primary); color: var(--on-accent); border-color: var(--primary); }
</style>
