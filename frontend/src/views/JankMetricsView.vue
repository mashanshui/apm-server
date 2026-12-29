<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import AppButton from '../components/common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import JankMetricDimensionsTable from '../components/JankMetricDimensionsTable.vue'
import JankMetricFilterBar from '../components/JankMetricFilterBar.vue'
import JankMetricSummary from '../components/JankMetricSummary.vue'
import JankMetricTrendChart from '../components/JankMetricTrendChart.vue'
import StatusMessage from '../components/StatusMessage.vue'
import { useJankMetrics } from '../composables/useJankMetrics'
import type { JankMetricFilterForm } from '../types/jank'
import { formatDataSource, formatMetricDimension } from '../utils/format'
import {
  metricIssueQuery,
  jankMetricFiltersToQuery,
  normalizeJankMetricFilters,
  incompleteMetricRange,
  parseJankMetricFilters,
} from '../utils/jankQuery'

const route = useRoute()
const router = useRouter()
const appId = computed(() => String(route.params.appId))
const filters = ref<JankMetricFilterForm>(
  parseJankMetricFilters({ ...route.query, metric: route.name === 'jank-suspension' ? 'suspension_rate' : 'fps' }),
)
const query = useJankMetrics(appId, filters)

watch(
  () => route.fullPath,
  () => {
    if (!['jank-fps', 'jank-suspension'].includes(String(route.name))) return
    filters.value = parseJankMetricFilters({
      ...route.query,
      metric: route.name === 'jank-suspension' ? 'suspension_rate' : 'fps',
    })
    if (incompleteMetricRange(route.query)) {
      // 路由补齐时间窗期间也不能显示旧应用的数据。
      query.reset()
      console.debug('[卡顿] 已重置指标并补齐查询窗口')
      void router.replace({ query: jankMetricFiltersToQuery(filters.value) })
      return
    }
    void query.load()
  },
  { immediate: true },
)
onBeforeUnmount(query.cancel)

/** 保留当前指标的合法筛选。 */
function navigate(next: JankMetricFilterForm): void {
  const normalized = normalizeJankMetricFilters(next)
  void router.push({
    name: normalized.metric === 'fps' ? 'jank-fps' : 'jank-suspension',
    params: { appId: appId.value },
    query: jankMetricFiltersToQuery(normalized),
  })
}
/** 维度只能传递双方兼容的筛选。 */
function drill(value: string) {
  void router.push({
    name: 'jank-issues',
    params: { appId: appId.value },
    query: metricIssueQuery(filters.value, value),
  })
}
/** 区分缺失值与分母不足。 */
function statusMessage(status: string | undefined): string {
  if (status === 'no_data') return '当前筛选范围没有上报记录'
  if (status === 'no_valid_data') return '当前范围没有有效 FPS 记录，统计值保持为空'
  if (status === 'denominator_insufficient') return '当前范围的前台时长分母不足，挂起率保持为空'
  return '当前范围没有可展示的数据'
}
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header">
      <div>
        <h1>{{ filters.metric === 'fps' ? 'FPS 分析' : '挂起率分析' }}</h1>
        <p class="subtitle">
          {{
            filters.metric === 'fps'
              ? '场景 FPS · 帧/秒，分位数从高到低'
              : '设备日挂起秒 / 前台小时，按 UTC 日聚合'
          }}。维度下钻用于缩小范围，不代表事件一一对应。
        </p>
      </div>
      <AppBadge v-if="query.summary.value" tone="success">数据源 · {{ formatDataSource(query.summary.value.dataSource) }}</AppBadge>
    </header>

    <JankMetricFilterBar :model-value="filters" :loading="query.loading.value" @submit="navigate" />

    <section class="panel jank-region">
      <div class="panel-header">
        <div>
          <h2>查询范围汇总</h2>
          <p>按算法版本独立展示平均值、分位数和有效记录</p>
        </div>
        <AppButton v-if="query.summaryError.value" type="button" @click="query.loadSummary">
          重试汇总
        </AppButton>
      </div>
      <StatusMessage
        v-if="query.summaryError.value"
        kind="error"
        :message="query.summaryError.value"
        @retry="query.loadSummary"
      />
      <StatusMessage v-else-if="query.summaryLoading.value" kind="loading" message="正在计算指标汇总…" />
      <JankMetricSummary
        v-else-if="query.summary.value"
        :metric="filters.metric"
        :response="query.summary.value"
      />
      <StatusMessage v-else kind="empty" :message="statusMessage(undefined)" />
    </section>

    <section class="panel jank-region">
      <div class="panel-header">
        <div>
          <h2>指标趋势</h2>
          <p>
            {{
              filters.metric === 'fps'
                ? `按${filters.interval === 'hour' ? '小时' : 'UTC 天'}展示，缺失桶不连线`
                : '按 UTC 设备日合并区间，今日仅含已上报数据'
            }}
          </p>
        </div>
        <AppButton v-if="query.trendError.value" type="button" @click="query.loadTrend">
          重试趋势
        </AppButton>
      </div>
      <StatusMessage
        v-if="query.trendError.value"
        kind="error"
        :message="query.trendError.value"
        @retry="query.loadTrend"
      />
      <StatusMessage v-else-if="query.trendLoading.value" kind="loading" message="正在加载指标趋势…" />
      <template v-else-if="query.trend.value?.points.length">
        <p v-if="filters.metric === 'suspension_rate' && query.trend.value.points.length >= 500" role="status">
          趋势已达到 500 点，结果可能不完整。请缩短时间范围或选择单一算法。
        </p>
        <JankMetricTrendChart :metric="filters.metric" :points="query.trend.value.points" />
      </template>
      <StatusMessage v-else kind="empty" :message="statusMessage(query.trend.value?.status)" />
    </section>

    <section class="panel jank-region">
      <div class="panel-header">
        <div>
          <h2>多维分析 · {{ formatMetricDimension(filters.dimension) }}</h2>
          <p>
            {{ filters.metric === 'fps' ? '总记录与有效 FPS 记录分别统计' : '原始区间数与有效设备日记录分别统计' }}
          </p>
        </div>
        <AppButton v-if="query.dimensionsError.value" type="button" @click="query.loadDimensions">
          重试多维
        </AppButton>
      </div>
      <StatusMessage
        v-if="query.dimensionsError.value"
        kind="error"
        :message="query.dimensionsError.value"
        @retry="query.loadDimensions"
      />
      <StatusMessage v-else-if="query.dimensionsLoading.value" kind="loading" message="正在加载多维分析…" />
      <JankMetricDimensionsTable
        @drill="drill"
        v-else-if="query.dimensions.value"
        :metric="filters.metric"
        :dimension="filters.dimension"
        :points="query.dimensions.value.points"
      />
      <StatusMessage v-else kind="empty" :message="statusMessage(undefined)" />
    </section>
  </AppLayout>
</template>
