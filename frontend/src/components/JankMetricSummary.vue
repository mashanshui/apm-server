<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import type { FpsMetricsResponse, SuspensionRateResponse } from '../types/jank'
import { formatNumber } from '../utils/format'

defineProps<{ metric: 'fps' | 'suspension_rate'; response: FpsMetricsResponse | SuspensionRateResponse }>()

/** 格式化指标主数值，空值返回破折号，避免在主数字中拼入长单位造成断行。 */
function formatValue(number: number | null): string {
  return number === null ? '—' : formatNumber(number)
}

/** 将指标汇总状态映射为可读中文说明。 */
function statusText(status: string): string {
  if (status === 'no_data') return '当前范围无记录'
  if (status === 'no_valid_data') return '没有有效 FPS 记录'
  if (status === 'denominator_insufficient') return '前台时长分母不足'
  return status === 'ok' ? '数据正常' : status
}
</script>

<template>
  <div v-if="response.metrics.length === 0" class="empty-state"><p>{{ statusText(response.status) }}</p></div>
  <div v-else class="metric-algorithm-list">
    <section v-for="item in response.metrics" :key="item.algorithmVersion" class="metric-algorithm-block">
      <div class="metric-algorithm-heading">
        <div>
          <h3>算法 {{ item.algorithmVersion }}</h3>
          <p>
            {{ statusText(item.status) }}
            <span class="metric-unit-note">
              · 单位：{{ metric === 'fps' ? '帧/秒' : '秒/小时前台时长' }}
            </span>
          </p>
        </div>
        <AppBadge>{{ formatNumber(item.totalRecords) }} 条原始记录</AppBadge>
      </div>
      <div v-if="metric === 'fps' && 'averageFps' in item" class="stats-grid analysis-stats metric-stats-grid">
        <div class="metric-stat"><span class="metric-stat-head"><span>平均值</span><small>帧/秒</small></span><strong>{{ formatValue(item.averageFps) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>P50</span><small>帧/秒</small></span><strong>{{ formatValue(item.p50Fps) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>P90</span><small>帧/秒</small></span><strong>{{ formatValue(item.p90Fps) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>P99</span><small>帧/秒</small></span><strong>{{ formatValue(item.p99Fps) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>总记录</span></span><strong>{{ formatNumber(item.totalRecords) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>有效 FPS 记录</span></span><strong>{{ formatNumber(item.validRecords) }}</strong></div>
      </div>
      <div v-else-if="metric === 'suspension_rate' && 'averageSecondsPerHour' in item" class="stats-grid analysis-stats metric-stats-grid">
        <div class="metric-stat"><span class="metric-stat-head"><span>平均值</span><small>秒/时</small></span><strong>{{ formatValue(item.averageSecondsPerHour) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>P50</span><small>秒/时</small></span><strong>{{ formatValue(item.p50SecondsPerHour) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>P90</span><small>秒/时</small></span><strong>{{ formatValue(item.p90SecondsPerHour) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>P99</span><small>秒/时</small></span><strong>{{ formatValue(item.p99SecondsPerHour) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>原始区间</span></span><strong>{{ formatNumber(item.totalRecords) }}</strong></div>
        <div class="metric-stat"><span class="metric-stat-head"><span>有效设备日</span></span><strong>{{ formatNumber(item.validDeviceDayRecords) }}</strong></div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.metric-unit-note {
  color: var(--muted);
}

.metric-stat-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-6);
}

.metric-stat-head small {
  color: var(--muted);
  font-size: var(--font-size-11);
  font-weight: 500;
  white-space: nowrap;
}

.metric-stat strong {
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
</style>
