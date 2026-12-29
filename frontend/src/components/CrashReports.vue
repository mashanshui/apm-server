<script setup lang="ts">
import { computed, watch } from 'vue'
import EventTable from './EventTable.vue'
import { useCrashIssueEvents } from '../composables/useCrashIssueEvents'
import type { CrashFilterForm } from '../types/crash'
import { formatNumber } from '../utils/format'

/** 父组件按应用、指纹和筛选重建本栏，选择变化时保留实例。 */
const props = defineProps<{ appId: string; fingerprint: string; filters: CrashFilterForm; selected: string }>()
/** 仅传递事件标识，避免预取整页诊断。 */
const emit = defineEmits<{ select: [id: string] }>()
/** 摘要与上报各自独立加载及重试。 */
const { rows, loading, error, nextCursor, cursorInvalid, load, issue, loadSummary, summaryLoading, summaryError }
  = useCrashIssueEvents(props.appId, props.fingerprint, props.filters)
/** 直达事件不在首批时，保留原选择并提示。 */
const outside = computed(() => props.selected && !rows.value.some(row => row.eventId === props.selected))

watch([rows, () => props.selected], () => {
  if (!props.selected && rows.value.length) emit('select', rows.value[0].eventId)
})
void loadSummary()
void load()
</script>

<template>
  <aside id="crash-reports" aria-label="当前问题的上报记录">
    <div class="report-summary">
      <span v-if="summaryLoading">正在加载统计…</span>
      <span v-else-if="summaryError">{{ summaryError }} <button class="link-button" @click="loadSummary()">重试统计</button></span>
      <template v-else-if="issue">
        <div>发生次数<strong>{{ formatNumber(issue.eventCount) }}</strong></div>
        <div>影响设备数<strong>{{ formatNumber(issue.affectedDeviceCount) }}</strong></div>
      </template>
      <span v-else>当前范围暂无问题统计</span>
    </div>
    <header><h2>最近上报</h2><span>已加载 {{ rows.length }} 条</span></header>
    <p v-if="outside && !loading">指定事件不在已加载的记录中</p>
    <EventTable :events="rows" :selected="selected" :loading="loading" :error="error"
      :next-cursor="nextCursor" :cursor-invalid="cursorInvalid" @open="emit('select', $event.eventId)"
      @next="load(true)" @retry="load(!cursorInvalid && !!nextCursor)" />
    <footer>分页期间新增上报或重新归组可能改变列表。</footer>
  </aside>
</template>

<style scoped>
aside { display: flex; flex-direction: column; min-width: 0; border-right: 1px solid var(--line); }
.report-summary {
  display: flex; align-items: center; justify-content: space-around; padding: var(--space-14); margin: var(--space-16);
  text-align: center; font-size: var(--font-size-13); color: var(--muted-strong); background: var(--crash-report-bg); border-radius: var(--radius-md);
}
strong { display: block; font-size: var(--font-size-24); font-weight: 600; color: var(--text-strong); }
header { display: flex; align-items: center; justify-content: space-between; border-bottom: 1px solid var(--line); padding: 0 var(--space-18); }
header, footer, p { font-size: var(--font-size-12); color: var(--muted); }
h2 { color: var(--primary); border-bottom: 2px solid; padding: 0 0 var(--space-10); margin: 0; font-size: var(--font-size-15); }
footer, p { padding: var(--space-10) var(--space-18); margin: 0; }
footer { margin-top: auto; border-top: 1px solid var(--line); }
</style>
