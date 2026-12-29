<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import { useLocalRange } from '../utils/localRange'
import { cleanDimension } from '../utils/memoryDimensions'
import { reactive, watch } from 'vue'
import type { MemoryLeakFilterForm } from '../types/memoryLeak'
import { toDateTimeLocal } from '../utils/format'
import { normalizeMemoryLeakFilters } from '../utils/memoryLeakQuery'
import AdvancedFilters from './AdvancedFilters.vue'
import TimeRangeBar from './TimeRangeBar.vue'

/** 本页沿用原查询跨度及输入精度。 */
const { readRange, rangeError } = useLocalRange()

/** 详情页可隐藏固定的路径签名筛选。 */
/** 当前路由提交的筛选条件。 */
const props = withDefaults(defineProps<{ modelValue: MemoryLeakFilterForm; loading?: boolean; showSignature?: boolean; description?: string }>(), {
  showSignature: true,
  description: '展示 SDK 报告的疑似问题，趋势按 UTC 分桶',
})
/** 向页面提交已校验的草稿。 */
const emit = defineEmits<{ submit: [filters: MemoryLeakFilterForm] }>()
/** 仅编辑本地副本。 */
const draft = reactive({ ...props.modelValue, from: '', to: '' })

watch(() => props.modelValue, (next) => {
  rangeError.value = ''
  Object.assign(draft, next, { from: toDateTimeLocal(next.from), to: toDateTimeLocal(next.to) })
}, { deep: true, immediate: true })

/** 点击快捷时间预设后同步草稿并立即提交筛选，页码重置为第 1 页。 */
function selectQuickRange(payload: { key: string; from: string; to: string }) {
  if (props.loading) return
  rangeError.value = ''
  draft.from = toDateTimeLocal(payload.from)
  draft.to = toDateTimeLocal(payload.to)
  console.info('[内存泄漏筛选] 切换快捷时间范围', { key: payload.key, from: payload.from, to: payload.to })
  emit('submit', normalizeMemoryLeakFilters({
    ...draft,
    from: payload.from,
    to: payload.to,
    appVersion: cleanDimension(draft.appVersion), deviceModel: cleanDimension(draft.deviceModel), processName: cleanDimension(draft.processName),
    scene: draft.scene.trim(), manufacturer: draft.manufacturer.trim(), sdkInt: draft.sdkInt.trim(),
    dumpReason: draft.dumpReason.trim(), anonymousDeviceId: draft.anonymousDeviceId.trim(),
    signature: draft.signature.trim(), keyword: draft.keyword.trim(), page: 1,
  }))
}

/** 校验本地时间后再提交领域筛选。 */
function submit(event: Event) {
  /** 绝对时间范围。 */
  const range = readRange(draft, props.modelValue, event.currentTarget as HTMLFormElement)
  if (!range || props.loading) return
  emit('submit', normalizeMemoryLeakFilters({
    ...draft,
    ...range,
    appVersion: cleanDimension(draft.appVersion), deviceModel: cleanDimension(draft.deviceModel), processName: cleanDimension(draft.processName),
    scene: draft.scene.trim(), manufacturer: draft.manufacturer.trim(), sdkInt: draft.sdkInt.trim(),
    dumpReason: draft.dumpReason.trim(), anonymousDeviceId: draft.anonymousDeviceId.trim(),
    signature: draft.signature.trim(), keyword: draft.keyword.trim(), page: 1,
  }))
}
</script>

<template>
  <form class="panel filter-panel memory-leak-filter" aria-label="内存泄漏报告筛选" @submit.prevent="submit">
    <div class="filter-grid">
      <div class="field"><label for="memory-leak-from">开始时间（本地）</label><input id="memory-leak-from" v-model="draft.from" type="datetime-local" required /></div>
      <div class="field"><label for="memory-leak-to">结束时间（本地，不含）</label><input id="memory-leak-to" v-model="draft.to" type="datetime-local" required /></div>
      <div class="field"><label for="memory-leak-version">应用版本</label><input id="memory-leak-version" v-model="draft.appVersion" placeholder="例如 3.2.0" /></div>
      <div class="field"><label for="memory-leak-keyword">关键词</label><input id="memory-leak-keyword" v-model="draft.keyword" placeholder="类名、引用或原因" /></div>
    </div>
    <AdvancedFilters :applied="{ 机型: modelValue.deviceModel, 进程: modelValue.processName, 场景: modelValue.scene, 厂商: modelValue.manufacturer, SDK: modelValue.sdkInt, 原因: modelValue.dumpReason, 设备: modelValue.anonymousDeviceId, 签名: showSignature && modelValue.signature }">
      <div class="field"><label for="memory-leak-device">设备型号</label><input id="memory-leak-device" v-model="draft.deviceModel" /></div>
      <div class="field"><label for="memory-leak-process">进程名</label><input id="memory-leak-process" v-model="draft.processName" /></div>
      <div class="field"><label for="memory-leak-scene">场景</label><input id="memory-leak-scene" v-model="draft.scene" /></div>
      <div class="field"><label for="memory-leak-manufacturer">厂商</label><input id="memory-leak-manufacturer" v-model="draft.manufacturer" /></div>
      <div class="field"><label for="memory-leak-sdk">SDK 整数版本</label><input id="memory-leak-sdk" v-model="draft.sdkInt" inputmode="numeric" pattern="[0-9]+" /></div>
      <div class="field"><label for="memory-leak-reason">触发原因</label><input id="memory-leak-reason" v-model="draft.dumpReason" /></div>
      <div class="field"><label for="memory-leak-device-id">设备 ID</label><input id="memory-leak-device-id" v-model="draft.anonymousDeviceId" placeholder="64 位十六进制摘要" pattern="[0-9a-fA-F]{64}" /></div>
        <div v-if="showSignature" class="field"><label for="memory-leak-signature">Signature</label><input id="memory-leak-signature" v-model="draft.signature" /></div>
    </AdvancedFilters>

    <div class="filter-actions">
      <TimeRangeBar :from="modelValue.from" :to="modelValue.to" :disabled="loading" @select="selectQuickRange" />
      <AppButton variant="primary" type="submit" :disabled="loading">{{ loading ? '查询中…' : '应用筛选' }}</AppButton>
    </div>
    <p v-if="rangeError" role="alert">{{ rangeError }}</p>
  </form>
</template>
