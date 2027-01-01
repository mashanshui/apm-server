<script setup lang="ts">
import { computed } from 'vue'
import type { StackFrame } from '../types/crash'
import type { DiagnosticThreadStack } from '../types/crashDiagnostics'
import { frameLines, textLines } from '../utils/stackCollapse'
import UnifiedStackViewer from './UnifiedStackViewer.vue'

/** 关联 Java 栈和其他线程共用当前状态与原始帧映射。 */
const props = defineProps<{ stack: DiagnosticThreadStack; rawFrames?: StackFrame[] | null; packageName?: string }>()
/** 未还原时直接使用当前帧。 */
const raw = computed(() => frameLines(props.stack.format === 'raw_frames' ? props.stack.content : props.rawFrames ?? [], props.packageName))
/** 只展示已发布的文本。 */
const restored = computed(() => textLines(props.stack.format === 'retrace_text' ? props.stack.content : null, props.packageName))
</script>

<template>
  <UnifiedStackViewer :raw="raw" :restored="restored" />
</template>
