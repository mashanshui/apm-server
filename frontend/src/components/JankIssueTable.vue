<script setup lang="ts">
import type { JankIssueSummary } from '../types/jank'
import { formatDateTime, formatNumber } from '../utils/format'
import CopyableValue from './CopyableValue.vue'
import TruncatedId from './TruncatedId.vue'

/** 顺序完全由服务端决定。 */
defineProps<{
  issues: JankIssueSummary[]
  loading?: boolean
  sortBy?: string
  order?: string
  overview?: boolean
}>()
/** 排序和详情导航。 */
const emit = defineEmits<{ open: [issue: JankIssueSummary]; sort: [key: string] }>()
/** 白名单列。 */
const columns = {
  lastSeenAt: '最近发生',
  eventCount: '发生次数',
  affectedDeviceCount: '影响设备',
  p90DurationMs: '精确消息 P90',
}
/** 保留合法零。 */
function ms(n: number | null) {
  return n == null ? '—' : formatNumber(n) + ' ms'
}
</script>
<template>
  <div v-if="loading" class="loading-state">正在加载卡顿问题…</div>
  <div v-else-if="!issues.length" class="empty-state">当前筛选范围没有卡顿问题</div>
  <div v-else class="table-wrap">
    <table class="data-table analysis-table">
      <thead>
        <tr>
          <th>场景 / 关键方法 / 指纹</th>
          <th v-for="(label, key) in columns" :key="key">
            <button class="link-button" :disabled="overview" @click="emit('sort', key)">
              {{ label }} {{ sortBy === key ? (order === 'asc' ? '↑' : '↓') : '' }}
            </button>
          </th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="item in issues" :key="item.fingerprint" @click="emit('open', item)">
          <td>
            <strong>{{ item.scene || '场景未知' }}</strong>
            <div>
              {{ item.summary || '暂无关键方法' }}
              <small v-if="item.summarySource === 'application'">业务帧（推断）</small>
            </div>
            <div class="fingerprint-row">
              <TruncatedId as="button" :mono="true" class="link-button fingerprint" :value="item.fingerprint" />
              <CopyableValue button-only label="指纹" :value="item.fingerprint" />
            </div>
          </td>
          <td>{{ formatDateTime(item.lastSeenAt) }}</td>
          <td>{{ item.eventCount }}</td>
          <td>{{ item.affectedDeviceCount }}</td>
          <td tabindex="0">
            {{ ms(item.exactMessageDuration.p90Ms) }}
            <span role="tooltip"
              >精确消息 P50 / P90 / P99<br />{{ ms(item.exactMessageDuration.p50Ms) }} /
              {{ ms(item.exactMessageDuration.p90Ms) }} / {{ ms(item.exactMessageDuration.p99Ms) }}</span
            >
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>
<style scoped>
tbody tr {
  cursor: pointer;
}
td:first-child {
  max-width: 380px;
  white-space: normal;
  overflow-wrap: anywhere;
  line-height: var(--leading-1-7);
}
.fingerprint {
  white-space: nowrap;
  text-align: left;
  font: var(--font-size-12) var(--font-mono);
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  vertical-align: middle;
}
td:last-child {
  position: relative;
  color: var(--jank-warning);
  font-weight: 600;
}
[role='tooltip'] {
  display: none;
  position: absolute;
  right: 8px;
  top: 0;
  background: var(--jank-title);
  color: var(--on-accent);
  padding: var(--space-9) var(--space-14);
  border-radius: var(--radius-sm);
  white-space: nowrap;
  z-index: 2;
}
td:hover [role='tooltip'],
td:focus [role='tooltip'] {
  display: block;
}
</style>
