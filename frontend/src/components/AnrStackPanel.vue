<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import UnifiedStackViewer from './UnifiedStackViewer.vue'
import { textLines } from '../utils/stackCollapse'
import { computed } from 'vue'
import type { AnrJavaView, AnrTextPartition } from '../types/anr'
import { formatDateTime } from '../utils/format'

/** 原文和独立的 Java 还原结果。 */
const props = defineProps<{ title: string; packageName?: string; raw: string | null | undefined; truncated?: boolean;
  view: AnrJavaView | null | undefined; part?: AnrTextPartition | null; trace?: boolean; eventId: string }>()
/** 原文与还原文本各自保留完整的线程边界。 */
const rawLines = computed(() => textLines(props.raw, props.packageName))
/** 只有成功或部分成功且有内容时允许切换。 */
const restored = computed(() => textLines(props.view && ['partial', 'symbolicated'].includes(props.view.status)
  ? props.view.text : null, props.packageName))

/** 用用户可理解的状态说明后台结果。 */
function statusText(view: AnrJavaView | null | undefined): string {
  const labels: Record<string, string> = { pending: '等待 Java 还原', failed: 'Java 还原失败', partial: '部分 Java 帧已还原',
    symbolicated: 'Java 帧已还原', not_applicable: '没有可还原的 Java 帧' }
  return view ? (labels[view.status] ?? '还原状态未知') : '还原状态不可用'
}

/** 系统 trace 的采集状态独立于符号还原状态。 */
function captureText(part: AnrTextPartition | null | undefined): string {
  if (!part) return '未采集'
  const labels: Record<string, string> = { ok: '采集成功', partial: '部分采集', unavailable: '不可用', skipped: '已跳过' }
  const reasons: Record<string, string> = { permission_denied: '权限受限', timeout: '采集超时', io_error: '读取失败',
    interrupted: '采集被中断', not_found: '系统未提供', ambiguous: '归属不明确', size_limit: '大小受限' }
  return `${labels[part.status] ?? '状态未知'}${part.reason ? ` · ${reasons[part.reason] ?? part.reason}` : ''}`
}

/** 原进程的采集时间可能缺失。 */
function captureTime(value: number | null | undefined): string {
  if (value == null || !Number.isFinite(value)) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '—' : formatDateTime(date.toISOString())
}
</script>

<template>
  <section class="panel detail-card anr-stack" :aria-label="title">
    <div class="panel-header"><div><h2>{{ title }}</h2><p>{{ trace ? '这是 ART 首次命中写入的系统 trace 片段；仅还原 Java 帧，保留线程、锁和 Native 行。' : 'Matrix 采集的主线程 Java 栈。' }}</p></div><AppBadge>{{ statusText(view) }}</AppBadge></div>
    <p v-if="trace" class="anr-hint">采集：{{ captureText(part) }}<template v-if="part?.capturedAt != null"> · {{ captureTime(part.capturedAt) }}</template><template v-if="part?.source"> · ART 首次写入</template></p>
    <p v-if="truncated" class="notice notice-warning">采集内容已截断。</p>
    <p v-if="view?.reason" class="anr-hint">处理原因：{{ view.reason }}</p>
    <p v-if="view?.symbolFileRevision != null || view?.symbolFileId" class="anr-hint">mapping 修订 {{ view?.symbolFileRevision ?? '—' }}</p>
    <UnifiedStackViewer v-if="rawLines.length || restored.length" :key="eventId" :raw="rawLines" :restored="restored" />
    <p v-else class="anr-hint">没有可展示的内容。</p>
  </section>
</template>

<style scoped>
.anr-stack { margin-top: var(--space-20); }
.anr-hint { color: var(--muted); font-size: var(--font-size-12); overflow-wrap: anywhere; }
</style>
