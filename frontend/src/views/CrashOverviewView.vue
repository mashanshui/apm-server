<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import CrashIssuePanel from '../components/CrashIssuePanel.vue'
import FilterBar from '../components/FilterBar.vue'
import StatCard from '../components/StatCard.vue'
import StatusMessage from '../components/StatusMessage.vue'
import TrendChart from '../components/TrendChart.vue'
import { useCrashOverview } from '../composables/useCrashOverview'
import type { CrashFilterForm } from '../types/crash'
import { formatDataSource, formatDateTime, metricValue, statusLabel, statusTone } from '../utils/format'
import { filtersToQuery, parseFilters } from '../utils/query'

/** 当前路由。 */
const route = useRoute()
/** 页面导航。 */
const router = useRouter()
/** 应用标识。 */
const appId = computed(() => String(route.params.appId))
/** 已提交筛选。 */
const filters = ref<CrashFilterForm>(parseFilters(route.query))
/** 统计与趋势共享筛选，分别处理失败。 */
const {
  overview,
  trend,
  loading,
  error,
  load, loadSummary, loadTrend, trendError, summaryLoading, trendLoading, reset,
} = useCrashOverview(appId, filters)

watch(() => route.fullPath, () => {
  if (route.name !== 'crash-overview') return
  filters.value = parseFilters(route.query)
  // 首次访问先固定默认窗口，浏览器后退或刷新时恢复同一批次的筛选。
  if (!route.query.from || !route.query.to) {
    reset()
    void router.replace({ query: filtersToQuery(filters.value) })
    return
  }
  void load()
}, { immediate: true })

/** 统计值。 */
const stats = computed(() => overview.value?.stats ?? null)
/** 统计状态。 */
const currentStatus = computed(() => stats.value?.status)
/** 数据来源展示文案，复用全站统一映射。 */
const dataSourceLabel = computed(() => formatDataSource(overview.value?.dataSource))
/** 服务端时间范围。 */
const overviewRange = computed(() => {
  if (!overview.value) {
    return ''
  }
  return `${formatDateTime(overview.value.from)} — ${formatDateTime(overview.value.to)}`
})

/** 提交新筛选。 */
function applyFilters(nextFilters: CrashFilterForm) {
  void router.push({
    name: 'crash-overview',
    params: { appId: appId.value },
    query: filtersToQuery(nextFilters),
  })
}

/** 在趋势图头部切换按小时或按天分桶粒度。 */
function changeInterval(interval: 'hour' | 'day') {
  if (filters.value.interval === interval || loading.value) return
  applyFilters({ ...filters.value, interval })
}

/** 显示统计状态。 */
function statusFootnote(): string {
  return stats.value ? statusLabel(stats.value.status) : '等待查询'
}
</script>

<template>
  <AppLayout :app-id="appId" :crash-filters="filters">
    <header class="page-header">
      <div>
        <h1>崩溃概述</h1>
        <p class="subtitle">查看崩溃对会话和设备的影响，按时间追踪变化。</p>
      </div>
      <div class="page-header-badges">
        <AppBadge v-if="overview" tone="success">数据源 · {{ dataSourceLabel }}</AppBadge>
        <AppBadge v-if="overviewRange">{{ overviewRange }}</AppBadge>
      </div>
    </header>

    <FilterBar :model-value="filters" :loading="loading" hide-interval @submit="applyFilters" />

    <StatusMessage v-if="error" kind="error" :message="error" @retry="loadSummary" />
    <div v-else class="stats-grid analysis-stats">
      <StatCard
        label="启动会话"
        :value="metricValue(stats?.startedSessions, currentStatus, 'number')"
        :footnote="statusFootnote()"
      />
      <StatCard
        label="崩溃事件"
        :value="metricValue(stats?.crashEvents, currentStatus, 'number')"
        :footnote="statusFootnote()"
      />
      <StatCard
        label="崩溃会话"
        :value="metricValue(stats?.crashedSessions, currentStatus, 'number')"
        :footnote="statusFootnote()"
        tone="danger"
      />
      <StatCard
        label="受影响设备"
        :value="metricValue(stats?.affectedDevices, currentStatus, 'number')"
        :footnote="statusFootnote()"
      />
      <StatCard
        label="每千会话崩溃率"
        :value="metricValue(stats?.crashRatePer1000Sessions, currentStatus, 'perThousand')"
        :footnote="stats?.crashRatePer1000Sessions === null ? '需要 app_start 分母' : '崩溃会话 / 启动会话'"
        tone="warning"
      />
      <StatCard
        label="无崩溃会话率"
        :value="metricValue(stats?.crashFreeSessionRate, currentStatus, 'percent')"
        :footnote="stats?.crashFreeSessionRate === null ? '需要 app_start 分母' : '1 − 崩溃会话占比'"
        tone="success"
      />
    </div>

    <div v-if="!error && currentStatus === 'denominator_insufficient'" class="notice notice-warning">
      当前范围缺少有效的 app_start 会话分母。计数仍然可用，但崩溃率和无崩溃会话率不可计算。
    </div>

    <section class="panel crash-trend-panel">
      <div class="panel-header">
        <div>
          <h2>崩溃趋势</h2>
          <p>按{{ filters.interval === 'hour' ? '小时' : '天' }}统计唯一崩溃事件 · 比例以去重后的启动会话为分母</p>
        </div>
        <div class="crash-trend-controls">
          <AppBadge v-if="stats" :tone="statusTone(currentStatus)">{{ statusLabel(currentStatus) }}</AppBadge>
          <AppBadge v-if="trend">{{ trend.points.length }} 个时间点</AppBadge>
          <div class="interval-switch" role="group" aria-label="趋势粒度">
            <button
              type="button"
              class="interval-btn"
              :class="{ 'is-active': filters.interval === 'hour' }"
              :aria-pressed="filters.interval === 'hour' ? 'true' : 'false'"
              :disabled="loading"
              @click="changeInterval('hour')"
            >
              按小时
            </button>
            <button
              type="button"
              class="interval-btn"
              :class="{ 'is-active': filters.interval === 'day' }"
              :aria-pressed="filters.interval === 'day' ? 'true' : 'false'"
              :disabled="loading"
              @click="changeInterval('day')"
            >
              按天
            </button>
          </div>
        </div>
      </div>
      <StatusMessage v-if="trendError" kind="error" :message="trendError" @retry="loadTrend" />
      <div v-else-if="trendLoading || summaryLoading" class="loading-state"><p>正在加载趋势…</p></div>
      <TrendChart
        v-else-if="trend && trend.points.length > 0"
        :points="trend.points"
        :interval="trend.interval"
      />
      <div v-else-if="!error" class="empty-state"><p>当前范围没有趋势数据</p></div>
    </section>
    <CrashIssuePanel v-if="route.name === 'crash-overview' && route.query.from && route.query.to" :app-id="appId" :filters="filters" />
  </AppLayout>
</template>

<style scoped>
.crash-trend-panel {
  margin-bottom: var(--space-16);
}

.crash-trend-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-8);
}

.interval-switch {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-2);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface-soft);
}

.interval-btn {
  min-height: 26px;
  padding: 0 var(--space-10);
  border: 1px solid transparent;
  border-radius: var(--radius-4);
  background: transparent;
  color: var(--muted-strong);
  font-size: var(--font-size-12);
  font-weight: 500;
}

.interval-btn.is-active {
  border-color: var(--primary-border);
  background: var(--surface);
  color: var(--primary);
  font-weight: 600;
}
</style>
