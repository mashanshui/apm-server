<script setup lang="ts">
import { computed } from 'vue'
import type { MemoryLeakReportDetail } from '../types/memoryLeak'
import CopyableValue from './CopyableValue.vue'
import MemoryLeakPathChain from './MemoryLeakPathChain.vue'
import TruncatedId from './TruncatedId.vue'
import { formatDateTime } from '../utils/format'

/** 仅比较通过签名校验的两个不同事件。 */
const props = defineProps<{ current: MemoryLeakReportDetail; other: MemoryLeakReportDetail; signature: string }>()
/** 目标可能不是报告中的第一条路径。 */
const sides = computed(() => [props.current, props.other].map(report => ({
  report, path: report.paths.find(path => path.signature === props.signature)!,
})))
/** 以 SDK 原始顺序查首差，空声明类统一为空串。 */
const difference = computed(() => {
  const [a,b] = sides.value.map(side => side.path)
  const changes = []
  if (a.gcRoot !== b.gcRoot) changes.push('GC Root 不同')
  if (a.leakReason !== b.leakReason) changes.push('原因不同')
  if (a.path.length !== b.path.length) changes.push('路径长度不同')
  const length = Math.max(a.path.length,b.path.length)
  for (let index = 0; index < length; index++) {
    const left = a.path[index]
    const right = b.path[index]
    if (!left || !right) return { changes, index, label: '额外节点' }
    const fields = ['referenceType','declaredClass','reference'] as const
    const changed = fields.filter(key => (left[key] ?? '') !== (right[key] ?? ''))
    if (changed.length) return { changes, index, label: changed.join('、') }
  }
  return { changes, index: -1, label: '节点字段一致' }
})
</script>
<template>
  <section class="comparison">
    <h3>同组路径比较</h3>
    <p>{{ difference.changes.join(' · ') }} {{ difference.index >= 0 ? '首处差异在第 ' + (difference.index+1) + ' 个节点 · ' : '' }}{{ difference.label }}</p>
    <p>仅比较路径字段，不能据此判断对象身份或因果。</p>
    <div class="sides">
      <article v-for="({ report, path }, index) in sides" :key="report.eventId">
        <strong>{{ index ? '对比报告' : '当前报告' }} · {{ formatDateTime(report.occurredAt) }}</strong>
        <p class="comparison-event-row">
          <span class="id-inline-row-compact comparison-event-id-wrap">
            <TruncatedId :value="report.eventId" class="comparison-event-id" />
            <CopyableValue button-only label="事件 ID" :value="report.eventId" />
          </span>
          <span class="comparison-event-meta">· {{ report.appVersion }} · {{ report.deviceModel || '—' }}</span>
        </p>
        <p v-if="report.dumpReason === 'reanalysis'">历史堆重分析（原进程未知）</p>
        <p>GC Root {{ path.gcRoot || '—' }} · {{ path.leakReason || '—' }} · {{ path.path.length }} 个节点</p>
        <MemoryLeakPathChain :path="path.path" :package-name="report.packageName" :highlight="difference.index" />
      </article>
    </div>
  </section>
</template>
<style scoped>
.sides { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:var(--space-12); }
article { padding:var(--space-12); background:var(--comparison-bg); border-radius:var(--radius-md); min-width:0; }
.comparison { font-size:var(--font-size-13); overflow-wrap:anywhere; }
.comparison-event-row { display:flex; flex-wrap:wrap; align-items:center; gap:var(--space-6); min-width:0; overflow-wrap:normal; }
.comparison-event-id-wrap { max-width:100%; }
.comparison-event-id { max-width:220px; font-size:var(--font-size-12); }
.comparison-event-meta { flex-shrink:0; color:var(--memory-secondary); }
</style>
