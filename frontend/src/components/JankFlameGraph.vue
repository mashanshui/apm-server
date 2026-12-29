<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import { computed, ref } from 'vue'
import CopyableValue from './CopyableValue.vue'
import type { JankCallTreeNode } from '../types/jank'
import {
  buildFlameLayout,
  formatNanoseconds,
  MAX_FLAME_NODES,
  type FlameRect,
} from '../utils/jankEvidence'
import JankCallTree from './JankCallTree.vue'

const props = defineProps<{ nodes: JankCallTreeNode[] }>()
const rowHeight = 28
/** 放大历史保留完整路径。 */
const zoom = ref<FlameRect[][]>([])
/** 当前路径。 */
const focus = computed(() => zoom.value.at(-1) ?? [])
/** 关键词。 */
const search = ref('')
/** 剪贴板反馈。 */
const feedback = ref('')
/** 原始树按缩放根重新布局。 */
const rectangles = computed(() => buildFlameLayout(focus.value.length ? [focus.value.at(-1)!.node] : props.nodes))
/** 路径定位。 */
const emit = defineEmits<{ locate: [ids: string[]] }>()
/** 按层级编号恢复当前完整路径。 */
function path(rect: FlameRect) {
  return [
    ...focus.value.slice(0, -1),
    ...rectangles.value.filter((r) => rect.id === r.id || rect.id.startsWith(r.id + '.')),
  ]
}
/** 放大时保留上一步。 */
function enlarge(rect: FlameRect) {
  if (rect.node !== focus.value.at(-1)?.node) zoom.value.push(path(rect))
  // 放大后原矩形的相对编号已失效，选中重算后的根。
  selected.value = rectangles.value[0] ?? null
}
const maxDepth = computed(() => rectangles.value.reduce((max, item) => Math.max(max, item.depth), 0))
const height = computed(() => (maxDepth.value + 1) * rowHeight + 8)
const selected = ref<FlameRect | null>(null)
/** 当前选中节点的完整路径文本。 */
const selectedPath = computed(() => (selected.value ? path(selected.value).map((r) => r.label).join(' → ') : ''))
/** 不把未知归属标为业务。 */
function color(rect: FlameRect) {
  if (search.value && rect.label.toLowerCase().includes(search.value.toLowerCase())) return 'var(--flame-match)'
  return rect.node.applicationFrame == null ? 'var(--flame-unknown)' : rect.node.applicationFrame ? 'var(--flame-app)' : 'var(--flame-library)'
}
/** 返回上次缩放位置。 */
function up() {
  zoom.value.pop()
  selected.value = null
}
/** 还原整棵树。 */
function reset() {
  zoom.value = []
  selected.value = null
  search.value = ''
}
/** 按节点像素宽度平滑截断标签并补省略号，避免文字生硬断在半个单词处。 */
function formatFlameLabel(label: string, width: number): string {
  const maxChars = Math.max(3, Math.floor((width - 10) / 7.2))
  if (label.length <= maxChars) return label
  return `${label.slice(0, maxChars - 1)}…`
}
</script>

<template>
  <div v-if="rectangles.length === 0" class="empty-state"><p>没有可展示的采样估算火焰图</p></div>
  <div v-else class="flame-panel">
    <p class="evidence-note">宽度表示估算耗时，与执行顺序无关。绿色为推断业务帧，蓝色为其他帧，灰色为未知。</p>
    <input v-model="search" placeholder="搜索火焰节点" />
    <AppButton
      :disabled="!zoom.length"
      @click="up"
    >
      上一级
    </AppButton>
    <AppButton
      @click="reset"
    >
      复位
    </AppButton>
    <p>{{ feedback }} {{ focus.map((r) => r.label).join(' → ') }}</p>
    <div class="flame-scroll" tabindex="0">
      <svg class="flame-svg" :viewBox="`0 0 1000 ${height}`" role="img" aria-label="采样估算火焰图">
        <g
          v-for="rect in rectangles"
          :key="rect.id"
          class="flame-node"
          tabindex="0"
          role="button"
          @focus="selected = rect"
          @mouseenter="selected = rect"
          @click="enlarge(rect)"
          @keydown.enter.prevent="enlarge(rect)"
          @keydown.space.prevent="enlarge(rect)"
        >
          <rect
            :x="rect.x"
            :y="height - (rect.depth + 1) * rowHeight"
            :width="rect.width"
            :height="rowHeight - 2"
            :fill="color(rect)"
            stroke="var(--on-accent)"
            stroke-width="0.5"
            rx="2"
          >
            <title>{{ rect.label }} · 采样估算 {{ formatNanoseconds(rect.estimatedDurationNs) }}</title>
          </rect>
          <text v-if="rect.width >= 55" :x="rect.x + 5" :y="height - (rect.depth + 1) * rowHeight + 17">
            {{ formatFlameLabel(rect.label, rect.width) }}
          </text>
        </g>
      </svg>
    </div>
    <div v-if="selected" class="flame-selection">
      <strong>{{ selectedPath }}</strong>
      <CopyableValue
        button-only
        show-label
        variant="link"
        label="路径"
        button-text="复制路径"
        :value="selectedPath"
        :show-fallback="false"
        @copied="feedback = '已复制'"
        @failed="feedback = '复制失败，请手动复制'"
      />
      <button class="link-button" @click="emit('locate', selected.node.stackIds ?? [])">定位</button
      ><span>采样估算 {{ formatNanoseconds(selected.estimatedDurationNs) }}</span
      ><span>未归属采样估算 {{ formatNanoseconds(selected.estimatedUnattributedDurationNs) }}</span>
    </div>
    <p v-if="rectangles.length >= MAX_FLAME_NODES" class="notice">
      火焰图为保证交互性能最多绘制 {{ MAX_FLAME_NODES }} 个节点，可使用下方树形替代内容继续浏览。
    </p>
    <details class="accessible-tree">
      <summary>查看可访问的树形替代内容</summary>
      <JankCallTree @locate="emit('locate', $event)" :nodes="nodes" />
    </details>
  </div>
</template>
<style scoped>
.flame-svg {
  min-width: 0;
  min-height: 0;
  height: auto;
}
.flame-selection {
  overflow-wrap: break-word;
}
.flame-node:focus rect {
  stroke: var(--text-strong);
  stroke-width: 3;
}
</style>
