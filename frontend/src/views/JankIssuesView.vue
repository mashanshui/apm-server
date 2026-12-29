<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import AppButton from '../components/common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import JankFilterBar from '../components/JankFilterBar.vue'
import JankIssueTable from '../components/JankIssueTable.vue'
import JankTrendChart from '../components/JankTrendChart.vue'
import StatCard from '../components/StatCard.vue'
import StatusMessage from '../components/StatusMessage.vue'
import { useJankIssues } from '../composables/useJankIssues'
import type { JankFilterForm, JankIssueSummary, JankTrendPoint } from '../types/jank'
import { formatDataSource, formatDateTime, formatNumber } from '../utils/format'
import { bucketWindow, issueOrder, jankFiltersToQuery, parseJankFilters } from '../utils/jankQuery'

const route = useRoute()
const router = useRouter()
const appId = computed(() => String(route.params.appId))
const filters = ref<JankFilterForm>(parseJankFilters(route.query))
/** 页面类型由路由决定。 */
const overview = computed(() => route.name === 'jank-overview')
/** 概述固定按次数降序。 */
const order = computed(() => issueOrder(route.query, overview.value))
/** 数据区域。 */
const query = useJankIssues(appId, filters, order, overview)
/** 有效末页。 */
const last = computed(() => Math.max(1, Math.ceil(query.count.value / 20)))
/** 跳页草稿。 */
const jump = ref(1)
const stats = computed(() => query.overview.value?.stats ?? null)

watch(
  () => route.fullPath,
  () => {
    if (!['jank-overview', 'jank-issues'].includes(String(route.name))) return
    filters.value = parseJankFilters(route.query)
    jump.value = order.value.page
    if (!route.query.from || !route.query.to) {
      query.cancel()
      void router.replace({ query: { ...jankFiltersToQuery(filters.value), ...order.value } })
      return
    }
    void query.load()
  },
  { immediate: true },
)
onBeforeUnmount(query.cancel)

/** 应用筛选重置页码。 */
function applyFilters(next: JankFilterForm) {
  void router.push({ query: { ...jankFiltersToQuery(next), ...order.value, page: 1 } })
}
/** 跳转问题列表时只使用已提交的筛选。 */
function list(page: number, sortBy = order.value.sortBy, direction = order.value.order, next = filters.value) {
  void router.push({
    name: 'jank-issues',
    params: { appId: appId.value },
    query: { ...jankFiltersToQuery(next), page, sortBy, order: direction },
  })
}
/** 仅下钻桶内有效窗口。 */
function drill(point: JankTrendPoint) {
  list(1, 'lastSeenAt', 'desc', bucketWindow(filters.value, point.bucketStart, point.bucketEnd))
}
/** 同列反转。 */
function sort(key: string) {
  list(1, key, order.value.sortBy === key && order.value.order === 'desc' ? 'asc' : 'desc')
}
/** 保留来源，不覆盖原筛选指纹。 */
function openIssue(issue: JankIssueSummary) {
  void router.push({
    name: 'jank-issue-events',
    params: { appId: appId.value, fingerprint: issue.fingerprint },
    query: {
      ...jankFiltersToQuery(filters.value),
      ...order.value,
      source: overview.value ? 'overview' : 'issues',
    },
  })
}

/** 消息分位数。 */
function duration(value: number | null | undefined): string {
  return value === null || value === undefined ? '—' : `${formatNumber(value)} ms`
}

const overviewRange = computed(() =>
  query.overview.value
    ? `${formatDateTime(query.overview.value.from)} — ${formatDateTime(query.overview.value.to)}`
    : '',
)
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header">
      <div>
        <h1>{{ overview ? '卡顿概述' : '卡顿问题列表' }}</h1>
        <p class="subtitle">消息耗时为精确值，调用栈耗时由采样估算。</p>
      </div>
      <div class="page-header-badges">
        <AppBadge v-if="query.overview.value" tone="success">数据源 · {{ formatDataSource(query.overview.value.dataSource) }}</AppBadge><AppBadge v-if="overviewRange">{{ overviewRange }}</AppBadge>
      </div>
    </header>

    <JankFilterBar
      :overview="overview"
      :model-value="filters"
      :loading="query.loading.value"
      @submit="applyFilters"
    />

    <template v-if="overview">
      <section class="jank-region" aria-labelledby="jank-overview-heading">
        <div class="region-heading">
          <div>
            <h2 id="jank-overview-heading">范围总览</h2>
            <p>问题按指纹去重，设备和会话分别统计</p>
          </div>
        </div>
        <StatusMessage
          v-if="query.overviewError.value"
          kind="error"
          :message="query.overviewError.value"
          @retry="query.loadOverview"
        />
        <StatusMessage v-else-if="query.overviewLoading.value" kind="loading" message="正在加载卡顿总览…" />
        <div v-else-if="stats && stats.status !== 'no_data'" class="stats-grid analysis-stats jank-stats-grid">
          <StatCard
            label="卡顿事件"
            :value="formatNumber(stats.jankEvents)"
            :footnote="stats.status === 'no_data' ? '当前范围无数据' : '唯一事件数'"
          />
          <StatCard label="受影响会话" :value="formatNumber(stats.affectedSessions)" footnote="去重会话数" />
          <StatCard label="受影响设备" :value="formatNumber(stats.affectedDevices)" footnote="设备 ID 去重数" />
          <StatCard
            label="去重问题"
            :value="formatNumber(stats.issueCount)"
            :footnote="'可归组事件 ' + stats.groupableEvents"
          />
          <p class="quantiles">
            精确消息耗时　 P50　{{ duration(stats.exactMessageDuration.p50Ms) }}　 ｜　 P90　{{
              duration(stats.exactMessageDuration.p90Ms)
            }}　 ｜　 P99　{{ duration(stats.exactMessageDuration.p99Ms) }}
          </p>
        </div>
        <StatusMessage v-else kind="empty" message="当前筛选范围没有卡顿数据" />
      </section>

      <section class="panel jank-region" aria-labelledby="jank-trend-heading">
        <div class="panel-header">
          <div>
            <h2 id="jank-trend-heading">卡顿趋势</h2>
            <p>按{{ filters.interval === 'hour' ? '小时' : '天' }}展示，点击数据点查看该时段的问题</p>
          </div>
        </div>
        <StatusMessage
          v-if="query.trendError.value"
          kind="error"
          :message="query.trendError.value"
          @retry="query.loadTrend"
        />
        <StatusMessage v-else-if="query.trendLoading.value" kind="loading" message="正在加载卡顿趋势…" />
        <JankTrendChart
          @drill="drill"
          v-else-if="query.trend.value?.points.length"
          :points="query.trend.value.points"
          :interval="query.trend.value.interval"
        />
        <StatusMessage v-else kind="empty" message="当前范围没有趋势数据" />
      </section>
    </template>
    <section class="panel jank-region">
      <div class="panel-header">
        <h2>{{ overview ? '高频问题 Top 20' : '全部问题' }} · {{ query.count.value }}</h2>
        <button v-if="overview" class="link-button" @click="list(1)">查看全部问题 →</button>
      </div>
      <StatusMessage
        v-if="query.issuesError.value"
        kind="error"
        :message="query.issuesError.value"
        @retry="query.loadIssues"
      />
      <div v-else-if="query.count.value && order.page > last" class="empty-state">
        已超出末页 <AppButton @click="list(last)">返回第 {{ last }} 页</AppButton>
      </div>
      <JankIssueTable
        v-else
        :overview="overview"
        :issues="query.issues.value"
        :loading="query.issuesLoading.value"
        :sort-by="order.sortBy"
        :order="order.order"
        @open="openIssue"
        @sort="sort"
      />
      <form v-if="!overview && query.count.value && order.page <= last" class="pages" @submit.prevent="list(jump)">
        <AppButton type="button" :disabled="order.page === 1" @click="list(order.page - 1)">
          上一页
        </AppButton>
        第 {{ order.page }} / {{ last }} 页
        <AppButton type="button" :disabled="order.page >= last" @click="list(order.page + 1)">
          下一页
        </AppButton>
        <input v-model.number="jump" type="number" required min="1" :max="last" aria-label="页码" /><AppButton
          type="submit"
        >
          跳转
        </AppButton>
      </form>
    </section>
  </AppLayout>
</template>
<style scoped>
.pages {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: var(--space-12);
  padding: var(--space-16);
}
.pages input {
  width: 76px;
  height: var(--control-md);
  padding: 0 var(--space-10);
  padding: 0 var(--space-8);
}
.jank-stats-grid {
  grid-template-columns: repeat(4, minmax(0, 1fr));
}
.quantiles {
  grid-column: 1/-1;
  color: var(--muted-strong);
  font-variant-numeric: tabular-nums;
}
</style>
