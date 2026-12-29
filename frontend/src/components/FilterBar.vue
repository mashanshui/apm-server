<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import { useLocalRange } from '../utils/localRange'
import { reactive, watch } from 'vue'
import type { CrashFilterForm } from '../types/crash'
import { toDateTimeLocal } from '../utils/format'
import AdvancedFilters from './AdvancedFilters.vue'
import AppSelect from './AppSelect.vue'
import TimeRangeBar from './TimeRangeBar.vue'

/** 趋势粒度选项。 */
const intervalOptions = [
  { value: 'hour', label: '按小时' },
  { value: 'day', label: '按天' },
]

/** 本页沿用原查询跨度及输入精度。 */
const { readRange, rangeError } = useLocalRange()

/** 当前路由提交的筛选条件。 */
const props = defineProps<{
  modelValue: CrashFilterForm
  /** 问题详情由路径限定指纹。 */
  fixedIssue?: boolean
  /** 仅概述需要趋势粒度。 */
  hideInterval?: boolean
  loading?: boolean
}>()

/** 向页面提交已校验的草稿。 */
const emit = defineEmits<{
  submit: [filters: CrashFilterForm]
}>()

/** 仅编辑本地副本。 */
const draft = reactive({
  from: toDateTimeLocal(props.modelValue.from),
  to: toDateTimeLocal(props.modelValue.to),
  appVersion: props.modelValue.appVersion,
  channel: props.modelValue.channel,
  environment: props.modelValue.environment,
  osVersion: props.modelValue.osVersion,
  deviceModel: props.modelValue.deviceModel,
  fingerprint: props.modelValue.fingerprint,
  interval: props.modelValue.interval,
})

watch(() => props.modelValue, (next) => {
  rangeError.value = ''
  draft.from = toDateTimeLocal(next.from)
  draft.to = toDateTimeLocal(next.to)
  draft.appVersion = next.appVersion
  draft.channel = next.channel
  draft.environment = next.environment
  draft.osVersion = next.osVersion
  draft.deviceModel = next.deviceModel
  draft.fingerprint = next.fingerprint
  draft.interval = next.interval
}, { deep: true })

/** 点击快捷时间预设后同步更新草稿并立即提交筛选。 */
function selectQuickRange(payload: { from: string; to: string }) {
  if (props.loading) return
  rangeError.value = ''
  draft.from = toDateTimeLocal(payload.from)
  draft.to = toDateTimeLocal(payload.to)
  emit('submit', {
    from: payload.from,
    to: payload.to,
    appVersion: draft.appVersion.trim(),
    channel: draft.channel.trim(),
    environment: draft.environment.trim(),
    osVersion: draft.osVersion.trim(),
    deviceModel: draft.deviceModel.trim(),
    fingerprint: draft.fingerprint.trim(),
    interval: draft.interval,
  })
}

/** 校验本地时间后再提交领域筛选。 */
function submit(event: Event) {
  /** 绝对时间范围。 */
  const range = readRange(draft, props.modelValue, event.currentTarget as HTMLFormElement)
  if (!range || props.loading) return
  emit('submit', {
    ...range,
    appVersion: draft.appVersion.trim(),
    channel: draft.channel.trim(),
    environment: draft.environment.trim(),
    osVersion: draft.osVersion.trim(),
    deviceModel: draft.deviceModel.trim(),
    fingerprint: draft.fingerprint.trim(),
    interval: draft.interval,
  })
}
</script>

<template>
  <form class="panel filter-panel" @submit.prevent="submit">
    <div class="filter-grid">
      <div class="field">
        <label for="from">开始时间（本地）</label>
        <input id="from" v-model="draft.from" type="datetime-local" required />
      </div>
      <div class="field">
        <label for="to">结束时间（本地，不含）</label>
        <input id="to" v-model="draft.to" type="datetime-local" required />
      </div>
      <div class="field">
        <label for="app-version">应用版本</label>
        <input id="app-version" v-model="draft.appVersion" placeholder="例如 3.2.0" />
      </div>
      <div v-if="!fixedIssue" class="field">
        <label for="fingerprint">问题指纹</label>
        <input id="fingerprint" v-model="draft.fingerprint" placeholder="可选" />
      </div>
      <div v-if="!hideInterval" class="field">
        <label for="interval">趋势粒度</label>
        <AppSelect id="interval" v-model="draft.interval" :options="intervalOptions" aria-label="趋势粒度" size="sm" />
      </div>
    </div>
    <AdvancedFilters :applied="{ 渠道: modelValue.channel, 环境: modelValue.environment, 系统: modelValue.osVersion, 机型: modelValue.deviceModel }">
      <div class="field">
        <label for="channel">渠道</label>
        <input id="channel" v-model="draft.channel" placeholder="例如 official" />
      </div>
      <div class="field">
        <label for="environment">环境</label>
        <input id="environment" v-model="draft.environment" placeholder="例如 production" />
      </div>
      <div class="field">
        <label for="os-version">Android 版本</label>
        <input id="os-version" v-model="draft.osVersion" placeholder="例如 16" />
      </div>
      <div class="field">
        <label for="device-model">设备型号</label>
        <input id="device-model" v-model="draft.deviceModel" placeholder="例如 Pixel-8" />
      </div>
    </AdvancedFilters>
    <div class="filter-actions">
      <TimeRangeBar :from="modelValue.from" :to="modelValue.to" :disabled="loading" @select="selectQuickRange" />
      <AppButton variant="primary" type="submit" :disabled="loading">
        {{ loading ? '查询中…' : '应用筛选' }}
      </AppButton>
    </div>
    <p v-if="rangeError" role="alert">{{ rangeError }}</p>
  </form>
</template>
