<script setup lang="ts">
import { computed, ref, watch } from 'vue'

/** 只接收已应用条件，摘要仅列字段名。 */
const props = defineProps<{ applied: Record<string, unknown> }>()
/** 原生控件折叠时保留所有输入。 */
const panel = ref<HTMLDetailsElement>()
/** 已提交的非默认字段。 */
const names = computed(() => Object.keys(props.applied).filter(key => props.applied[key]))
watch(() => props.applied, (next, previous) => {
  if (panel.value && names.value.some(key => next[key] !== previous[key])) panel.value.open = true
})

/** 原生约束校验先展开再由浏览器聚焦出错控件。 */
function reveal() {
  if (panel.value) panel.value.open = true
}
</script>

<template>
  <details ref="panel" class="advanced-filter" :open="names.length > 0" @invalid.capture="reveal">
    <summary>高级筛选<span v-if="names.length"> · 已应用 {{ names.join('、') }}</span></summary>
    <div class="filter-grid advanced-filter-grid"><slot /></div>
  </details>
</template>
