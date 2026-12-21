<script setup lang="ts">
import type { CrashEventSummary } from '../types/crash'
import { formatDateTime } from '../utils/format'

defineProps<{
  events: CrashEventSummary[]
  nextCursor: string | null
  loading?: boolean
  cursorInvalid?: boolean
  /** 当前正在查看的事件。 */
  selected?: string
  /** 首次加载失败时避免展示空态。 */
  error?: string | null
}>()

/** 切换右侧详情或请求下一批记录。 */
const emit = defineEmits<{
  open: [event: CrashEventSummary]
  next: []
  retry: []
}>()
</script>

<template>
  <div class="report-scroll">
    <button v-for="event in events" :key="event.eventId" type="button" class="report-row"
      :aria-pressed="selected === event.eventId" @click="emit('open', event)">
      <span class="report-line"><strong>版本 {{ event.appVersion }}</strong><time>{{ formatDateTime(event.occurredAt) }}</time></span>
      <span :title="event.anonymousDeviceId ?? ''">设备 ID　{{ event.anonymousDeviceId || '—' }}</span>
      <span>Android {{ event.osVersion || '—' }}　{{ event.deviceModel || '—' }}</span>
      <span class="report-line">
        <span :title="event.buildId">{{ event.groupingKind === 'temporary' ? '临时' : '正式' }} · {{ event.buildId || '—' }}</span>
        <span>{{ { pending: '待处理', failed: '还原失败', symbolicated: '已还原' }[event.symbolicationStatus] }}</span>
      </span>
    </button>
    <div v-if="error" class="notice">
      {{ error }}
      <button class="link-button" type="button" @click="emit('retry')">{{ cursorInvalid ? '重新查询' : '重试' }}</button>
    </div>
    <div v-else-if="loading" class="loading-state">正在加载上报…</div>
    <div v-else-if="!events.length" class="empty-state">当前范围没有上报，临时问题可能已重新归组。请调整筛选或返回问题列表。</div>
    <div v-if="events.length && !loading" class="pagination-actions">
      <span v-if="cursorInvalid">游标已失效，请重新查询</span>
      <button v-if="nextCursor" class="button" type="button" :disabled="cursorInvalid" @click="emit('next')">加载更多</button>
      <span v-else>已加载全部记录</span>
    </div>
  </div>
</template>

<style scoped>
.report-scroll { min-height: 0; overflow: auto; overscroll-behavior: contain; }
.report-row {
  width: 100%; display: grid; gap: 6px; text-align: left; padding: 14px 18px;
  color: var(--text); border: 0; border-bottom: 1px solid var(--line);
  background: white; font-size: 13px; line-height: 1.5; font-variant-numeric: tabular-nums;
}
.report-row > span, .report-line > :first-child { overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.report-line { display: flex; justify-content: space-between; gap: 8px; }
.report-line > :last-child { flex-shrink: 0; }
.report-row > span:last-child { font-size: 12px; color: var(--muted); }
.report-row:is(:focus-visible, :hover) > span, .report-row:is(:focus-visible, :hover) .report-line > :first-child {
  white-space: normal; overflow-wrap: anywhere;
}
.report-row:hover { background: var(--surface-soft); }
.report-row[aria-pressed=true] { color: #085fd7; background: #e6f3ff; box-shadow: inset -4px 0 #176cff; }
.report-row[aria-pressed=true] > span { color: inherit; }
.report-row:focus-visible { outline: 2px solid var(--primary); outline-offset: -3px; }
.pagination-actions, .empty-state { padding: 16px; justify-content: center; color: var(--muted); font-size: 13px; }
</style>
