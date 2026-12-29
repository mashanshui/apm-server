<script setup lang="ts">
import { computed, ref } from 'vue'
import CopyableValue from './CopyableValue.vue'
import type { JankCallTreeNode as Node } from '../types/jank'
import { callTreeLabel, formatNanoseconds } from '../utils/jankEvidence'

/** 单事件原始树。 */
const props = defineProps<{ nodes: Node[]; covered?: number }>()
/** 只传可验证的字典键。 */
const emit = defineEmits<{ locate: [ids: string[]] }>()
/** 搜索文本。 */
const search = ref('')
/** 仅保留业务节点及其祖先。 */
const business = ref(false)
/** 同级顺序。 */
const desc = ref(true)
/** 拷贝反馈。 */
const message = ref('')
/** 稳定并列。 */
function sorted(nodes: Node[]) {
  return [...nodes].sort(
    (a, b) => b.estimatedDurationNs - a.estimatedDurationNs || callTreeLabel(a).localeCompare(callTreeLabel(b)),
  )
}
/** 默认只沿最大估算路径展开。 */
function hot(nodes: Node[]): Node[] {
  // 当前最耗时的子节点。
  const first = sorted(nodes)[0]
  return first ? [first, ...hot(first.children)] : []
}
/** 手动展开状态。 */
const expanded = ref(new Set(hot(props.nodes)))
/** 与原始祖先路径一同展开。 */
function all(nodes: Node[]): Node[] {
  return nodes.flatMap((n) => [n, ...all(n.children)])
}
/** 展开或折叠单个分支。 */
function toggle(n: Node) {
  if (business.value || search.value) return
  if (expanded.value.has(n)) expanded.value.delete(n)
  else expanded.value.add(n)
}
/** 搜索结果保留完整父链，不改变原始时长。 */
const rows = computed(() => {
  // 只渲染可见节点。
  const result: { node: Node; path: string[]; open: boolean; ratio: number | null }[] = []
  // 命中集合。
  const retained = new Set<Node>()
  // 搜索时展开必要上下文。
  const filtering = !!search.value || business.value
  /** 自底向上标注祖先。 */
  function mark(n: Node) {
    n.children.forEach(mark)
    if (
      ((!business.value || n.applicationFrame === true) &&
        callTreeLabel(n).toLowerCase().includes(search.value.toLowerCase())) ||
      n.children.some((c) => retained.has(c))
    )
      retained.add(n)
  }
  if (filtering) props.nodes.forEach(mark)
  /** 同级排序后扁平化展开部分。 */
  function visit(nodes: Node[], parents: string[]) {
    // 排序副本。
    const siblings = sorted(nodes)
    for (const node of desc.value ? siblings : siblings.reverse()) {
      if (filtering && !retained.has(node)) continue
      // 保留递归层。
      const path = [...parents, callTreeLabel(node)]
      // 搜索时自动展开。
      const open = filtering || expanded.value.has(node)
      result.push({
        node,
        path,
        open,
        ratio: props.covered && props.covered > 0 ? (100 * node.estimatedDurationNs) / props.covered : null,
      })
      if (open) visit(node.children, path)
    }
  }
  visit(props.nodes, [])
  return result
})
/** 折叠并清除筛选。 */
function collapse() {
  search.value = ''
  business.value = false
  expanded.value.clear()
}
</script>
<template>
  <p v-if="!nodes.length">没有可展示的采样估算调用树</p>
  <template v-else>
    <div class="tools">
      <input v-model.trim="search" placeholder="搜索类名或方法" />
      <label><input v-model="business" type="checkbox" /> 仅看业务帧（推断）</label>
      <button class="link-button" @click="desc = !desc">耗时 {{ desc ? '↓' : '↑' }}</button>
      <button class="link-button" @click="expanded = new Set(all(nodes))">全部展开</button>
      <button
        class="link-button"
        @click="collapse"
      >
        全部折叠
      </button>
      <span role="status">{{ message }}</span>
    </div>
    <p v-if="!rows.length">无匹配方法</p>
    <div
      v-for="{ node, path, open, ratio } in rows"
      :key="JSON.stringify(path)"
      class="branch"
      :style="{ paddingLeft: (path.length - 1) * 16 + 'px' }"
    >
      <button
        v-if="node.children.length"
        class="tree-toggle"
        :disabled="!!search || business"
        :aria-expanded="open"
        @click="toggle(node)"
      >
        {{ open ? '−' : '+' }}
      </button>
      <button
        class="method"
        :class="{ business: node.applicationFrame }"
        :title="path.join(' → ')"
        @click="emit('locate', node.stackIds ?? [])"
      >
        {{ callTreeLabel(node) }}
      </button>
      <small>{{ node.applicationFrame == null ? '未知' : node.applicationFrame ? '业务' : '其他' }}</small>
      <span class="cost"
        >估算 {{ formatNanoseconds(node.estimatedDurationNs) }} ·
        {{ ratio === null ? '—' : ratio.toFixed(1) + '%' }}
        <i v-if="ratio !== null" :style="{ width: Math.min(100, ratio) + '%' }"
      /></span>
      <CopyableValue
        button-only
        show-label
        variant="link"
        label="方法"
        button-text="复制方法"
        :value="callTreeLabel(node)"
        :show-fallback="false"
        @copied="message = '已复制'"
        @failed="message = '复制失败，请手动复制'"
      />
      <CopyableValue
        button-only
        show-label
        variant="link"
        label="路径"
        button-text="复制路径"
        :value="path.join(' → ')"
        :show-fallback="false"
        @copied="message = '已复制'"
        @failed="message = '复制失败，请手动复制'"
      />
      <button class="link-button" @click="emit('locate', node.stackIds ?? [])">定位</button>
    </div>
  </template>
</template>
<style scoped>
.tools,
.branch {
  display: flex;
  align-items: center;
  gap: var(--space-10);
  padding: var(--space-10) 0;
  border-bottom: 1px solid var(--line);
}
.tools {
  flex-wrap: wrap;
}
.tools input:not([type="checkbox"]) {
  height: var(--control-sm);
  padding: 0 var(--space-10);
}
.method {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  font: var(--font-size-13) var(--font-mono);
  color: var(--text);
  background: none;
  border: 0;
  text-align: left;
  cursor: pointer;
}
.branch { min-width: 660px; }
.business {
  color: var(--success);
  font-weight: 700;
}
.cost {
  font-size: var(--font-size-12);
  width: 150px;
  font-variant-numeric: tabular-nums;
}
.cost i {
  height: 4px;
  display: block;
  background: var(--primary);
  border-radius: var(--radius-2);
  margin-top: var(--space-4);
}
</style>
