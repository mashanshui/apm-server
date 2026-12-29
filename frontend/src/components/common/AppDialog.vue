<script setup lang="ts">
/** 管理弹窗的页面状态、关闭许可和提交校验继续由调用方维护。 */
defineProps<{
  /** 屏幕阅读器使用的操作名称。 */
  title: string
  /** 表单模式保留原生回车提交。 */
  form?: boolean
  /** 仅允许原本支持遮罩关闭的场景启用。 */
  closeOnBackdrop?: boolean
}>()

/** 关闭意图与提交意图分别通知，避免取消触发表单。 */
const emit = defineEmits<{
  dismiss: []
  submit: []
}>()
</script>

<template>
  <div class="directory-overlay" @click.self="closeOnBackdrop && emit('dismiss')" @keydown.esc="emit('dismiss')">
    <component
      :is="form ? 'form' : 'section'"
      class="panel directory-dialog"
      role="dialog"
      aria-modal="true"
      :aria-label="title"
      :novalidate="form || undefined"
      @submit.prevent="emit('submit')"
    >
      <h2><slot name="title">{{ title }}</slot></h2>
      <slot />
      <div class="directory-buttons"><slot name="actions" /></div>
    </component>
  </div>
</template>

<style>
.directory-buttons { display:flex; align-items:center; justify-content:flex-end; gap:var(--space-12); flex-wrap:wrap }
.directory-overlay { position:fixed; inset:0; z-index:100; display:grid; place-items:center; background:var(--dialog-mask) }
.directory-dialog { padding:var(--space-24); width:min(440px,95vw); display:grid; gap:var(--space-18); max-height:95vh; overflow:auto; overflow-wrap:anywhere }
.directory-dialog h2 { margin:0; font-size:var(--font-size-19) }
.directory-dialog p { margin:0; color:var(--text-secondary); line-height:var(--leading-1-7); font-size:var(--font-size-14) }
.directory-dialog .directory-actions { flex-wrap:nowrap }
.directory-dialog .button { flex-shrink:0 }
.directory-dialog code { user-select:all; overflow-wrap:anywhere; padding:var(--space-12); background:var(--surface-soft) }
.directory-dialog .field-error { color:var(--danger); font-size:var(--font-size-13) }
</style>
