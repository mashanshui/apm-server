<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useFloatingTooltip } from '../composables/useFloatingTooltip'

defineOptions({ inheritAttrs: false })

interface Props {
  /** 需要单行展示的完整值。 */
  value?: string | null
  /** 缺失值时展示的占位符。 */
  placeholder?: string
  /** 触发元素的标签类型。 */
  as?: 'code' | 'span' | 'button'
  /** 是否使用等宽字体展示，默认在 code 标签下启用。 */
  mono?: boolean
  /** 是否在未发生截断溢出时也弹出气泡。 */
  alwaysTooltip?: boolean
  /** 自定义气泡文本，默认展示完整原值。 */
  tooltipText?: string
  /** 非按钮标签在有值时是否允许键盘聚焦查看完整内容。 */
  focusable?: boolean
  /** 气泡正文是否使用等宽字体，默认启用。 */
  tooltipMono?: boolean
}

/** 组件属性定义。 */
const props = withDefaults(defineProps<Props>(), {
  value: null,
  placeholder: '—',
  as: 'code',
  mono: undefined,
  alwaysTooltip: false,
  tooltipText: undefined,
  focusable: true,
  tooltipMono: true,
})

/** 共享顶层悬浮气泡控制器。 */
const {
  tooltipId,
  triggerRef,
  tooltipRef,
  visible,
  placement,
  tooltipStyle,
  open,
  close,
} = useFloatingTooltip('truncated-id-tooltip')
/** 按钮内嵌等宽文本元素引用，用于准确判断溢出宽度。 */
const textRef = ref<HTMLElement | null>(null)

/** 判断是否存在非空白的有效值。 */
const hasValue = computed(() => typeof props.value === 'string' && props.value.trim().length > 0)
/** 页面内单行展示的文本内容。 */
const displayText = computed(() => (hasValue.value ? props.value! : props.placeholder))
/** 悬浮气泡中展示的完整文本。 */
const resolvedTooltipText = computed(() => {
  if (typeof props.tooltipText === 'string' && props.tooltipText.trim().length > 0) {
    return props.tooltipText
  }
  return hasValue.value ? props.value! : ''
})
/** 是否启用等宽字体样式。 */
const useMono = computed(() => (props.mono !== undefined ? props.mono : props.as === 'code'))
/** 非按钮触发元素是否可被键盘聚焦。 */
const tabIndex = computed(() => {
  if (props.as === 'button') return undefined
  if (!props.focusable) return undefined
  return resolvedTooltipText.value ? 0 : undefined
})

/**
 * 判断目标元素是否因单行省略而发生水平内容溢出。
 *
 * @param element 待检测的触发元素
 * @returns 当内容实际宽度大于可见宽度时返回 true
 */
function isOverflowing(element: HTMLElement | null): boolean {
  if (textRef.value && textRef.value.scrollWidth > textRef.value.clientWidth) {
    return true
  }
  if (!element) return false
  return element.scrollWidth > element.clientWidth
}

/**
 * 在悬停或键盘聚焦时尝试打开悬浮气泡（默认仅截断溢出时弹出）。
 */
async function openTooltip(): Promise<void> {
  if (!resolvedTooltipText.value) {
    close()
    return
  }
  if (!props.alwaysTooltip && !isOverflowing(triggerRef.value)) {
    close()
    return
  }
  await open(resolvedTooltipText.value)
}

watch(() => [props.value, props.tooltipText, props.alwaysTooltip], close, { flush: 'sync' })

defineExpose({
  /** 暴露关闭方法，供外部容器在特殊交互时主动收起气泡。 */
  closeTooltip: close,
  /** 暴露溢出判断，便于外部或测试核验。 */
  isOverflowing,
})
</script>

<template>
  <component
    :is="as"
    ref="triggerRef"
    v-bind="$attrs"
    :type="as === 'button' ? 'button' : undefined"
    class="truncated-id"
    :class="{
      'truncated-id-mono': useMono,
      'truncated-id-button': as === 'button',
      'truncated-id-empty': !hasValue,
    }"
    :tabindex="tabIndex"
    :aria-describedby="visible ? tooltipId : undefined"
    @mouseenter="openTooltip"
    @mouseleave="close"
    @focusin="openTooltip"
    @focusout="close"
    @keydown.esc="close"
  ><code v-if="as === 'button' && useMono" ref="textRef" class="truncated-id-code">{{ displayText }}</code><template v-else>{{ displayText }}</template></component>
  <Teleport to="body">
    <div
      v-if="visible && resolvedTooltipText"
      :id="tooltipId"
      ref="tooltipRef"
      role="tooltip"
      class="truncated-id-tooltip"
      :class="[
        placement === 'bottom' ? 'truncated-id-tooltip-bottom' : 'truncated-id-tooltip-top',
        { 'truncated-id-tooltip-mono': tooltipMono },
      ]"
      :data-placement="placement"
      :style="tooltipStyle"
    >
      {{ resolvedTooltipText }}
    </div>
  </Teleport>
</template>
