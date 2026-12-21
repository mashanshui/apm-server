<script setup lang="ts">
import type { JankDimension, JankMetric, MetricDimensionPoint } from '../types/jank'
import { formatNumber } from '../utils/format'
/** 支持的维度进入问题页。 */
const emit = defineEmits<{ drill: [value: string] }>()
defineProps<{ metric: JankMetric; dimension: JankDimension; points: MetricDimensionPoint[] }>()
/** 表头已标明统一单位，缺样保留占位。 */
function value(number: number | null): string {
  return number === null ? '—' : formatNumber(number)
}
</script>

<template>
  <div v-if="points.length === 0" class="empty-state"><p>当前范围没有多维分析数据</p></div>
  <div v-else class="table-wrap jank-wide-table">
    <table class="data-table analysis-table">
      <caption>平均值与分位数单位为{{ metric === 'fps' ? '帧/秒' : '秒/小时前台时长' }}</caption>
      <thead>
        <tr>
          <th>{{ dimension }} / 算法版本</th>
          <th>总记录</th>
          <th>{{ metric === 'fps' ? '有效 FPS 记录' : '有效设备日' }}</th>
          <th>平均值</th>
          <th>P50</th>
          <th>P90</th>
          <th>P99</th>
          <th>状态</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="(point, index) in points" :key="`${point.dimensionValue}-${point.algorithmVersion}-${index}`">
          <td>
            <button
              v-if="
                point.dimensionValue &&
                dimension !== 'algorithmVersion' &&
                !(metric === 'suspension_rate' && dimension === 'scene')
              "
              class="link-button"
              @click="emit('drill', point.dimensionValue)"
            >
              {{ point.dimensionValue }} →</button
            ><span v-else>{{ point.dimensionValue || '（空值）' }}</span>
            <small>{{ point.algorithmVersion }}</small>
          </td>
          <td>{{ formatNumber(point.totalRecords) }}</td>
          <td>{{ formatNumber(metric === 'fps' ? point.validRecords : point.validDeviceDayRecords) }}</td>
          <template v-if="metric === 'fps'"
            ><td>{{ value(point.averageFps) }}</td>
            <td>{{ value(point.p50Fps) }}</td>
            <td>{{ value(point.p90Fps) }}</td>
            <td>{{ value(point.p99Fps) }}</td></template
          >
          <template v-else
            ><td>{{ value(point.averageSecondsPerHour) }}</td>
            <td>{{ value(point.p50SecondsPerHour) }}</td>
            <td>{{ value(point.p90SecondsPerHour) }}</td>
            <td>{{ value(point.p99SecondsPerHour) }}</td></template
          >
          <td>
            <span class="badge">{{ point.status }}</span>
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style scoped>
caption { padding: 8px 12px; color: var(--muted); text-align: left; font-size: 12px; }
</style>
