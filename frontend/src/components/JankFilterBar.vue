<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import { useLocalRange } from '../utils/localRange'
import { reactive, watch } from 'vue'
import type { JankFilterForm } from '../types/jank'
import { toDateTimeLocal } from '../utils/format'
import AdvancedFilters from './AdvancedFilters.vue'
import AppSelect from './AppSelect.vue'
import TimeRangeBar from './TimeRangeBar.vue'

/** 趋势粒度下拉选项。 */
const intervalOptions = [
  { value: 'hour', label: '按小时' },
  { value: 'day', label: '按天' },
]

/** 卡顿问题快捷时间预设列表。 */
const jankPresets = [
  { key: '1h', label: '近 1 小时', hours: 1 },
  { key: '6h', label: '近 6 小时', hours: 6 },
  { key: '24h', label: '近 24 小时', hours: 24 },
  { key: '7d', label: '近 7 天', hours: 24 * 7 },
  { key: '30d', label: '近 30 天', hours: 24 * 30 },
]

/** 本页沿用原查询跨度及输入精度。 */
const { readRange, rangeError } = useLocalRange()

/** 当前路由提交的筛选条件。 */
const props = withDefaults(
  defineProps<{
    modelValue: JankFilterForm
    overview?: boolean
    loading?: boolean
    showFingerprint?: boolean
  }>(),
  {
    loading: false,
    showFingerprint: true,
  },
)

/** 向页面提交已校验的草稿。 */
const emit = defineEmits<{ submit: [filters: JankFilterForm] }>()
/** 仅编辑本地副本。 */
const draft = reactive({ ...props.modelValue, from: '', to: '' })

/** 路由更新后重置校验与输入。 */
function sync(next: JankFilterForm): void {
  rangeError.value = ''
  Object.assign(draft, next, {
    from: toDateTimeLocal(next.from),
    to: toDateTimeLocal(next.to),
  })
}

watch(() => props.modelValue, sync, { deep: true, immediate: true })

/** 点击统一快捷时间条时固定同一时刻并立即提交。 */
function selectQuickRange(payload: { from: string; to: string }) {
  if (props.loading) return
  emit('submit', {
    ...props.modelValue,
    from: payload.from,
    to: payload.to,
  })
}
/** 未编辑时间时保留 URL 的秒及毫秒。 */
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
    scene: draft.scene.trim(),
    algorithmVersion: draft.algorithmVersion.trim(),
    interval: draft.interval,
  })
}
</script>

<template>
  <form class="panel filter-panel" aria-label="卡顿问题筛选" @submit.prevent="submit">
    <div class="filter-grid">
      <div class="field">
        <label for="jank-from">开始时间（本地）</label
        ><input id="jank-from" v-model="draft.from" type="datetime-local" required />
      </div>
      <div class="field">
        <label for="jank-to">结束时间（本地，不含）</label
        ><input id="jank-to" v-model="draft.to" type="datetime-local" required />
      </div>
      <div class="field">
        <label for="jank-version">应用版本</label
        ><input id="jank-version" v-model="draft.appVersion" placeholder="例如 3.2.0" />
      </div>
      <div class="field">
        <label for="jank-device">设备型号</label
        ><input id="jank-device" v-model="draft.deviceModel" placeholder="例如 Pixel-8" />
      </div>
      <div class="field">
        <label for="jank-scene">场景</label><input id="jank-scene" v-model="draft.scene" placeholder="例如 feed" />
      </div>
      <div v-if="overview" class="field">
        <label for="jank-interval">趋势粒度</label>
        <AppSelect id="jank-interval" v-model="draft.interval" :options="intervalOptions" aria-label="趋势粒度" size="sm" />
      </div>
    </div>
    <AdvancedFilters :applied="{ 渠道: modelValue.channel, 环境: modelValue.environment, 系统: modelValue.osVersion, 算法: modelValue.algorithmVersion, 指纹: showFingerprint && modelValue.fingerprint }">
      <div class="field">
          <label for="jank-channel">渠道</label
          ><input id="jank-channel" v-model="draft.channel" placeholder="例如 official" />
        </div>
        <div class="field">
          <label for="jank-environment">环境</label
          ><input id="jank-environment" v-model="draft.environment" placeholder="例如 production" />
        </div>
        <div class="field">
          <label for="jank-os">Android 版本</label
          ><input id="jank-os" v-model="draft.osVersion" placeholder="例如 16" />
        </div>
        <div class="field">
          <label for="jank-algorithm">算法版本</label
          ><input id="jank-algorithm" v-model="draft.algorithmVersion" placeholder="例如 jank-v1" />
        </div>
        <div v-if="showFingerprint" class="field">
          <label for="jank-fingerprint">问题指纹</label
          ><input id="jank-fingerprint" v-model="draft.fingerprint" placeholder="可选" />
        </div>
    </AdvancedFilters>

    <div class="filter-actions">
      <TimeRangeBar
        :from="modelValue.from"
        :to="modelValue.to"
        :presets="jankPresets"
        :disabled="loading"
        aria-label="卡顿快捷时间范围"
        @select="selectQuickRange"
      />
      <AppButton variant="primary" type="submit" :disabled="loading">
        {{ loading ? '查询中…' : '应用筛选' }}
      </AppButton>
    </div>
    <p v-if="rangeError" role="alert">{{ rangeError }}</p>
  </form>
</template>
