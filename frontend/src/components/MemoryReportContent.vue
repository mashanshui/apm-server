<script setup lang="ts">
import EventAnalysisPanel from './EventAnalysisPanel.vue'
import AppBadge from './common/AppBadge.vue'
import CopyableValue from './CopyableValue.vue'
import TruncatedId from './TruncatedId.vue'
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import EventIdentityFields from './EventIdentityFields.vue'
import MemoryTimelineButton from './MemoryTimelineButton.vue'
import MemoryLeakPathChain from './MemoryLeakPathChain.vue'
import DetailTabs from './DetailTabs.vue'
import StatusMessage from './StatusMessage.vue'
import type { MemoryLeakReportDetail } from '../types/memoryLeak'
import { formatDateTime, formatNumber } from '../utils/format'
import { isTrackedMemoryLeakReason, memoryReason, groupMemoryLeakThreads, highlightedMemoryLeakMetrics, parseMemoryLeakNumber } from '../utils/memoryLeakReport'
import { saveMemorySource } from '../utils/memorySource'

/** 父页面负责授权读取和取消请求。 */
const props = defineProps<{ appId: string; report: MemoryLeakReportDetail; sourceSignature?: string | null; embedded?: boolean }>()
/** 仅用于生成独立页面的返回参数。 */
const route = useRoute()
/** 切换事件时父级按事件重新挂载。 */
const tab = ref(props.report.paths.length ? 'path' : 'snapshot')
/** 独立报告按原始顺序展示，默认展开来源路径或首条可用路径。 */
const initialPath = computed(() => props.report.paths.find(path => path.signature === props.sourceSignature)
  ?? (props.embedded ? undefined : props.report.paths[0]))
/** 共享证据分区。 */
const tabs = [{ key: 'path', label: '疑似对象与引用链' }, { key: 'snapshot', label: '运行快照' },
  { key: 'objects', label: '对象与类' }, { key: 'threads', label: '线程' }, { key: 'metadata', label: '事件信息' }, { key: 'raw', label: '原文' },
  { key: 'analysis', label: 'AI分析' }]
/** 路径入口只携带时间窗，原列表状态隔离保存。 */
function issueTarget(signature: string) {
  return { name: 'memory-leak-issue-detail', params: { appId: props.appId, signature },
    query: { source: 'report', originEventId: props.report.eventId, from: route.query.from, to: route.query.to,
      entry: saveMemorySource(route.query, props.appId, ''), reportPage: '1' } }
}
/** 右栏优先展示目标签名，独立报告保持原始顺序。 */
const orderedPaths = computed(() => props.embedded
  ? [...props.report.paths].sort((a,b) => Number(b.signature === props.sourceSignature) - Number(a.signature === props.sourceSignature))
  : props.report.paths)
/** 是否显示数量较少的其他线程组。 */
const showAllGroups = ref(false)

/** 安全读取未知 SDK 字段中的对象。 */
function objectValue(value: unknown): Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {}
}
/** 安全读取 SDK 的对象数组，忽略不可识别的元素。 */
function objectList(value: unknown): Record<string, unknown>[] {
  return Array.isArray(value) ? value.filter((item) => item !== null && typeof item === 'object' && !Array.isArray(item)) : []
}
/** 将未知字段安全转换成文本，缺失值使用占位符。 */
function textValue(value: unknown): string {
  if (value === null || value === undefined || value === '') return '—'
  if (typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean') return String(value)
  return JSON.stringify(value) ?? '—'
}
/** 能解析的运行时数值按已确认单位展示，异常值保持原文。 */
function metricValue(value: unknown, unit = ''): string {
  /** 宽松解析结果或原始文本。 */
  const parsed = parseMemoryLeakNumber(value)
  return parsed === null ? '—' : typeof parsed === 'number' ? `${formatNumber(parsed)}${unit ? ` ${unit}` : ''}` : parsed
}

/** SDK 运行时快照。 */
const running = computed(() => objectValue(props.report?.report?.runningInfo))
/** 当前报告的转储触发原因。 */
const dumpReason = computed(() => props.report?.dumpReason || textValue(running.value.dumpReason))
/** 应突出的运行时字段。 */
const highlights = computed(() => highlightedMemoryLeakMetrics(dumpReason.value))
/** SDK 上报的大对象集合。 */
const objects = computed(() => objectList(props.report?.report?.leakObjects))
/** SDK 上报的类实例统计。 */
const classes = computed(() => objectList(props.report?.report?.classInfos))
/** 所有线程名称分组。 */
const groups = computed(() => groupMemoryLeakThreads(running.value.threadList))
/** 当前可见的线程名称分组。 */
const visibleGroups = computed(() => showAllGroups.value ? groups.value : groups.value.slice(0, 8))
/** 仅切入原文标签时执行 JSON 格式化。 */
const rawJson = computed(() => tab.value === 'raw' ? JSON.stringify(props.report.report, null, 2) : '')
/** 从 SDK 快照生成已确认单位的指标卡定义。 */
const metrics = computed(() => [
  { key: 'jvmUsed', label: 'JVM 已用', unit: 'MB' }, { key: 'jvmMax', label: 'JVM 上限', unit: 'MB' },
  { key: 'pss', label: 'PSS', unit: 'MB' }, { key: 'rss', label: 'RSS', unit: 'MB' }, { key: 'vss', label: 'VSS', unit: 'MB' },
  { key: 'threadCount', label: '线程数', unit: '' }, { key: 'fdCount', label: '文件描述符', unit: '' },
  { key: 'deviceMemAvaliable', label: '设备可用内存', unit: 'MB' }, { key: 'deviceMemTotal', label: '设备总内存', unit: 'MB' },
  { key: 'usageSeconds', label: '启动时长', unit: '秒' }, { key: 'filterInstanceTime', label: '实例筛选耗时', unit: '秒' },
  { key: 'findGCPathTime', label: '引用链分析耗时', unit: '秒' },
])
/** 公开元数据完整列出，发生时间来自 occurredAt。 */
const metadata = computed(() => {
  /** 当前报告公开元数据。 */
  const value = props.report
  return value ? [
    ['包名', value.packageName], ['应用版本', value.appVersion], ['versionCode', value.versionCode],
    ['进程名', value.processName],
    ['环境', value.environment], ['渠道', value.channel], ['buildId', value.buildId],
    ['机型', value.deviceModel], ['厂商', value.manufacturer], ['SDK 版本', value.sdkInt],
    ['发生时间', formatDateTime(value.occurredAt)], ['接收时间', formatDateTime(value.receivedAt)],
  ] : []
})

</script>
<template>
  <div :class="{ embedded }">
    <p v-if="dumpReason === 'reanalysis'" class="warning-state">历史堆重分析 · 原转储进程未知，仅能关联报告接收进程。</p>
    <MemoryTimelineButton v-if="!embedded" :app-id="appId" :anchor="report.occurredAt" :device="report.anonymousDeviceId" :process="report.processId" :historical="dumpReason === 'reanalysis'" />
    <DetailTabs id-prefix="memory" v-model="tab" :tabs="tabs" />
      <div class="report-headline"><AppBadge tone="warning" :title="dumpReason">{{ memoryReason(dumpReason) }}</AppBadge><span>页面：{{ props.report.scene || textValue(running.currentPage) }}</span></div>
    <div v-show="tab === 'snapshot'" id="memory-panel-snapshot" role="tabpanel" aria-labelledby="memory-tab-snapshot">

        <section class="panel report-panel"><div class="panel-header"><div><h2>运行时快照</h2><p>SDK 报告的现场状态</p></div></div><div class="snapshot-grid"><div v-for="metric in metrics" :key="metric.key" class="snapshot-card" :class="{ highlighted: highlights.includes(metric.key) }" :data-metric="metric.key"><span>{{ metric.label }}</span><strong>{{ metricValue(running[metric.key], metric.unit) }}</strong></div></div></section>
    </div>
    <div v-show="tab === 'metadata'" id="memory-panel-metadata" role="tabpanel" aria-labelledby="memory-tab-metadata">
        <section class="panel report-panel"><div class="panel-header"><div><h2>事件元数据</h2><p>标识、版本与设备信息</p></div></div><dl class="metadata-list"><div v-for="entry in metadata" :key="String(entry[0])"><dt>{{ entry[0] }}</dt><dd v-if="entry[0] === 'buildId'" class="id-inline-row"><TruncatedId :value="typeof entry[1] === 'string' ? entry[1] : null" /></dd><dd v-else>{{ textValue(entry[1]) }}</dd></div></dl><EventIdentityFields :app-id="appId" :occurred-at="props.report.occurredAt" :key="props.report.eventId" :anonymous-device-id="props.report.anonymousDeviceId" :session-id="props.report.sessionId" :process-id="props.report.processId ?? null" /></section>
    </div>
    <div v-show="tab === 'path'" id="memory-panel-path" role="tabpanel" aria-labelledby="memory-tab-path">
      <section class="panel report-panel report-section" aria-label="疑似问题"><div class="panel-header"><div><h2>疑似问题</h2><p>{{ embedded ? '优先展示当前问题的路径，节点保留 SDK 顺序' : '报告中的引用链按 SDK 原始顺序展示' }}</p></div><AppBadge>{{ props.report.paths.length }} 条</AppBadge></div>
        <StatusMessage v-if="!props.report.paths.length" kind="empty" message="该报告没有疑似问题引用链" />
        <details v-for="path in orderedPaths" :key="path.signature" class="report-path" :open="path === initialPath" :class="{ selected: path.signature === sourceSignature }"><summary><strong>{{ path.path[path.path.length - 1]?.reference || '未知类名' }}</strong><span>{{ path.leakReason || '未知原因' }} · {{ path.path.length }} 个节点</span>
          <span v-if="!embedded && !isTrackedMemoryLeakReason(path.leakReason)">不计入泄漏问题统计</span>
        </summary><div class="report-path-body"><p v-if="embedded && path.signature === sourceSignature">GC Root：{{ path.gcRoot || '—' }}</p><p v-else class="path-signature-row"><span class="path-signature-prefix">GC Root：{{ path.gcRoot || '—' }} · Signature：</span><TruncatedId :value="path.signature" /><CopyableValue button-only label="签名" :value="path.signature" /></p><MemoryLeakPathChain :path="path.path" :package-name="props.report.packageName" /><RouterLink v-if="!embedded && isTrackedMemoryLeakReason(path.leakReason)" class="link-button issue-link" :to="issueTarget(path.signature)">查看问题详情</RouterLink></div></details>
      </section>

    </div>
    <div v-show="tab === 'objects'" id="memory-panel-objects" role="tabpanel" aria-labelledby="memory-tab-objects">
      <div class="report-columns report-section"><section class="panel report-panel" aria-label="大对象"><div class="panel-header"><div><h2>大对象</h2><p>size 为 SDK 原值，不换算为内存字节</p></div></div><div v-if="objects.length" class="table-wrap"><table class="data-table analysis-table"><thead><tr><th>类名</th><th>objectId</th><th>size（SDK 原值）</th><th>说明</th></tr></thead><tbody><tr v-for="(item, index) in objects" :key="index"><td>{{ textValue(item.className) }}</td><td>{{ textValue(item.objectId) }}</td><td>{{ textValue(item.size) }}</td><td>{{ textValue(item.extDetail) }}</td></tr></tbody></table></div><StatusMessage v-else kind="empty" message="没有大对象数据" /></section>
        <section class="panel report-panel" aria-label="类实例统计"><div class="panel-header"><div><h2>类实例统计</h2><p>SDK 提供的类名及实例数</p></div></div><div v-if="classes.length" class="table-wrap"><table class="data-table analysis-table"><thead><tr><th>类名</th><th>实例数</th></tr></thead><tbody><tr v-for="(item, index) in classes" :key="index"><td>{{ textValue(item.className) }}</td><td>{{ textValue(item.instanceCount) }}</td></tr></tbody></table></div><StatusMessage v-else kind="empty" message="没有类实例统计" /></section></div>

    </div>
    <div v-show="tab === 'threads'" id="memory-panel-threads" role="tabpanel" aria-labelledby="memory-tab-threads">
      <section class="panel report-panel report-section" aria-label="线程分组">
        <header class="section-summary"><span><strong>线程分组</strong><small>按名称前缀归组，保留完整线程名</small></span><AppBadge>{{ groups.length ? `${groups.reduce((total, group) => total + group.threads.length, 0)} 个线程` : '无数据' }}</AppBadge></header>
        <div class="threads-body"><StatusMessage v-if="!groups.length" kind="empty" message="没有线程列表数据" /><template v-else><details v-for="group in visibleGroups" :key="group.name" class="thread-group"><summary>{{ group.name }}-* ×{{ group.threads.length }}</summary><ul><li v-for="(thread, index) in group.threads" :key="index"><code>{{ thread }}</code></li></ul></details><button v-if="groups.length > 8" class="link-button" type="button" @click="showAllGroups = !showAllGroups">{{ showAllGroups ? '收起其他分组' : `展开其他 ${groups.length - 8} 组` }}</button></template></div>
      </section>
    </div>
    <div v-show="tab === 'analysis'" id="memory-panel-analysis" role="tabpanel"
      aria-labelledby="memory-tab-analysis" tabindex="0">
      <EventAnalysisPanel v-if="tab === 'analysis'" event-type="memory-leak" :app-id="appId" :event-id="report.eventId" />
    </div>
    <div v-show="tab === 'raw'" id="memory-panel-raw" role="tabpanel" aria-labelledby="memory-tab-raw">
      <section class="panel report-panel report-section" aria-label="原始报告">
        <header class="section-summary"><span><strong>原始报告 JSON</strong><small>查看 SDK 接收原文</small></span></header>
        <div v-if="tab === 'raw'" class="raw-report"><CopyableValue button-only show-label variant="button" label="JSON" button-text="复制 JSON" :value="rawJson" /><pre>{{ rawJson }}</pre></div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.report-headline { display: flex; align-items: center; gap: var(--space-12); margin: var(--space-12) 0 var(--space-16); color: var(--memory-secondary); font-size: var(--font-size-13); }
.report-columns { align-items:start; display: grid; grid-template-columns: minmax(0, 1.5fr) minmax(280px, 1fr); gap: var(--space-16); }
.report-panel { min-width: 0; padding: var(--space-18); }
.report-section { margin-top: var(--space-16); }
.snapshot-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: var(--space-8); }
.snapshot-card { display: grid; gap: var(--space-8); min-height: 76px; padding: var(--space-11); border: 1px solid var(--snapshot-line); border-radius: var(--radius-md); background: var(--surface-subtle); overflow-wrap: anywhere; }
.snapshot-card span { font-size: var(--font-size-12); color: var(--text-dim); }.snapshot-card strong { font-size: var(--font-size-16); color: var(--snapshot-title); }
.snapshot-card.highlighted { border-color: var(--snapshot-accent); background: var(--memory-highlight); box-shadow: var(--shadow-snapshot); }
.metadata-list { display: grid; gap: 0; margin: 0; }.metadata-list div { display: grid; grid-template-columns: 90px minmax(0, 1fr); gap: var(--space-10); padding: var(--space-7) 0; border-bottom: 1px solid var(--snapshot-track); font-size: var(--font-size-12); align-items: center; }.metadata-list dt { color: var(--snapshot-muted); }.metadata-list dd { margin: 0; min-width: 0; overflow-wrap: anywhere; color: var(--snapshot-text); }.metadata-list dd.id-inline-row { overflow-wrap: normal; }
.path-signature-row { display: flex; align-items: center; gap: var(--space-6); min-width: 0; }
.path-signature-prefix { flex-shrink: 0; }
.path-signature-row > .truncated-id { flex: 0 1 auto; min-width: 0; }
:deep(.identity-fields) { grid-template-columns: minmax(0, 1fr); }
.report-path { border: 1px solid var(--snapshot-line); border-radius: var(--radius-md); margin-top: var(--space-8); }.report-path.selected { border-color: var(--snapshot-bar); }.report-path summary { display: flex; flex-wrap: wrap; gap: var(--space-8) var(--space-14); justify-content: space-between; cursor: pointer; padding: var(--space-12); overflow-wrap: anywhere; }.report-path summary span { color: var(--snapshot-muted); font-size: var(--font-size-12); }.report-path-body { padding: 0 var(--space-12) var(--space-12); overflow-wrap: anywhere; }.issue-link { display: inline-block; margin-top: var(--space-12); }
.section-summary { display: flex; justify-content: space-between; align-items: center; gap: var(--space-12); }.section-summary span:first-child { display: grid; gap: var(--space-4); }.section-summary small { color: var(--snapshot-muted); }.threads-body { margin-top: var(--space-14); }.thread-group { padding: var(--space-8) 0; border-bottom: 1px solid var(--snapshot-track); }.thread-group summary { cursor: pointer; }.thread-group ul { max-height: 300px; overflow: auto; }.thread-group li { overflow-wrap: anywhere; }
.raw-report { margin-top: var(--space-14); }.raw-report pre { max-height: 560px; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; background: var(--surface-code); padding: var(--space-12); border-radius: var(--radius-md); }
@media (max-width: 900px) { .report-columns { grid-template-columns: 1fr; } }
@media (max-width: 600px) { .snapshot-grid { grid-template-columns: 1fr; } }
.embedded .report-columns { grid-template-columns: minmax(0,1fr); }
.report-columns table { min-width:0; table-layout:fixed; }
.report-columns td,.report-columns th { overflow-wrap:anywhere; white-space:normal; }
.report-columns table th:last-child:nth-child(2) { width:90px; }
.embedded { min-width:0; overflow-wrap:anywhere; }
.report-headline { flex-wrap:wrap; overflow-wrap:anywhere; }
.embedded :deep(.detail-tabs button) { padding:0 var(--space-10); }
.report-panel > .panel-header { padding:0 0 var(--space-12); }
</style>
