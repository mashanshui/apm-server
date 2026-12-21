<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'

/** 仅接收调用方已授权的原值。相邻位置显示全文时只绘制按钮。 */
const props = defineProps<{ label: string; value?: string | null; buttonOnly?: boolean; showLabel?: boolean }>()
/** 空白值不可复制，其他值不裁剪。 */
const available = computed(() => !!props.value?.trim())
/** 当前操作的结果。 */
const result = ref<'ok' | 'failed'>()
/** 防止旧剪贴板操作覆盖后续操作与字段。 */
let generation = 0

/** 使尚未完成的复制失效。 */
function reset() {
  generation++
  result.value = undefined
}
watch(() => [props.value, props.label], reset, { flush: 'sync' })
onBeforeUnmount(reset)

/** 原样写入，拒绝时允许选择纯文本。日志不包含字段内容。 */
async function copy() {
  if (!available.value || !props.value) return
  reset()
  /** 当前请求序号。 */
  const id = generation
  try {
    await navigator.clipboard.writeText(props.value)
    if (id !== generation) return
    result.value = 'ok'
    console.debug('[分析页面] 已复制字段')
  } catch {
    if (id !== generation) return
    result.value = 'failed'
    console.warn('[分析页面] 剪贴板不可用')
  }
}
</script>

<template>
  <span class="copy-value" @click.stop @keydown.stop>
    <button type="button" :class="buttonOnly ? 'identity-copy-button' : 'link-button compact-copy'"
      :disabled="!available" :aria-label="'复制' + label" @click="copy">
      <code v-if="!buttonOnly">{{ !available ? '—' : value && value.length > 15 ? value.slice(0, 6) + '…' + value.slice(-5) : value }}</code>
      复制{{ showLabel ? label : '' }}
    </button>
    <span v-if="result === 'ok'" role="status">已复制{{ label }}</span>
    <span v-if="result === 'failed'" role="alert">复制{{ label }} 失败，请手动复制</span>
    <code v-if="available && (!buttonOnly || result === 'failed')" class="full-value"
      :class="{ fallback: result === 'failed' }" tabindex="0">{{ value }}</code>
  </span>
</template>

<style scoped>
.copy-value { display:inline-block; max-width:100%; font-size:12px; overflow-wrap:anywhere; vertical-align:middle; }
.compact-copy { display:inline-flex; flex-wrap:wrap; gap:4px; align-items:center; font-size:12px; max-width:100%; }
.full-value { display:none; white-space:pre-wrap; user-select:all; }
.copy-value:is(:hover,:focus-within) .full-value, .full-value.fallback { display:block; }
</style>
