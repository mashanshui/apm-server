<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import { computed, ref, watch } from 'vue'
import type { JankSampleSlice, JankStackFrame } from '../types/jank'
import { formatNanoseconds } from '../utils/jankEvidence'
import AppSelect from './AppSelect.vue'

const props = defineProps<{
  matches?: string[]
  slices: JankSampleSlice[]
  stackDictionary: Record<string, JankStackFrame[]>
  exactMessageDurationNs: number
}>()

/** 可定位的原始索引。 */
const hits = computed(() =>
  props.slices.flatMap((s, i) => (s.covered && s.stackId && props.matches?.includes(s.stackId) ? [i] : [])),
)
/** 匹配时间片下拉选项。 */
const hitOptions = computed(() => hits.value.map((i) => ({ value: i, label: `第 ${i + 1} 点` })))
/** 选中的原始时间片。 */
const selectedIndex = ref<number | null>(hits.value[0] ?? 0)
/** 显示缩放。 */
const zoom = ref(1)
/** 合并只影响显示。 */
const merge = ref(false)
/** 滚动容器。 */
const viewport = ref<HTMLElement>()
/** 拖动起点。 */
let anchor: number | null = null
/** 拖动后避免触发点击。 */
let dragged = false
/** 指针按下位置。 */
let origin = 0
/** 开始拖动。 */
function start(e: PointerEvent) {
  dragged = false
  origin = e.clientX
  anchor = e.clientX + (viewport.value?.scrollLeft ?? 0)
}
/** 结束拖动。 */
function startRelease() {
  anchor = null
}
/** 拖动时忽略松手产生的点击，键盘仍可选中。 */
function choose(event: MouseEvent, index: number) {
  if (!dragged || !event.detail) selectedIndex.value = index
}
/** 水平移动。 */
function move(e: PointerEvent) {
  if (anchor !== null && viewport.value && e.buttons === 1) {
    viewport.value.scrollLeft = anchor - e.clientX
    if (Math.abs(e.clientX - origin) > 4) dragged = true
  }
}
/** 连续同栈才可合并，跳过空洞。 */
const segments = computed(() => {
  // 保存原始首尾索引。
  const result: (JankSampleSlice & { first: number; last: number })[] = []
  props.slices.forEach((s, i) => {
    // 前一显示片段。
    const prev = result.at(-1)
    if (
      merge.value &&
      s.covered &&
      s.stackId &&
      prev?.covered &&
      prev.stackId === s.stackId &&
      prev.endOffsetNs === s.startOffsetNs
    ) {
      prev.last = i
      prev.endOffsetNs = s.endOffsetNs
    } else result.push({ ...s, first: i, last: i })
  })
  return result
})
watch(
  () => props.slices,
  () => {
    selectedIndex.value = null
  },
)
const timelineDuration = computed(() =>
  Math.max(props.exactMessageDurationNs, ...props.slices.map((slice) => slice.endOffsetNs), 1),
)
const selected = computed(() =>
  selectedIndex.value === null ? null : (props.slices[selectedIndex.value] ?? null),
)
/** 缩放和切点后将原始命中位置带入视口。 */
watch(
  [selectedIndex, zoom],
  () => {
    // 当前时间轴视口。
    const box = viewport.value
    if (box && selected.value)
      box.scrollLeft = Math.max(
        0,
        (box.scrollWidth * selected.value.startOffsetNs) / timelineDuration.value - box.clientWidth / 3,
      )
  },
  { flush: 'post' },
)
/** 原始字典帧。 */
const selectedFrames = computed(() => {
  const stackId = selected.value?.stackId
  return stackId ? (props.stackDictionary[stackId] ?? []) : []
})

function styleOf(slice: JankSampleSlice): Record<string, string> {
  return {
    left: `${(Math.max(0, slice.startOffsetNs) / timelineDuration.value) * 100}%`,
    width: `${(Math.max(0, slice.endOffsetNs - slice.startOffsetNs) / timelineDuration.value) * 100}%`,
  }
}
</script>

<template>
  <div v-if="slices.length === 0" class="empty-state"><p>没有可展示的采样时间片</p></div>
  <div v-else class="jank-timeline">
    <div class="timeline-legend">
      <span><i class="legend-covered" />采样覆盖</span><span><i class="legend-gap" />未覆盖空洞</span
      ><span>总轴：{{ formatNanoseconds(timelineDuration) }}</span>
    </div>
    <label>缩放 <input type="range" min="1" max="24" v-model.number="zoom" /></label>
    <label><input type="checkbox" v-model="merge" />合并相邻同栈</label>
    <AppButton :disabled="!selectedIndex" @click="selectedIndex = (selectedIndex ?? 0) - 1">
      前一点
    </AppButton>
    <AppButton
      :disabled="selectedIndex === slices.length - 1"
      @click="selectedIndex = (selectedIndex ?? 0) + 1"
    >
      后一点
    </AppButton>
    <template v-if="matches?.length"
      >匹配 {{ hits.length }} 处
      <span class="timeline-hit-select">
        <AppSelect :model-value="selectedIndex ?? ''" :options="hitOptions" aria-label="匹配时间片" size="md" @update:model-value="selectedIndex = Number($event)" />
      </span>
    </template>
    <div
      ref="viewport"
      @pointerdown="start"
      @pointermove="move"
      @pointerup="startRelease"
      class="timeline-scroll"
      tabindex="0"
      aria-label="可横向滚动的卡顿采样时间片"
    >
      <div class="timeline-track" :style="{ width: zoom * 100 + '%', minWidth: '0' }">
        <button
          v-for="(slice, index) in segments"
          :key="`${slice.startOffsetNs}-${slice.endOffsetNs}-${index}`"
          class="timeline-slice"
          :class="slice.covered ? 'timeline-covered' : 'timeline-gap'"
          :style="styleOf(slice)"
          type="button"
          :aria-label="`${slice.covered ? '采样覆盖' : '未覆盖空洞'}，${formatNanoseconds(slice.startOffsetNs)} 至 ${formatNanoseconds(slice.endOffsetNs)}`"
          @click="choose($event, slice.first)"
          :aria-pressed="selectedIndex !== null && selectedIndex >= slice.first && selectedIndex <= slice.last"
        >
          <span>{{ slice.covered ? slice.stackId || '采样' : '空洞' }}</span>
        </button>
      </div>
    </div>
    <div v-if="selected" class="timeline-detail">
      <h3>{{ selected.covered ? '采样估算时间片' : '未覆盖空洞' }}</h3>
      <p>
        {{ formatNanoseconds(selected.startOffsetNs) }} — {{ formatNanoseconds(selected.endOffsetNs) }}，时长
        {{ formatNanoseconds(selected.endOffsetNs - selected.startOffsetNs) }}
      </p>
      <ol v-if="selected.covered && selectedFrames.length" class="sample-frame-list">
        <li v-for="(frame, index) in selectedFrames" :key="`${frame.className}-${frame.methodName}-${index}`">
          <code>{{ frame.className }}.{{ frame.methodName }}</code>
          <span v-if="frame.fileName || frame.lineNumber !== null"
            >{{ frame.fileName || '未知文件'
            }}<template v-if="frame.lineNumber !== null">:{{ frame.lineNumber }}</template></span
          >
        </li>
      </ol>
      <p v-else-if="selected.covered">堆栈字典中没有该采样的可用帧。</p>
      <p v-else>此区间没有成功采样，不分配给任何方法。</p>
    </div>
  </div>
</template>
<style scoped>
.timeline-hit-select {
  display: inline-flex;
  min-width: 112px;
  vertical-align: middle;
}
.timeline-track .timeline-slice {
  min-width: 0;
  padding: 0;
  overflow: hidden;
}
.timeline-slice[aria-pressed='true'] {
  outline: 2px solid var(--jank-detail);
  outline-offset: -2px;
}
.timeline-scroll {
  cursor: grab;
  user-select: none;
}
</style>
