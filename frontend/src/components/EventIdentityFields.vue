<script setup lang="ts">
import CopyableValue from './CopyableValue.vue'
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
  /** 仅撤销本次预填。 */
  const cancel = prepareTarget({ appId: props.appId, occurredAt: props.occurredAt, field, value })
  try {
    /** 失败或被守卫重定向时撤销一次性身份。 */
    const failure = await router.push({ name: 'user-analysis', params: { appId: props.appId } })
    if (failure || (router.currentRoute && router.currentRoute.value.name !== 'user-analysis')) cancel()
  } catch {
    cancel()
    traceError.value = '打开用户分析失败，请重试'
  }
}

/** 当前事件身份。 */
const props = defineProps<Props>()
/** 最近一次跳转失败时展示的用户反馈。 */
const traceError = ref<string | null>(null)

/** 判断身份值是否可以复制，同时保留原始字符串的大小写和内容。 */
function hasValue(value: string | null): value is string {
  return value !== null && value.trim().length > 0
}

/** 将缺失身份转换为统一的详情页占位符。 */
function displayValue(value: string | null): string {
  return hasValue(value) ? value : '—'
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
        <CopyableValue button-only label="设备 ID" :value="props.anonymousDeviceId" />
      </dd>
    </div>
    <div class="meta-item">
      <dt>启动 ID</dt>
      <dd class="identity-value">
        <button v-if="appId && occurredAt && hasValue(props.sessionId)" type="button" class="identity-link"
          @click="trace('sessionId', props.sessionId)"><code>{{ props.sessionId }}</code></button>
        <code v-else>{{ displayValue(props.sessionId) }}</code>
        <CopyableValue button-only label="启动 ID" :value="props.sessionId" />
      </dd>
    </div>
    <div class="meta-item">
      <dt>进程 ID</dt>
      <dd class="identity-value">
        <button v-if="appId && occurredAt && hasValue(props.processId)" type="button" class="identity-link"
          @click="trace('processId', props.processId)"><code>{{ props.processId }}</code></button>
        <code v-else>{{ displayValue(props.processId) }}</code>
        <CopyableValue button-only label="进程 ID" :value="props.processId" />
      </dd>
    </div>
  </dl>
  <p v-if="traceError" class="identity-feedback identity-feedback-error" role="alert">{{ traceError }}</p>
</template>

<style scoped>
.identity-link { background: none; border: 0; padding: 0; text-align: left; color: #1559bf; cursor: pointer; overflow-wrap: anywhere; min-width: 0; }
.identity-link:hover { text-decoration: underline; }
</style>
