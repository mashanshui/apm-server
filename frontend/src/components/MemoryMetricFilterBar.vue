<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import { useLocalRange } from '../utils/localRange'
import { cleanDimension } from '../utils/memoryDimensions'
import { reactive, watch } from 'vue'
import type { MemoryMetricFilterForm } from '../types/memory'
import { toDateTimeLocal } from '../utils/format'
import { normalizeMemoryMetricFilters } from '../utils/memoryQuery'
import AdvancedFilters from './AdvancedFilters.vue'
import AppSelect from './AppSelect.vue'
import TimeRangeBar from './TimeRangeBar.vue'

/** 前后台筛选选项。 */
const foregroundOptions = [
  { value: '', label: '全部' },
  { value: 'true', label: '前台' },
  { value: 'false', label: '后台' },
]
/** 趋势粒度下拉选项。 */
const intervalOptions = [
  { value: 'hour', label: '按小时（UTC）' },
  { value: 'day', label: '按天（UTC）' },
]

/** 本页沿用原查询跨度及输入精度。 */
const { readRange, rangeError } = useLocalRange()

/** 当前路由提交的筛选条件。 */
const props = defineProps<{ modelValue: MemoryMetricFilterForm; loading?: boolean }>()
/** 向页面提交已校验的草稿。 */
const emit = defineEmits<{ submit: [filters: MemoryMetricFilterForm] }>()
/** 仅编辑本地副本。 */
const draft = reactive({ ...props.modelValue, from: '', to: '' })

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
  emit('submit', normalizeMemoryMetricFilters({
    ...draft,
    from: payload.from,
    to: payload.to,
    appVersion: cleanDimension(draft.appVersion),
    osVersion: draft.osVersion.trim(),
    deviceModel: cleanDimension(draft.deviceModel),
    processName: cleanDimension(draft.processName),
    scene: draft.scene.trim(),
  }))
}

/** 校验本地时间后再提交领域筛选。 */
function submit(event: Event) {
  /** 绝对时间范围。 */
  const range = readRange(draft, props.modelValue, event.currentTarget as HTMLFormElement)
  if (!range || props.loading) return
  emit('submit', normalizeMemoryMetricFilters({
    ...draft,
    ...range,
    appVersion: cleanDimension(draft.appVersion), osVersion: draft.osVersion.trim(), deviceModel: cleanDimension(draft.deviceModel),
    processName: cleanDimension(draft.processName), scene: draft.scene.trim(),
  }))
}
</script>

<template>
  <form class="panel filter-panel" aria-label="内存指标筛选" @submit.prevent="submit">
    <div class="filter-grid">
      <div class="field"><label for="memory-from">开始时间（本地）</label><input id="memory-from" v-model="draft.from" type="datetime-local" required /></div>
      <div class="field"><label for="memory-to">结束时间（本地，不含）</label><input id="memory-to" v-model="draft.to" type="datetime-local" required /></div>
      <div class="field"><label for="memory-version">应用版本</label><input id="memory-version" v-model="draft.appVersion" /></div>
      <div class="field"><label for="memory-device">设备型号</label><input id="memory-device" v-model="draft.deviceModel" /></div>
    </div>
    <AdvancedFilters :applied="{ 系统: modelValue.osVersion, 进程: modelValue.processName, 场景: modelValue.scene, 前后台: modelValue.foreground, 粒度: modelValue.interval === 'day' }">
      <div class="field"><label for="memory-os">Android 版本</label><input id="memory-os" v-model="draft.osVersion" /></div>
      <div class="field"><label for="memory-process">进程名</label><input id="memory-process" v-model="draft.processName" placeholder="例如 com.example.app" /></div>
      <div class="field"><label for="memory-scene">峰值时 Activity</label><input id="memory-scene" v-model="draft.scene" placeholder="例如 com.example.HomeActivity" /></div>
      <div class="field"><label for="memory-foreground">峰值时前后台</label><AppSelect id="memory-foreground" v-model="draft.foreground" :options="foregroundOptions" aria-label="峰值时前后台" size="sm" /></div>
      <div class="field"><label for="memory-interval">趋势粒度</label><AppSelect id="memory-interval" v-model="draft.interval" :options="intervalOptions" aria-label="趋势粒度" size="sm" /></div>
    </AdvancedFilters>

    <div class="filter-actions"><TimeRangeBar :from="modelValue.from" :to="modelValue.to" :disabled="loading" @select="selectQuickRange" /><AppButton variant="primary" type="submit" :disabled="loading">{{ loading ? '查询中…' : '应用筛选' }}</AppButton></div>
    <p v-if="rangeError" role="alert">{{ rangeError }}</p>
  </form>
</template>
