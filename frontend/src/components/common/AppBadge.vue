<script setup lang="ts">
/** 状态含义和中文文案由业务决定，标签只负责外观。 */
defineProps<{
  /** 未指定时沿用中性底色。 */
  tone?: 'primary' | 'success' | 'warning' | 'danger'
  /** 表格中的紧凑标签保持单行。 */
  singleLine?: boolean
}>()
</script>

<template>
  <span class="badge" :class="[tone && `badge-${tone}`, { 'badge-single-line': singleLine }]"><slot /></span>
</template>
