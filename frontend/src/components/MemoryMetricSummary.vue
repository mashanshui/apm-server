<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import type { MemoryMetric, MemoryMetricStats, MemoryPercentile } from '../types/memory'
import { formatNumber } from '../utils/format'

/** 当前指标、运行峰值统计及当前激活的趋势分位数。 */
const props = withDefaults(defineProps<{
  metric: MemoryMetric
  stats: MemoryMetricStats
  activePercentile?: MemoryPercentile
}>(), {
  activePercentile: 'p95',
})

/** 点击分位卡片时通知父组件联动切换趋势分位，不触发重新查询。 */
const emit = defineEmits<{
  selectPercentile: [percentile: MemoryPercentile]
}>()

/** 三项内存指标名称。 */
const labels: Record<MemoryMetric, string> = { pss: 'PSS', vss: 'VSS', java_heap: 'Java 堆' }
/** 服务端提供的五项统计卡片，分位项可点击联动趋势。 */
const cards: readonly {
  key: 'averageBytes' | 'p50Bytes' | 'p90Bytes' | 'p95Bytes' | 'p99Bytes'
  label: string
  percentile?: MemoryPercentile
}[] = [
  { key: 'averageBytes', label: '平均值' },
  { key: 'p50Bytes', label: 'P50', percentile: 'p50' },
  { key: 'p90Bytes', label: 'P90', percentile: 'p90' },
  { key: 'p95Bytes', label: 'P95', percentile: 'p95' },
  { key: 'p99Bytes', label: 'P99', percentile: 'p99' },
]

/** 将有效字节数转换为 MiB，缺失保持占位。 */
function value(raw: number | null): string {
  return raw === null ? '—' : `${(raw / 1_048_576).toFixed(2)}`
}
</script>

<template>
  <div v-if="stats.status === 'no_data'" class="empty-state"><p>当前筛选范围没有 {{ labels[props.metric] }} 有效运行峰值</p></div>
  <div v-else class="memory-summary">
    <div class="memory-summary-heading">
      <div>
        <h3>{{ labels[props.metric] }}</h3>
        <p>按去重后的有效运行峰值计算 · 点击 P50/P90/P95/P99 可联动切换趋势分位</p>
      </div>
      <AppBadge>{{ formatNumber(stats.runCount) }} 次有效运行</AppBadge>
    </div>
    <div class="stats-grid analysis-stats memory-stats-grid">
      <template v-for="card in cards" :key="card.key">
        <button
          v-if="card.percentile"
          type="button"
          class="metric-stat metric-stat-button"
          :class="{ 'primary-stat': card.percentile === props.activePercentile }"
          :aria-pressed="card.percentile === props.activePercentile ? 'true' : 'false'"
          @click="emit('selectPercentile', card.percentile)"
        >
          <span>{{ card.label }}</span>
          <strong>{{ value(stats[card.key]) }}</strong>
        </button>
        <section v-else class="metric-stat">
          <span>{{ card.label }}</span>
          <strong>{{ value(stats[card.key]) }}</strong>
        </section>
      </template>
    </div>
  </div>
</template>

<style scoped>
.metric-stat-button {
  width: 100%;
  text-align: left;
  cursor: pointer;
  transition: border-color 140ms ease, background-color 140ms ease, box-shadow 140ms ease;
}

.metric-stat-button:hover {
  border-color: var(--primary);
}

.metric-stat-button:focus-visible {
  outline: 2px solid var(--primary);
  outline-offset: 2px;
}
</style>
