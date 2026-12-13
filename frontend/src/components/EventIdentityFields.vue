<script setup lang="ts">
import { inject, ref } from 'vue'
import { routerKey } from 'vue-router'
import { prepareTarget, type IdentityTarget } from '../api/userAnalysis'

interface Props {
  /** 跳转所属应用。 */ appId?: string
  /** 用于定位事件窗口。 */ occurredAt?: string
  /** 设备 ID，统一使用部署级加盐摘要。 */
  anonymousDeviceId: string | null
  /** 客户端启动级会话身份。 */
  sessionId: string | null
  /** 客户端生成的进程实例 UUID。 */
  processId: string | null
}

/** 详情所属路由。 */
const router = inject(routerKey, null)
/** 点击字段本身定位对应时间线。 */
async function trace(field: IdentityTarget['field'], value: string | null) {
  if (!router || !props.appId || !props.occurredAt || !hasValue(value)) return
  prepareTarget({ appId: props.appId, occurredAt: props.occurredAt, field, value })
  try {
    if (await router.push({ name: 'user-analysis', params: { appId: props.appId } })) prepareTarget()
  } catch {
    prepareTarget()
    copyError.value = '打开用户分析失败，请重试'
  }
}

/** 当前事件身份。 */
const props = defineProps<Props>()
/** 当前已经完成复制的身份字段，用于给按钮提供短暂的成功状态。 */
const copiedField = ref<string | null>(null)
/** 最近一次复制失败时展示的用户反馈。 */
const copyError = ref<string | null>(null)

/** 判断身份值是否可以复制，同时保留原始字符串的大小写和内容。 */
function hasValue(value: string | null): value is string {
  return value !== null && value.trim().length > 0
}

/** 将缺失身份转换为统一的详情页占位符。 */
function displayValue(value: string | null): string {
  return hasValue(value) ? value : '—'
}

/** 调用浏览器剪贴板复制完整身份，并反馈成功或权限失败。 */
async function copyValue(label: string, value: string | null) {
  copiedField.value = null
  copyError.value = null
  if (!hasValue(value)) {
    return
  }
  try {
    if (!navigator.clipboard?.writeText) {
      throw new Error('clipboard unavailable')
    }
    await navigator.clipboard.writeText(value)
    copiedField.value = label
  } catch {
    copyError.value = '复制' + label + ' 失败，请检查浏览器剪贴板权限。'
  }
}
</script>

<template>
  <dl class="meta-grid identity-fields">
    <div class="meta-item">
      <dt>设备 ID</dt>
      <dd class="identity-value">
        <button v-if="appId && occurredAt && hasValue(props.anonymousDeviceId)" type="button" class="identity-link"
          @click="trace('deviceId', props.anonymousDeviceId)"><code>{{ props.anonymousDeviceId }}</code></button>
        <code v-else>{{ displayValue(props.anonymousDeviceId) }}</code>
        <button
          class="identity-copy-button"
          type="button"
          :disabled="!hasValue(props.anonymousDeviceId)"
          aria-label="复制设备 ID"
          @click="copyValue('设备 ID', props.anonymousDeviceId)"
        >复制</button>
      </dd>
    </div>
    <div class="meta-item">
      <dt>启动 ID</dt>
      <dd class="identity-value">
        <button v-if="appId && occurredAt && hasValue(props.sessionId)" type="button" class="identity-link"
          @click="trace('sessionId', props.sessionId)"><code>{{ props.sessionId }}</code></button>
        <code v-else>{{ displayValue(props.sessionId) }}</code>
        <button
          class="identity-copy-button"
          type="button"
          :disabled="!hasValue(props.sessionId)"
          aria-label="复制启动 ID"
          @click="copyValue('启动 ID', props.sessionId)"
        >复制</button>
      </dd>
    </div>
    <div class="meta-item">
      <dt>进程 ID</dt>
      <dd class="identity-value">
        <button v-if="appId && occurredAt && hasValue(props.processId)" type="button" class="identity-link"
          @click="trace('processId', props.processId)"><code>{{ props.processId }}</code></button>
        <code v-else>{{ displayValue(props.processId) }}</code>
        <button
          class="identity-copy-button"
          type="button"
          :disabled="!hasValue(props.processId)"
          aria-label="复制进程 ID"
          @click="copyValue('进程 ID', props.processId)"
        >复制</button>
      </dd>
    </div>
  </dl>
  <p v-if="copiedField" class="identity-feedback identity-feedback-success" role="status">已复制{{ copiedField }}。</p>
  <p v-if="copyError" class="identity-feedback identity-feedback-error" role="alert">{{ copyError }}</p>
</template>

<style scoped>
.identity-link { background: none; border: 0; padding: 0; text-align: left; color: #1559bf; cursor: pointer; overflow-wrap: anywhere; min-width: 0; }
.identity-link:hover { text-decoration: underline; }
</style>
