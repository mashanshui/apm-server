<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { memoryApi } from '../api/memoryApi'
import { createJankQueryRegion } from '../composables/useJankQuery'
import type { MemoryMetricFilterForm, MemoryRuns, MemoryTrendResponse } from '../types/memory'
import { memoryMetricFiltersToQuery, toMemoryApiFilters } from '../utils/memoryQuery'
import { formatDataSource, formatDateTime } from '../utils/format'
import AppSelect from './AppSelect.vue'
import MemoryTimelineButton from './MemoryTimelineButton.vue'
import StatusMessage from './StatusMessage.vue'

/** 原始范围及独立趋势状态。 */
const props = defineProps<{ appId: string; filters: MemoryMetricFilterForm; trend: MemoryTrendResponse | null; trendError: string | null }>()
/** 只从 URL 读取桶起点，不允许覆盖实际查询范围。 */
const route = useRoute()
/** 切换窗口。 */
const router = useRouter()
/** 独立请求序号和取消信号。 */
const runs = createJankQueryRegion<MemoryRuns>()
/** 无效桶提示。 */
const warning = ref('')
/** 校验当前趋势实际存在的非空桶。 */
const windowRange = computed(() => {
  const { from, to } = props.filters
  if (route.query.bucketStart === undefined) return { from, to }
  if (!props.trend) return null
  const point = props.trend.points.find(item => item.bucketStart === route.query.bucketStart && item.runCount > 0)
  if (!point) return null
  const start = Math.max(Date.parse(from), Date.parse(point.bucketStart))
  const end = Math.min(Date.parse(to), Date.parse(point.bucketEnd))
  return start < end ? { from: new Date(start).toISOString(), to: new Date(end).toISOString() } : null
})
/** 运行时间桶下拉选项。 */
const bucketOptions = computed(() => [
  { value: '', label: '完整查询窗口' },
  ...(props.trend?.points ?? []).map((point) => ({
    value: point.bucketStart,
    label: `${point.bucketStart.slice(0, 16)} UTC · ${point.runCount} 轮`,
    disabled: !point.runCount || point[`${props.filters.percentile}Bytes`] == null,
  })),
])

/** 点击或键盘选择均只变更列表。 */
function choose(value: string, invalid = false) {
  warning.value = invalid ? '时间桶无效或没有样本，已恢复完整窗口。' : ''
  void router[invalid ? 'replace' : 'push']({ query: { ...memoryMetricFiltersToQuery(props.filters), bucketStart: value || undefined } })
}
/** 重试不得改变聚合或已选桶。 */
function load() {
  runs.reset()
  if (!windowRange.value) {
    if (props.trend && route.query.bucketStart !== undefined) choose('', true)
    return
  }
  const params = { ...toMemoryApiFilters(props.filters), ...windowRange.value }
  void runs.run(signal => memoryApi.runs(props.appId, props.filters.metric, params, signal))
}
watch(() => JSON.stringify([props.appId, props.filters.metric, toMemoryApiFilters(props.filters),
  route.query.bucketStart, windowRange.value, route.query.bucketStart !== undefined && !!props.trend]), load, { immediate: true })
onBeforeUnmount(runs.cancel)
</script>
<template>
  <section class="panel jank-region">
    <header class="panel-header"><div><h2>高峰值运行 · 前 20 条</h2>
      <p>按最后采样归属，仅用于定位高值，不代表分位数对应样本或异常判定。<span v-if="runs.data.value?.dataSource" class="runs-source-note">数据源：{{ formatDataSource(runs.data.value.dataSource) }}</span></p></div>
      <div class="runs-bucket-select">
        <AppSelect
          :model-value="String(route.query.bucketStart ?? '')"
          :options="bucketOptions"
          aria-label="运行时间桶"
          size="sm"
          @change="choose(String($event))"
        />
      </div>
    </header>
    <p v-if="warning" role="status">{{ warning }}</p>
    <p v-if="route.query.bucketStart !== undefined">仅列表按桶筛选 · {{ windowRange ? windowRange.from + ' 至 ' + windowRange.to : trendError ? '趋势不可用，请重试趋势' : '正在核对时间桶' }}
      <button class="link-button" @click="choose('')">清除选桶</button></p>
    <StatusMessage v-if="runs.error.value" kind="error" :message="runs.error.value" @retry="load" />
    <StatusMessage v-else-if="runs.loading.value" kind="loading" message="正在查询运行…" />
    <div v-else-if="runs.data.value?.items.length" class="table-wrap"><table class="data-table analysis-table">
      <thead><tr><th>峰值 MiB</th><th>峰值时间 / 最后采样（本地）</th><th>版本 / 机型</th><th>进程 / 场景</th><th>状态</th><th>关联记录</th></tr></thead>
      <tbody><tr v-for="item in runs.data.value.items" :key="item.eventId">
        <td><strong>{{ (item.bytes / 1048576).toFixed(2) }}</strong></td>
        <td>{{ formatDateTime(item.peakAt) }}<br>{{ formatDateTime(item.lastSampledAt) }}</td>
        <td>{{ item.appVersion }}<br>{{ item.deviceModel || '—' }}</td>
        <td>{{ item.processName }}<br>{{ item.scene || '—' }}</td><td>{{ item.foreground == null ? '—' : item.foreground ? '前台' : '后台' }}</td>
        <td><MemoryTimelineButton :app-id="appId" :anchor="item.lastSampledAt" :device="item.anonymousDeviceId" :process="item.processId" /></td>
      </tr></tbody>
    </table></div>
    <StatusMessage v-else-if="runs.data.value" kind="empty" message="当前窗口没有匹配的运行" />
  </section>
</template>
<style scoped>
td { white-space: normal; overflow-wrap: break-word; max-width: 230px; }
.runs-source-note { margin-left: var(--space-6); color: var(--muted); }
.runs-bucket-select { width: 220px; max-width: 100%; flex-shrink: 0; }
</style>
