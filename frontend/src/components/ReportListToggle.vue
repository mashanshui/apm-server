<script setup lang="ts">
/** 由详情页管理列表状态，按钮只负责切换和无障碍提示。 */
defineProps<{
  /** 上报栏元素 ID。 */
  controls: string
  /** 上报栏当前是否可见。 */
  expanded: boolean
}>()
/** 请求父页面切换上报栏。 */
defineEmits<{ toggle: [] }>()
</script>

<template>
  <button
    type="button"
    class="report-toggle"
    :aria-controls="controls"
    :aria-expanded="expanded"
    :aria-label="expanded ? '折叠上报列表' : '展开上报列表'"
    :title="expanded ? '折叠上报列表' : '展开上报列表'"
    @click="$emit('toggle')"
  >
    <svg aria-hidden="true" width="12" height="16" viewBox="0 0 12 16" fill="none">
      <path d="M8 3 2 8l6 5" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
    </svg>
  </button>
</template>

<style scoped>
.report-toggle {
  position: absolute;
  top: 50%;
  transform: translateY(-50%);
  left: 0;
  display: grid;
  place-items: center start;
  width: 24px;
  height: 52px;
  border: 0;
  padding: 0 0 0 var(--space-2);
  border-radius: 0 var(--radius-12) var(--radius-12) 0;
  background: transparent;
  color: var(--on-accent);
  cursor: pointer;
  z-index: 1;
}
.report-toggle::before {
  content: '';
  position: absolute;
  inset: 0 8px 0 0;
  background: var(--toggle-muted);
  border-radius: 0 var(--radius-12) var(--radius-12) 0;
  z-index: -1;
}
.report-toggle:hover::before,
.report-toggle:focus-visible::before {
  background: var(--toggle-active);
}
.report-toggle[aria-expanded='false'] svg {
  transform: rotate(180deg);
}
</style>
