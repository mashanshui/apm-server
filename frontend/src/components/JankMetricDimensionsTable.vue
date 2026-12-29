<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import type { JankDimension, JankMetric, MetricDimensionPoint } from '../types/jank'
import { formatMetricDimension, formatMetricStatus, formatNumber } from '../utils/format'

/** 支持的维度进入问题页。 */
const emit = defineEmits<{ drill: [value: string] }>()
defineProps<{ metric: JankMetric; dimension: JankDimension; points: MetricDimensionPoint[] }>()

/** 统一数值保留两位小数对齐展示，缺样保留破折号占位。 */
function formatMetricNumber(number: number | null): string {
  return number === null ? '—' : number.toFixed(2)
}

/** 拆分全限定 Android 类名为短类名与包名前缀，避免窄列出现单词中间硬折行。 */
function splitDimensionLabel(raw: string): { primary: string; packagePrefix: string } {
  const trimmed = raw.trim()
  const dotIndex = trimmed.lastIndexOf('.')
  if (dotIndex > 0 && dotIndex < trimmed.length - 1 && /^[a-z0-9_.$]+$/i.test(trimmed)) {
    return {
      primary: trimmed.slice(dotIndex + 1),
      packagePrefix: trimmed.slice(0, dotIndex),
    }
  }
  return { primary: trimmed, packagePrefix: '' }
}

/** 根据指标状态返回对应语义徽章样式类。 */
function statusBadgeTone(status: string) {
  const normalized = status.trim().toLowerCase()
  if (normalized === 'ok') return 'success'
  if (normalized === 'no_data' || normalized === 'denominator_insufficient') return 'warning'
  return undefined
}
</script>

<template>
  <div v-if="points.length === 0" class="empty-state"><p>当前范围没有多维分析数据</p></div>
  <div v-else class="table-wrap jank-wide-table">
    <table class="data-table analysis-table dimensions-table">
      <caption>平均值与分位数单位为{{ metric === 'fps' ? '帧/秒' : '秒/小时前台时长' }}</caption>
      <thead>
        <tr>
          <th class="dim-col-main">{{ formatMetricDimension(dimension) }} / 算法版本</th>
          <th class="num-col">总记录</th>
          <th class="num-col">{{ metric === 'fps' ? '有效 FPS 记录' : '有效设备日' }}</th>
          <th class="num-col">平均值</th>
          <th class="num-col">P50</th>
          <th class="num-col">P90</th>
          <th class="num-col">P99</th>
          <th>状态</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="(point, index) in points" :key="`${point.dimensionValue}-${point.algorithmVersion}-${index}`">
          <td class="dim-col-main">
            <template v-if="point.dimensionValue">
              <button
                v-if="dimension !== 'algorithmVersion' && !(metric === 'suspension_rate' && dimension === 'scene')"
                class="link-button dim-drill-btn"
                type="button"
                :title="point.dimensionValue"
                @click="emit('drill', point.dimensionValue)"
              >
                <span class="dim-primary">{{ splitDimensionLabel(point.dimensionValue).primary }} →</span>
                <span v-if="splitDimensionLabel(point.dimensionValue).packagePrefix" class="dim-package">
                  {{ splitDimensionLabel(point.dimensionValue).packagePrefix }}
                </span>
              </button>
              <div v-else class="dim-static" :title="point.dimensionValue">
                <span class="dim-primary">{{ splitDimensionLabel(point.dimensionValue).primary }}</span>
                <span v-if="splitDimensionLabel(point.dimensionValue).packagePrefix" class="dim-package">
                  {{ splitDimensionLabel(point.dimensionValue).packagePrefix }}
                </span>
              </div>
            </template>
            <span v-else>（空值）</span>
            <small class="dim-algo">{{ point.algorithmVersion }}</small>
          </td>
          <td class="num-col">{{ formatNumber(point.totalRecords) }}</td>
          <td class="num-col">{{ formatNumber(metric === 'fps' ? point.validRecords : point.validDeviceDayRecords) }}</td>
          <template v-if="metric === 'fps'">
            <td class="num-col">{{ formatMetricNumber(point.averageFps) }}</td>
            <td class="num-col">{{ formatMetricNumber(point.p50Fps) }}</td>
            <td class="num-col">{{ formatMetricNumber(point.p90Fps) }}</td>
            <td class="num-col">{{ formatMetricNumber(point.p99Fps) }}</td>
          </template>
          <template v-else>
            <td class="num-col">{{ formatMetricNumber(point.averageSecondsPerHour) }}</td>
            <td class="num-col">{{ formatMetricNumber(point.p50SecondsPerHour) }}</td>
            <td class="num-col">{{ formatMetricNumber(point.p90SecondsPerHour) }}</td>
            <td class="num-col">{{ formatMetricNumber(point.p99SecondsPerHour) }}</td>
          </template>
          <td>
            <AppBadge :tone="statusBadgeTone(point.status)">{{ formatMetricStatus(point.status) }}</AppBadge>
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style scoped>
caption {
  padding: var(--space-8) var(--space-16);
  color: var(--muted);
  text-align: left;
  font-size: var(--font-size-12);
}

.dimensions-table .dim-col-main {
  min-width: 240px;
  max-width: 380px;
  white-space: normal;
}

.dimensions-table .num-col {
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.dim-drill-btn {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
  max-width: 100%;
  padding: var(--space-2) 0;
  text-align: left;
  line-height: var(--leading-1-35);
}

.dim-static {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  line-height: var(--leading-1-35);
}

.dim-primary {
  font-weight: 600;
  word-break: keep-all;
  overflow-wrap: break-word;
}

.dim-package {
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: var(--font-size-11);
  font-weight: 400;
  word-break: break-word;
}

.dim-algo {
  display: block;
  margin-top: var(--space-3);
  color: var(--muted);
  font-size: var(--font-size-11);
}
</style>
