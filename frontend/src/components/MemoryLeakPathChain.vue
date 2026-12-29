<script setup lang="ts">
import { computed, ref } from 'vue'
import CopyableValue from './CopyableValue.vue'
import TruncatedId from './TruncatedId.vue'
import type { MemoryLeakPathNode } from '../types/memoryLeak'

/** 接收 SDK 原始顺序的引用节点和当前应用包名。 */
const props = withDefaults(defineProps<{ path: MemoryLeakPathNode[]; highlight?: number; packageName?: string | null }>(), { packageName: null })
/** 长链默认收起中间节点。 */
const expanded = ref((props.highlight ?? -1) >= 0)
/** 节点保留原始序号，便于折叠后标注起点和终点。 */
const visibleNodes = computed(() => props.path.map((node, index) => ({ node, index }))
  .filter(({ index }) => expanded.value || props.path.length <= 5 || index < 2 || index >= props.path.length - 2))
/** 当前隐藏的中间节点数量。 */
const hiddenCount = computed(() => props.path.length > 5 && !expanded.value ? props.path.length - 4 : 0)

/**
 * 为 SDK 常见引用类型选择有限样式，未知类型使用默认样式。
 *
 * @param type SDK 上报的引用类型名称
 * @returns 对应样式分类名
 */
function referenceStyle(type: string): string {
  /** 忽略 SDK 类型字符串的大小写。 */
  const value = (type || '').toLowerCase()
  if (value.includes('static')) return 'static'
  if (value.includes('array')) return 'array'
  if (value.includes('instance') || value.includes('field')) return 'instance'
  return 'other'
}

/**
 * 当前应用包名出现在类或引用文本时突出该节点。
 *
 * @param node 引用链节点
 * @returns 是否归属当前应用包名
 */
function isAppNode(node: MemoryLeakPathNode): boolean {
  return Boolean(props.packageName && (node.reference.includes(props.packageName) || node.declaredClass?.includes(props.packageName)))
}

/**
 * 拼装当前节点用于复制到剪贴板的完整文本。
 *
 * @param node 引用链节点
 * @returns 节点引用、类型与声明类拼接结果
 */
function nodeCopyText(node: MemoryLeakPathNode): string {
  return [node.reference, node.referenceType, node.declaredClass].filter(Boolean).join(' · ')
}
</script>

<template>
  <p v-if="!path.length" class="chain-empty">暂无引用链</p>
  <ol v-else class="memory-path-chain">
    <template v-for="({ node, index }) in visibleNodes" :key="index">
      <li v-if="hiddenCount && index === path.length - 2" class="chain-collapsed">
        <button type="button" class="link-button" @click="expanded = true">展开中间 {{ hiddenCount }} 个节点</button>
      </li>
      <li class="chain-node" :class="{ 'difference': highlight === index, 'chain-start': index === 0, 'chain-end': index === path.length - 1, 'chain-app': isAppNode(node) }">
        <span class="chain-index">{{ index + 1 }}</span>
        <div class="chain-content">
          <div class="chain-heading"><span v-if="index === 0" class="chain-marker">GC Root 起点</span><span v-if="index === path.length - 1" class="chain-marker">疑似泄漏对象</span><span class="chain-type" :class="`chain-type-${referenceStyle(node.referenceType)}`">{{ node.referenceType || '未知类型' }}</span></div>
          <div class="chain-ref-row">
            <TruncatedId :value="node.reference" placeholder="未知引用" class="chain-ref-code" />
            <CopyableValue button-only label="引用节点" :value="nodeCopyText(node)" class="chain-copy" />
          </div>
          <small v-if="node.declaredClass" class="chain-declared">
            <span class="chain-declared-label">声明类：</span>
            <TruncatedId :value="node.declaredClass" />
          </small>
        </div>
      </li>
    </template>
    <li v-if="path.length > 5 && expanded" class="chain-collapsed"><button type="button" class="link-button" @click="expanded = false">收起中间节点</button></li>
  </ol>
</template>

<style scoped>
.memory-path-chain { list-style: none; margin: 0; padding: 0; }
.chain-node { display: flex; gap: var(--space-12); position: relative; padding: var(--space-12); border-left: 2px solid var(--chain-line); background: var(--surface-subtle); }
.chain-node + .chain-node { margin-top: var(--space-4); }
.chain-start { border-left-color: var(--chain-root); background: var(--chain-root-bg); }
.chain-end { border-left-color: var(--chain-leak); background: var(--memory-highlight); }
.chain-app .chain-ref-code { color: var(--chain-link); font-weight: 700; }
.chain-index { color: var(--text-dim); font-variant-numeric: tabular-nums; flex-shrink: 0; }
.chain-content { display: grid; gap: var(--space-5); min-width: 0; flex: 1; }
.chain-ref-row { display: flex; align-items: center; gap: var(--space-6); min-width: 0; }
.chain-ref-code { flex: 0 1 auto; min-width: 0; }
.chain-declared { display: flex; align-items: center; gap: var(--space-4); min-width: 0; color: var(--text-dim); }
.chain-declared-label { flex-shrink: 0; }
.chain-declared > .truncated-id { flex: 0 1 auto; min-width: 0; }
.chain-heading { display: flex; flex-wrap: wrap; gap: var(--space-6); align-items: center; }
.chain-marker, .chain-type { font-size: var(--font-size-12); border-radius: var(--radius-5); padding: var(--space-2) var(--space-6); background: var(--chain-tag-bg); color: var(--chain-tag); }
.chain-type-static { background: var(--chain-static-bg); color: var(--chain-static); }
.chain-type-array { background: var(--chain-field-bg); color: var(--chain-field); }
.chain-type-instance { background: var(--chain-array-bg); color: var(--chain-array); }
.chain-copy { flex-shrink: 0; }
.chain-collapsed { padding: var(--space-8) var(--space-12) var(--space-8) var(--space-30); color: var(--text-dim); }
.chain-empty { color: var(--text-dim); }
.chain-node.difference { outline:2px solid var(--chain-focus); background:var(--chain-focus-bg); }
</style>
