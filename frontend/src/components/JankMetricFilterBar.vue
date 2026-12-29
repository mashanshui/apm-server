<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import { useLocalRange } from '../utils/localRange'
import { computed, reactive, watch } from 'vue'
import type { JankDimension, JankMetricFilterForm } from '../types/jank'
import { toDateTimeLocal } from '../utils/format'
import { normalizeJankMetricFilters } from '../utils/jankQuery'
import AdvancedFilters from './AdvancedFilters.vue'
import AppSelect from './AppSelect.vue'
import TimeRangeBar from './TimeRangeBar.vue'

/** 趋势粒度下拉选项。 */
const intervalOptions = [
  { value: 'hour', label: '按小时' },
  { value: 'day', label: '按天（UTC）' },
]

/** 本页沿用原查询跨度及输入精度。 */
const { readRange, rangeError } = useLocalRange()

/** 当前路由提交的筛选条件。 */
const props = defineProps<{ modelValue: JankMetricFilterForm; loading?: boolean }>()
/** 向页面提交已校验的草稿。 */
const emit = defineEmits<{ submit: [filters: JankMetricFilterForm] }>()
/** 仅编辑本地副本。 */
const draft = reactive({ ...props.modelValue, from: '', to: '' })
/** 指标可选维度。 */
const dimensions: { value: JankDimension; label: string }[] = [
  { value: 'appVersion', label: '应用版本' }, { value: 'channel', label: '渠道' }, { value: 'environment', label: '环境' },
  { value: 'osVersion', label: 'Android 版本' }, { value: 'deviceModel', label: '设备型号' }, { value: 'scene', label: '场景' },
  { value: 'algorithmVersion', label: '算法版本' },
]
/** 按指标白名单排除不适用维度。 */
const availableDimensions = computed(() => dimensions.filter((item) => props.modelValue.metric === 'fps' || item.value !== 'scene'))

watch(() => props.modelValue, (next) => {
  rangeError.value = ''
  Object.assign(draft, next, { from: toDateTimeLocal(next.from), to: toDateTimeLocal(next.to) })
}, { deep: true, immediate: true })

/** 点击快捷时间预设后同步更新草稿并立即提交筛选。 */
function selectQuickRange(payload: { from: string; to: string }) {
  if (props.loading) return
  rangeError.value = ''
  draft.from = toDateTimeLocal(payload.from)
  draft.to = toDateTimeLocal(payload.to)
  emit('submit', normalizeJankMetricFilters({
    from: payload.from,
    to: payload.to,
    metric: draft.metric,
    interval: draft.interval,
    dimension: draft.dimension,
    appVersion: draft.appVersion.trim(),
    channel: draft.channel.trim(),
    environment: draft.environment.trim(),
    osVersion: draft.osVersion.trim(),
    deviceModel: draft.deviceModel.trim(),
    scene: draft.scene.trim(),
    algorithmVersion: draft.algorithmVersion.trim(),
  }))
}

/** 校验本地时间后再提交领域筛选。 */
function submit(event: Event) {
  /** 绝对时间范围。 */
  const range = readRange(draft, props.modelValue, event.currentTarget as HTMLFormElement)
  if (!range || props.loading) return
  emit('submit', normalizeJankMetricFilters({
    ...range, metric: draft.metric,
    interval: draft.interval, dimension: draft.dimension, appVersion: draft.appVersion.trim(), channel: draft.channel.trim(),
    environment: draft.environment.trim(), osVersion: draft.osVersion.trim(), deviceModel: draft.deviceModel.trim(),
    scene: draft.scene.trim(), algorithmVersion: draft.algorithmVersion.trim(),
  }))
}
</script>

<template>
  <form class="panel filter-panel" aria-label="卡顿指标筛选" @submit.prevent="submit">
    <div class="filter-grid">
      <div class="field"><label for="metric-from">开始时间（本地）</label><input id="metric-from" v-model="draft.from" type="datetime-local" required /></div>
      <div class="field"><label for="metric-to">结束时间（本地，不含）</label><input id="metric-to" v-model="draft.to" type="datetime-local" required /></div>
      <div class="field"><label for="metric-version">应用版本</label><input id="metric-version" v-model="draft.appVersion" /></div>
      <div class="field"><label for="metric-device">设备型号</label><input id="metric-device" v-model="draft.deviceModel" /></div>
      <div class="field"><label for="metric-interval">趋势粒度</label><AppSelect id="metric-interval" v-model="draft.interval" :options="intervalOptions" aria-label="趋势粒度" size="sm" :disabled="modelValue.metric === 'suspension_rate'" /></div>
      <div class="field"><label for="metric-dimension">多维分析</label><AppSelect id="metric-dimension" v-model="draft.dimension" :options="availableDimensions" aria-label="多维分析" size="sm" /></div>
    </div>
    <AdvancedFilters :applied="{ 渠道: modelValue.channel, 环境: modelValue.environment, 系统: modelValue.osVersion, 场景: modelValue.scene, 算法: modelValue.algorithmVersion }">
      <div class="field"><label for="metric-channel">渠道</label><input id="metric-channel" v-model="draft.channel" /></div>
      <div class="field"><label for="metric-environment">环境</label><input id="metric-environment" v-model="draft.environment" /></div>
      <div class="field"><label for="metric-os">Android 版本</label><input id="metric-os" v-model="draft.osVersion" /></div>
      <div v-if="modelValue.metric === 'fps'" class="field"><label for="metric-scene">场景</label><input id="metric-scene" v-model="draft.scene" /></div>
      <div class="field"><label for="metric-algorithm">算法版本</label><input id="metric-algorithm" v-model="draft.algorithmVersion" /></div>
    </AdvancedFilters>
    <div class="filter-actions"><TimeRangeBar :from="modelValue.from" :to="modelValue.to" :disabled="loading" @select="selectQuickRange" /><AppButton variant="primary" type="submit" :disabled="loading">{{ loading ? '查询中…' : '应用筛选' }}</AppButton></div>
    <p v-if="rangeError" role="alert">{{ rangeError }}</p>
  </form>
</template>
