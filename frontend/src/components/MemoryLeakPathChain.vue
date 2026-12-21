<script setup lang="ts">
import { computed, ref } from 'vue'
import type { MemoryLeakPathNode } from '../types/memoryLeak'

/** 接收 SDK 原始顺序的引用节点和当前应用包名。 */
const props = withDefaults(defineProps<{ path: MemoryLeakPathNode[]; highlight?: number; packageName?: string | null }>(), { packageName: null })
/** 长链默认收起中间节点。 */
const expanded = ref((props.highlight ?? -1) >= 0)
/** 最近复制成功的节点序号。 */
const copiedIndex = ref<number | null>(null)
/** 节点保留原始序号，便于折叠后标注起点和终点。 */
const visibleNodes = computed(() => props.path.map((node, index) => ({ node, index }))
  .filter(({ index }) => expanded.value || props.path.length <= 5 || index < 2 || index >= props.path.length - 2))
/** 当前隐藏的中间节点数量。 */
const hiddenCount = computed(() => props.path.length > 5 && !expanded.value ? props.path.length - 4 : 0)

/** 为 SDK 常见引用类型选择有限样式，未知类型使用默认样式。 */
function referenceStyle(type: string): string {
  /** 忽略 SDK 类型字符串的大小写。 */
  const value = (type || '').toLowerCase()
  if (value.includes('static')) return 'static'
  if (value.includes('array')) return 'array'
  if (value.includes('instance') || value.includes('field')) return 'instance'
  return 'other'
}

/** 当前应用包名出现在类或引用文本时突出该节点。 */
function isAppNode(node: MemoryLeakPathNode): boolean {
  return Boolean(props.packageName && (node.reference.includes(props.packageName) || node.declaredClass?.includes(props.packageName)))
}

/** 复制当前节点的纯文本并报告执行结果。 */
async function copyNode(node: MemoryLeakPathNode, index: number): Promise<void> {
  try {
    await navigator.clipboard.writeText([node.reference, node.referenceType, node.declaredClass].filter(Boolean).join(' · '))
    copiedIndex.value = index
    console.debug('[MemoryLeakPathChain] 已复制引用节点', { index })
  } catch (error) {
    console.warn('[MemoryLeakPathChain] 复制引用节点失败', error)
  }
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
          <code>{{ node.reference || '未知引用' }}</code>
          <small v-if="node.declaredClass">声明类：{{ node.declaredClass }}</small>
        </div>
        <button type="button" class="link-button chain-copy" @click="copyNode(node, index)">{{ copiedIndex === index ? '已复制' : '复制' }}</button>
      </li>
    </template>
    <li v-if="path.length > 5 && expanded" class="chain-collapsed"><button type="button" class="link-button" @click="expanded = false">收起中间节点</button></li>
  </ol>
</template>

<style scoped>
.memory-path-chain { list-style: none; margin: 0; padding: 0; }
.chain-node { display: flex; gap: 12px; position: relative; padding: 12px; border-left: 2px solid #d8e2ee; background: #f8fafc; overflow-wrap: anywhere; }
.chain-node + .chain-node { margin-top: 4px; }
.chain-start { border-left-color: #2873c6; background: #eef6ff; }
.chain-end { border-left-color: #d7932d; background: #fff8e9; }
.chain-app code { color: #135ca9; font-weight: 700; }
.chain-index { color: #64748b; font-variant-numeric: tabular-nums; }
.chain-content { display: grid; gap: 5px; min-width: 0; flex: 1; }
.chain-content code { white-space: pre-wrap; }
.chain-content small { color: #64748b; }
.chain-heading { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
.chain-marker, .chain-type { font-size: 12px; border-radius: 5px; padding: 2px 6px; background: #e6edf5; color: #526477; }
.chain-type-static { background: #e8edff; color: #4f54a8; }
.chain-type-array { background: #f9eada; color: #9a5d15; }
.chain-type-instance { background: #e1f3ed; color: #137455; }
.chain-copy { align-self: flex-start; white-space: nowrap; }
.chain-collapsed { padding: 8px 12px 8px 30px; color: #64748b; }
.chain-empty { color: #64748b; }
.chain-node.difference { outline:2px solid #dc8b1d; background:#fff8e6; }
</style>
