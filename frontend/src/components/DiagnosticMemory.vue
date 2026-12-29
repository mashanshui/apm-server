<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import type { DiagnosticMemory } from '../types/crashDiagnostics'
import { bytes, partitionText } from '../utils/diagnostics'

/** 当前事件已经授权返回的内存分区；null 表示未采集。 */
defineProps<{ memory: DiagnosticMemory | null }>()
/** 内存指标名称明确区分 Runtime 堆和 Debug PSS。 */
const memoryMetrics: Array<{ key: keyof DiagnosticMemory; label: string }> = [
  { key: 'javaHeapUsedBytes', label: 'Runtime Java 堆已用' },
  { key: 'javaHeapMaxBytes', label: 'Runtime Java 堆上限' },
  { key: 'javaHeapPssBytes', label: 'Java 堆 PSS' },
  { key: 'nativeHeapPssBytes', label: 'Native 堆 PSS' },
  { key: 'nativeHeapAllocatedBytes', label: 'Native 堆已分配' },
  { key: 'totalPssBytes', label: '进程总 PSS' },
  { key: 'rssBytes', label: '进程 RSS' },
  { key: 'vssBytes', label: '进程 VSS' },
  { key: 'swapBytes', label: '进程 Swap' },
]
/** 可展开的有界 proc 文本。 */
const memoryTexts = [{ key: 'meminfo', label: 'meminfo' }, { key: 'statusText', label: '进程 status' }, { key: 'limits', label: '进程 limits' }] as const
</script>

<template>
  <section class="panel detail-card diagnostic-card" aria-label="内存快照">
    <div class="panel-header">
      <div><h2>内存快照</h2><p>Runtime 堆与 Debug PSS 口径独立展示，空值表示未知。</p></div>
      <AppBadge>{{ partitionText(memory) }}</AppBadge>
    </div>
    <div class="diagnostic-section">
      <template v-if="memory">
        <dl class="diagnostic-grid memory-grid"><div v-for="metric in memoryMetrics" :key="metric.key"><dt>{{ metric.label }}</dt><dd>{{ bytes(memory[metric.key]) }}</dd></div></dl>
        <div class="diagnostic-details">
          <template v-for="item in memoryTexts" :key="item.key">
            <details v-if="memory[item.key]?.trim()" open>
              <summary>{{ item.label }}</summary>
              <pre class="diagnostic-pre">{{ memory[item.key] }}</pre>
            </details>
            <p v-else class="diagnostic-empty">{{ item.label }}：{{ memory[item.key] == null ? '未取得原文。' : '内容为空。' }}</p>
          </template>
        </div>
      </template>
      <p v-else class="diagnostic-empty">未采集内存信息。</p>
    </div>
  </section>
</template>
