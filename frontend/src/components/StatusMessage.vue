<script setup lang="ts">
import AppButton from './common/AppButton.vue'
/** 通用区域状态反馈入参：覆盖加载中、空数据与错误重试。 */
withDefaults(defineProps<{
  /** 状态类型。 */
  kind: 'loading' | 'empty' | 'error'
  /** 向用户展示的清晰说明文案。 */
  message: string
  /** 错误状态下重试按钮的文案。 */
  actionLabel?: string
}>(), {
  actionLabel: '重试',
})

/** 触发错误状态下的重新加载动作。 */
const emit = defineEmits<{ retry: [] }>()

/** 派发重试事件并记录调试日志，便于排查重试流程。 */
function handleRetry(): void {
  console.debug('[StatusMessage] 用户触发状态卡片重试操作')
  emit('retry')
}
</script>

<template>
  <div :class="`${kind}-state`" role="status">
    <div class="status-inner">
      <span v-if="kind === 'loading'" class="status-spinner" aria-hidden="true" />
      <span v-else-if="kind === 'error'" class="status-glyph" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 8v5M12 16.5h.01" />
        </svg>
      </span>
      <span v-else class="status-glyph" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M4 17l5-5 4 4 7-8" />
          <path d="M3 20h18" />
        </svg>
      </span>
      <p>{{ message }}</p>
      <AppButton
        v-if="kind === 'error'"
        type="button"
        @click="handleRetry"
      >
        {{ actionLabel }}
      </AppButton>
    </div>
  </div>
</template>
