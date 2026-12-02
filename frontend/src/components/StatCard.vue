<script setup lang="ts">
import { computed } from 'vue'

/** 统计指标卡片入参：支持默认、警告、成功与危险四种语义色条。 */
const props = defineProps<{
  /** 指标名称。 */
  label: string
  /** 已格式化的指标数值，缺失时通常为“—”。 */
  value: string
  /** 指标口径或状态说明。 */
  footnote: string
  /** 语义色调，驱动卡片顶部信号条与数值强调色。 */
  tone?: 'default' | 'warning' | 'success' | 'danger'
}>()

/** 判断当前值是否为无数据占位，用于弱化展示空值。 */
const isPlaceholder = computed(() => props.value === '—' || props.value === '-')
</script>

<template>
  <section class="panel stat-card" :class="tone && tone !== 'default' ? `stat-${tone}` : ''">
    <div class="stat-label">{{ label }}</div>
    <div class="stat-value" :class="{ 'is-placeholder': isPlaceholder }">{{ value }}</div>
    <div class="stat-footnote">{{ footnote }}</div>
  </section>
</template>
