<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { collapse, type StackDisplayLine } from '../utils/stackCollapse'
import AppButton from './common/AppButton.vue'

/** 线性栈的两个视角，采样栈只有一份。 */
const props = defineProps<{ raw: StackDisplayLine[]; restored?: StackDisplayLine[]; single?: boolean }>()
/** 默认显示可用还原结果。 */
const restoredMode = ref(!!props.restored?.length)
/** 控制整栈换行。 */
const wrap = ref(true)
/** 全局展开优先。 */
const all = ref(false)
/** 当前视角内独立展开的首帧索引。 */
const local = ref(new Set<number>())
/** 当前视角源行。 */
const lines = computed(() => restoredMode.value && props.restored?.length ? props.restored : props.raw)
/** 展开全部时不显示局部按钮。 */
const rows = computed(() => collapse(lines.value, local.value))
/** 没有长系统段时禁止无效操作。 */
const canExpand = computed(() => rows.value.some(row => 'count' in row))
/** 全局展开直接保留原始顺序，避免换行时重复构造行。 */
const visible = computed(() => all.value ? lines.value.map((line, index) => ({ line, index })) : rows.value)

/** 只切换当前段。 */
function toggle(index: number) {
  if (local.value.has(index)) local.value.delete(index)
  else local.value.add(index)
}

watch(() => !!props.restored?.length, available => { restoredMode.value = available })
watch(restoredMode, () => {
  all.value = false
  local.value.clear()
})
watch(all, () => local.value.clear())
</script>

<template>
  <div class="stack-viewer">
    <div class="stack-tools">
      <div v-if="!single" class="segmented-control" role="group" aria-label="堆栈视图">
        <button type="button" :disabled="!restored?.length" :aria-pressed="restoredMode" :class="{ active: restoredMode }" @click="restoredMode = true">还原后</button>
        <button type="button" :disabled="!raw.length" :aria-pressed="!restoredMode" :class="{ active: !restoredMode }"
          :title="!raw.length ? '该历史事件未保留原始堆栈' : undefined" @click="restoredMode = false">原始</button>
      </div>
      <label><input v-model="all" type="checkbox" :disabled="!canExpand">展开系统堆栈</label>
      <AppButton class="stack-wrap-toggle" :aria-pressed="wrap" @click="wrap = !wrap">{{ wrap ? '关闭换行' : '自动换行' }}</AppButton>
    </div>
    <!-- 切换视角时重建文本区域，避免浏览器把旧选区带到新堆栈，导致再次拖选变成拖动旧文本。 -->
    <div :key="restoredMode ? 'restored' : 'raw'" class="stack-scroll" :class="{ nowrap: !wrap }" tabindex="0" role="region" aria-label="堆栈内容">
      <template v-for="row in visible" :key="('line' in row ? 'l' : 's') + row.index">
        <div v-if="'line' in row" class="stack-row" :class="row.line.kind">
          <span class="frame-index" aria-hidden="true">{{ row.index + 1 }}</span>
          <div class="stack-text"><slot :index="row.index" :line="row.line" :restored="restoredMode">{{ row.line.text }}</slot></div>
          <span v-if="row.line.kind === 'app'" class="frame-app" aria-hidden="true">APP</span>
        </div>
        <button v-else type="button" class="fold" :aria-expanded="local.has(row.index)" @click="toggle(row.index)">
          {{ local.has(row.index) ? '▾ 收起' : '▸ 已折叠' }} {{ row.count }} 帧
        </button>
      </template>
    </div>
  </div>
</template>

<style scoped>
.stack-viewer { min-width: 0; max-width: 100%; }
.stack-tools, .stack-tools label { display: flex; align-items: center; gap: var(--space-8); }
.stack-tools { flex-wrap: wrap; gap: var(--space-12); margin: var(--space-12) 0; font-size: var(--font-size-13); }
.stack-tools :is(.segmented-control, .stack-wrap-toggle, label) { height: var(--control-md); min-height: var(--control-md); }
.stack-tools .segmented-control button { min-height: 0; }
.stack-tools input { accent-color: var(--primary); width: 16px; height: 16px; }
.stack-scroll { overflow: auto; max-height: 65vh; border: 1px solid var(--native-line); border-radius: var(--radius-sm); font: var(--font-size-13)/var(--leading-1-8) var(--font-mono); }
.stack-row { display: grid; grid-template-columns: 6ch minmax(0,1fr) auto; background: var(--surface); }
.stack-row.app { background: var(--success-soft); }
.header { font-weight: 600; color: var(--text-strong); }
.frame-index, .frame-app, .fold { user-select: none; -webkit-user-select: none; }
.frame-index { background: var(--native-gutter); color: var(--native-index); padding: 4px 8px; border-right: 1px solid var(--native-line); }
.frame-app { margin-right: 8px; }
.stack-text { padding: 4px 12px; white-space: pre-wrap; word-break: break-all; }
.nowrap .stack-row { min-width: 100%; width: max-content; grid-template-columns: 6ch 1fr auto; }
.nowrap .stack-text { white-space: pre; word-break: normal; }
.fold { display: block; width: 100%; padding: 4px 0 4px 6ch; text-align: left; background: var(--native-gutter); color: var(--primary-dark); border: 0; cursor: pointer; }
.fold:hover { text-decoration: underline; }
</style>
