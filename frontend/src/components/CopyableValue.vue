<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import TruncatedId from './TruncatedId.vue'
import { useFloatingTooltip } from '../composables/useFloatingTooltip'

/** 复制成功后绿色对勾自动复位的延迟时间（毫秒）。 */
const COPY_RESET_DELAY_MS = 2000

interface Props {
  /** 被复制字段或动作的语义标签（用于无障碍描述、提示气泡与状态反馈）。 */
  label: string
  /** 仅接收调用方已授权的完整原值。 */
  value?: string | null
  /** 仅绘制复制按钮，不渲染左侧单行省略文本。 */
  buttonOnly?: boolean
  /** 显示图标 + 文案样式（用于独立操作或区分多个复制目标）。 */
  showLabel?: boolean
  /** 自定义图标 + 文案模式下的默认按钮文案。 */
  buttonText?: string
  /** 按钮外观变体：默认行内纯图标；showLabel 为 true 时默认 button。 */
  variant?: 'icon' | 'button' | 'primary' | 'link'
  /** 剪贴板失败时是否展示可手动选择的纯文本降级区域。 */
  showFallback?: boolean
  /** 缺失值在非 buttonOnly 模式下展示的占位符。 */
  placeholder?: string
  /** 是否在值区域使用等宽字体。 */
  mono?: boolean
}

/** 组件属性。 */
const props = withDefaults(defineProps<Props>(), {
  value: null,
  buttonOnly: false,
  showLabel: false,
  buttonText: undefined,
  variant: undefined,
  showFallback: true,
  placeholder: '—',
  mono: true,
})

/** 组件事件：向上通知复制成功或失败，便于业务层衔接额外降级逻辑。 */
const emit = defineEmits<{
  copied: [value: string]
  failed: [value: string]
}>()

/** 规范化后的语义标签，去除多余前后空白。 */
const normalizedLabel = computed(() => props.label.trim())
/** 空白值不可复制，其他值保留原样不裁剪。 */
const available = computed(() => typeof props.value === 'string' && props.value.trim().length > 0)
/** 当前操作的结果状态。 */
const result = ref<'ok' | 'failed'>()
/** 防止旧剪贴板操作或旧复位定时器覆盖后续操作与字段。 */
let generation = 0
/** 复制成功后的定时复位句柄。 */
let resetTimer: number | undefined

/** 行内图标按钮的悬浮提示气泡控制句柄。 */
const {
  tooltipId,
  triggerRef: buttonRef,
  tooltipRef,
  visible: tooltipVisible,
  placement,
  tooltipStyle,
  open: openTooltip,
  close: closeTooltip,
  updatePosition: updateTooltipPosition,
} = useFloatingTooltip('copy-action-tooltip')

/** 按钮实际使用的视觉变体。 */
const resolvedVariant = computed<'icon' | 'button' | 'primary' | 'link'>(() => {
  if (props.variant) return props.variant
  return props.showLabel ? 'button' : 'icon'
})

/** 是否为行内纯图标按钮。 */
const isIconOnly = computed(() => !props.showLabel && resolvedVariant.value === 'icon')

/** 按钮展示的文字标签（仅图标 + 文案模式可见）。 */
const visibleButtonText = computed(() => {
  if (props.buttonText) return props.buttonText
  return `复制${normalizedLabel.value}`
})

/** 图标按钮悬浮深色气泡中的提示文案。 */
const iconTooltipText = computed(() => {
  if (!available.value) return ''
  return result.value === 'ok' ? `已复制${normalizedLabel.value}` : `复制${normalizedLabel.value}`
})

/** 按钮无障碍标签。 */
const ariaLabel = computed(() => {
  if (props.buttonText) return props.buttonText
  return `复制${normalizedLabel.value}`
})

/** 根据变体组合按钮 CSS 类名。 */
const buttonClass = computed(() => {
  const classes: string[] = []
  if (isIconOnly.value) {
    classes.push('copy-icon-button')
  } else if (resolvedVariant.value === 'primary') {
    classes.push('button', 'button-primary', 'copy-label-button')
  } else if (resolvedVariant.value === 'link') {
    classes.push('link-button', 'copy-label-button', 'copy-label-link')
  } else {
    classes.push('button', 'copy-label-button')
  }
  if (result.value === 'ok') {
    classes.push('is-copied')
  }
  return classes
})

/**
 * 清理自动复位定时器。
 */
function clearResetTimer(): void {
  if (resetTimer !== undefined) {
    window.clearTimeout(resetTimer)
    resetTimer = undefined
  }
}

/**
 * 使尚未完成的复制操作、成功复位定时器与悬浮气泡立即失效。
 */
function reset(): void {
  generation++
  clearResetTimer()
  result.value = undefined
  closeTooltip()
}

watch(() => [props.value, props.label, props.buttonText], reset, { flush: 'sync' })
onBeforeUnmount(reset)

/**
 * 鼠标悬停或键盘聚焦行内纯图标按钮时打开深色提示气泡。
 */
async function handleButtonEnter(): Promise<void> {
  if (!isIconOnly.value || !available.value) return
  await openTooltip(iconTooltipText.value)
}

/**
 * 原样写入剪贴板；成功后切换对勾并定时复位，失败时展示纯文本降级区域。
 * 日志中绝不输出任何字段内容。
 */
async function copy(): Promise<void> {
  if (!available.value || !props.value) return
  const targetValue = props.value
  generation++
  clearResetTimer()
  result.value = undefined
  /** 当前请求序号，用于过滤过期回调。 */
  const id = generation
  try {
    if (!navigator.clipboard?.writeText) {
      throw new Error('clipboard unavailable')
    }
    await navigator.clipboard.writeText(targetValue)
    if (id !== generation) return
    result.value = 'ok'
    emit('copied', targetValue)
    console.debug('[分析页面] 已复制字段')
    if (tooltipVisible.value && isIconOnly.value) {
      updateTooltipPosition(iconTooltipText.value)
    }
    resetTimer = window.setTimeout(() => {
      if (id !== generation) return
      result.value = undefined
      resetTimer = undefined
      if (tooltipVisible.value && isIconOnly.value) {
        updateTooltipPosition(iconTooltipText.value)
      }
    }, COPY_RESET_DELAY_MS)
  } catch {
    if (id !== generation) return
    result.value = 'failed'
    closeTooltip()
    emit('failed', targetValue)
    console.warn('[分析页面] 剪贴板不可用')
  }
}
</script>

<template>
  <span
    class="copy-value"
    :class="{
      'copy-value-inline': !buttonOnly,
      'copy-value-has-error': result === 'failed',
    }"
    @click.stop
    @keydown.stop
  >
    <TruncatedId
      v-if="!buttonOnly"
      :value="props.value"
      :placeholder="props.placeholder"
      :mono="props.mono"
      class="copy-value-text"
    />
    <button
      ref="buttonRef"
      type="button"
      :class="buttonClass"
      :disabled="!available"
      :aria-label="ariaLabel"
      :aria-describedby="tooltipVisible && isIconOnly ? tooltipId : undefined"
      @click.prevent="copy"
      @mouseenter="handleButtonEnter"
      @mouseleave="closeTooltip"
      @focusin="handleButtonEnter"
      @focusout="closeTooltip"
      @keydown.esc="closeTooltip"
    >
      <svg
        v-if="result === 'ok'"
        class="copy-icon-svg copy-icon-check"
        viewBox="0 0 16 16"
        width="14"
        height="14"
        fill="none"
        aria-hidden="true"
      >
        <path
          d="M3.2 8.4L6.4 11.6L12.8 4.8"
          stroke="currentColor"
          stroke-width="1.8"
          stroke-linecap="round"
          stroke-linejoin="round"
        />
      </svg>
      <svg
        v-else
        class="copy-icon-svg"
        viewBox="0 0 16 16"
        width="14"
        height="14"
        fill="none"
        aria-hidden="true"
      >
        <rect
          x="5.5"
          y="5.5"
          width="8"
          height="8.5"
          rx="1.5"
          stroke="currentColor"
          stroke-width="1.35"
        />
        <path
          d="M10.5 5.5V3.5C10.5 2.67 9.83 2 9 2H3.5C2.67 2 2 2.67 2 3.5V9.5C2 10.33 2.67 11 3.5 11H5.5"
          stroke="currentColor"
          stroke-width="1.35"
          stroke-linecap="round"
        />
      </svg>
      <span v-if="!isIconOnly" class="copy-button-text">{{ result === 'ok' ? '已复制' : visibleButtonText }}</span>
    </button>
    <span v-if="result === 'ok'" class="sr-only" role="status">已复制{{ normalizedLabel }}</span>
    <span v-if="result === 'failed'" class="copy-error-alert" role="alert">复制{{ normalizedLabel }}失败，请手动复制</span>
    <code v-if="result === 'failed' && showFallback" class="full-value fallback" tabindex="0">{{ value }}</code>
    <Teleport to="body">
      <div
        v-if="tooltipVisible && isIconOnly && iconTooltipText"
        :id="tooltipId"
        ref="tooltipRef"
        role="tooltip"
        class="truncated-id-tooltip"
        :class="placement === 'bottom' ? 'truncated-id-tooltip-bottom' : 'truncated-id-tooltip-top'"
        :data-placement="placement"
        :style="tooltipStyle"
      >
        {{ iconTooltipText }}
      </div>
    </Teleport>
  </span>
</template>
