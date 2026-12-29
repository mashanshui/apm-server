<script setup lang="ts">
/** 默认使用普通按钮，只有提交表单时才显式指定 submit。其余属性和事件由根按钮接收。 */
withDefaults(defineProps<{
  /** 原生表单行为。 */
  type?: 'button' | 'submit' | 'reset'
  /** 保留原生禁用语义与键盘行为。 */
  disabled?: boolean
  /** 不指定时使用次要按钮外观。 */
  variant?: 'primary' | 'quiet' | 'danger'
  /** 同行控件档位，缺省沿用所在区域的最小高度。 */
  size?: 'xs' | 'sm' | 'md' | 'lg'
}>(), { type: 'button' })
</script>

<template>
  <button :type="type" :disabled="disabled" class="button" :class="[variant && `button-${variant}`, size && `button-${size}`]">
    <slot />
  </button>
</template>
