<script setup lang="ts">
import { inject, ref } from 'vue'
import { routerKey } from 'vue-router'
import CopyableValue from './CopyableValue.vue'
import TruncatedId from './TruncatedId.vue'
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

/** 当前事件身份。 */
const props = defineProps<Props>()
/** 最近一次跳转失败时展示的用户反馈。 */
const traceError = ref<string | null>(null)

/**
 * 点击字段本身定位对应的用户分析时间线。
 *
 * @param field 身份字段类型
 * @param value 完整身份原值
 */
async function trace(field: IdentityTarget['field'], value: string | null): Promise<void> {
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

/**
 * 判断身份值是否可以复制，同时保留原始字符串的大小写和内容。
 *
 * @param value 原始身份字段值
 * @returns 当值为非空字符串时返回 true
 */
function hasValue(value: string | null): value is string {
  return value !== null && value.trim().length > 0
}
</script>

<template>
  <dl class="meta-grid identity-fields">
    <div class="meta-item">
      <dt>设备 ID</dt>
      <dd class="identity-value">
        <TruncatedId
          v-if="appId && occurredAt && hasValue(props.anonymousDeviceId)"
          as="button"
          :mono="true"
          class="identity-link"
          :value="props.anonymousDeviceId"
          @click="trace('deviceId', props.anonymousDeviceId)"
        />
        <TruncatedId v-else :value="props.anonymousDeviceId" />
        <CopyableValue button-only label="设备 ID" :value="props.anonymousDeviceId" />
      </dd>
    </div>
    <div class="meta-item">
      <dt>启动 ID</dt>
      <dd class="identity-value">
        <TruncatedId
          v-if="appId && occurredAt && hasValue(props.sessionId)"
          as="button"
          :mono="true"
          class="identity-link"
          :value="props.sessionId"
          @click="trace('sessionId', props.sessionId)"
        />
        <TruncatedId v-else :value="props.sessionId" />
        <CopyableValue button-only label="启动 ID" :value="props.sessionId" />
      </dd>
    </div>
    <div class="meta-item">
      <dt>进程 ID</dt>
      <dd class="identity-value">
        <TruncatedId
          v-if="appId && occurredAt && hasValue(props.processId)"
          as="button"
          :mono="true"
          class="identity-link"
          :value="props.processId"
          @click="trace('processId', props.processId)"
        />
        <TruncatedId v-else :value="props.processId" />
        <CopyableValue button-only label="进程 ID" :value="props.processId" />
      </dd>
    </div>
  </dl>
  <p v-if="traceError" class="identity-feedback identity-feedback-error" role="alert">{{ traceError }}</p>
</template>

<style scoped>
.identity-link {
  color: var(--identity-link);
  cursor: pointer;
}
.identity-link:hover {
  text-decoration: underline;
}
</style>
