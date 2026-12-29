<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import TruncatedId from './TruncatedId.vue'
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
      <span class="report-line"><strong :title="event.appVersion">版本 {{ event.appVersion }}</strong><time>{{ formatDateTime(event.occurredAt) }}</time></span>
      <span class="report-id-line"><span class="report-id-label">设备 ID</span><TruncatedId :focusable="false" :value="event.anonymousDeviceId" /></span>
      <span :title="event.deviceModel ?? undefined">Android {{ event.osVersion || '—' }}　{{ event.deviceModel || '—' }}</span>
      <span class="report-line">
        <span class="report-id-line">
          <span class="report-id-label">{{ event.groupingKind === 'temporary' ? '临时' : '正式' }} ·</span>
          <TruncatedId :focusable="false" :value="event.buildId" />
        </span>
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
      <AppButton v-if="nextCursor" type="button" :disabled="cursorInvalid" @click="emit('next')">加载更多</AppButton>
      <span v-else>已加载全部记录</span>
    </div>
  </div>
</template>

<style scoped>
.report-scroll { min-height: 0; overflow: auto; overscroll-behavior: contain; }
.report-row {
  width: 100%; display: grid; gap: var(--space-6); text-align: left; padding: var(--space-14) var(--space-18);
  color: var(--text); border: 0; border-bottom: 1px solid var(--line);
  background: var(--surface); font-size: var(--font-size-13); line-height: var(--leading-1-5); font-variant-numeric: tabular-nums;
}
.report-row > span, .report-line > :first-child { overflow: hidden; white-space: nowrap; text-overflow: ellipsis; min-width: 0; }
.report-id-line { display: inline-flex; align-items: center; gap: var(--space-6); min-width: 0; max-width: 100%; }
.report-id-label { flex-shrink: 0; }
.report-id-line > .truncated-id { flex: 0 1 auto; min-width: 0; }
.report-line { display: flex; justify-content: space-between; gap: var(--space-8); }
.report-line > :last-child { flex-shrink: 0; }
.report-row > span:last-child { font-size: var(--font-size-12); color: var(--muted); }
.report-row:hover { background: var(--surface-soft); }
.report-row[aria-pressed=true] { color: var(--report-active); background: var(--report-bg); box-shadow: var(--shadow-report); }
.report-row[aria-pressed=true] > span { color: inherit; }
.report-row:focus-visible { outline: 2px solid var(--primary); outline-offset: -3px; }
.pagination-actions, .empty-state { padding: var(--space-16); justify-content: center; color: var(--muted); font-size: var(--font-size-13); }
</style>
