<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'

/** 问号帮助悬浮框入参：由父级控制互斥展开状态。 */
const props = defineProps<{
  /** 参数唯一标识，用于无障碍关联。 */
  fieldId: string
  /** 参数中文名。 */
  label: string
  /** 参数作用说明。 */
  description: string
  /** 建议取值范围说明。 */
  recommendedRange: string
  /** 允许范围文本。 */
  allowedRangeText: string
  /** 默认值文本。 */
  defaultValueText: string
  /** 当前是否处于展开态。 */
  open: boolean
}>()

/** 问号悬浮框事件。 */
const emit = defineEmits<{
  /** 点击问号按钮请求切换展开态。 */
  toggle: []
  /** 点击外部或按 Esc 请求关闭悬浮框。 */
  close: []
}>()

/** 组件根容器引用，用于识别外部点击。 */
const rootRef = ref<HTMLElement | null>(null)

/** 点击问号图标切换当前参数说明悬浮框。 */
function handleToggle() {
  emit('toggle')
}

/** 监听页面点击，点到悬浮框外部时关闭。 */
function handleDocumentClick(event: MouseEvent) {
  if (!props.open) return
  const target = event.target as Node | null
  if (rootRef.value && target && !rootRef.value.contains(target)) {
    emit('close')
  }
}

/** 监听键盘 Esc 键，快速关闭当前悬浮框。 */
function handleKeydown(event: KeyboardEvent) {
  if (props.open && event.key === 'Escape') {
    emit('close')
  }
}

onMounted(() => {
  document.addEventListener('click', handleDocumentClick)
  document.addEventListener('keydown', handleKeydown)
})

onBeforeUnmount(() => {
  document.removeEventListener('click', handleDocumentClick)
  document.removeEventListener('keydown', handleKeydown)
})
</script>

<template>
  <span ref="rootRef" class="help-popover-anchor">
    <button
      type="button"
      class="help-trigger"
      :aria-label="`查看${props.label}说明`"
      :aria-expanded="props.open"
      :aria-controls="`help-popover-${props.fieldId}`"
      @click.stop="handleToggle"
    >
      ?
    </button>
    <div
      v-if="props.open"
      :id="`help-popover-${props.fieldId}`"
      role="dialog"
      :aria-label="`${props.label}参数说明`"
      class="help-popover"
      @click.stop
    >
      <div class="help-popover-title">{{ props.label }}</div>
      <p class="help-popover-row">
        <strong>作用：</strong>{{ props.description }}
      </p>
      <p class="help-popover-row">
        <strong>建议取值：</strong>{{ props.recommendedRange }}
      </p>
      <div class="help-popover-meta">
        <span>允许范围：{{ props.allowedRangeText }}</span>
        <span>默认值：{{ props.defaultValueText }}</span>
      </div>
    </div>
  </span>
</template>

<style scoped>
.help-popover-anchor {
  position: relative;
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  margin-left: var(--space-6);
}

.help-trigger {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  padding: 0;
  border-radius: var(--radius-999);
  border: 1px solid var(--line-hover);
  background: var(--surface-subtle);
  color: var(--text-slate);
  font-size: var(--font-size-12);
  font-weight: 700;
  line-height: var(--leading-1);
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease, color 0.15s ease;
}

.help-trigger:hover,
.help-trigger[aria-expanded='true'] {
  background: var(--text-strong);
  border-color: var(--text-strong);
  color: var(--on-accent);
}

.help-popover {
  position: absolute;
  top: 0;
  left: calc(100% + 12px);
  z-index: 40;
  box-sizing: border-box;
  width: var(--help-popover-width, 300px);
  padding: var(--space-12) var(--space-14);
  border-radius: var(--radius-lg);
  border: 1px solid var(--help-border);
  background: var(--surface);
  box-shadow: var(--shadow-help);
  color: var(--text);
  font-size: var(--font-size-12);
  line-height: var(--leading-1-55);
  text-align: left;
}

.help-popover-title {
  margin-bottom: var(--space-6);
  font-size: var(--font-size-13);
  font-weight: 700;
  color: var(--text-strong);
}

.help-popover-row {
  margin: 0 0 var(--space-6);
}

.help-popover-meta {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-8) var(--space-14);
  margin-top: var(--space-8);
  padding-top: var(--space-8);
  border-top: 1px solid var(--help-divider);
  color: var(--text-slate);
  font-size: var(--font-size-11);
}
</style>
