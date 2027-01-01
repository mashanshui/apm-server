<script setup lang="ts">
import { computed } from 'vue'
import type { CrashPayload } from '../types/crash'
import { chainLines, textLines } from '../utils/stackCollapse'
import UnifiedStackViewer from './UnifiedStackViewer.vue'

/** 首次成功固定的文本与事实层副本。 */
const props = defineProps<{ crash?: CrashPayload | null; restored?: string; packageName?: string }>()
/** 按异常层级构造原始行。 */
const raw = computed(() => chainLines(props.crash, props.packageName))
/** 保留内联与候选的原始顺序。 */
const restoredLines = computed(() => textLines(props.restored, props.packageName))
</script>

<template>
  <section class="panel detail-card">
    <h2>{{ restoredLines.length ? '还原堆栈' : '异常链与堆栈' }}</h2>
    <p v-if="restoredLines.length">首次成功结果已固定。完整保留内联与候选；成功不保证每一帧都准确。</p>
    <UnifiedStackViewer v-if="raw.length || restoredLines.length" :raw="raw" :restored="restoredLines" />
    <p v-else>没有可展示的异常链</p>
  </section>
</template>
