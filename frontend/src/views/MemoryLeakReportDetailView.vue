<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, type LocationQueryRaw } from 'vue-router'
import { memoryLeakApi } from '../api/memoryLeakApi'
import AppLayout from '../components/AppLayout.vue'
import EventIdentityFields from '../components/EventIdentityFields.vue'
import MemoryLeakPathChain from '../components/MemoryLeakPathChain.vue'
import StatusMessage from '../components/StatusMessage.vue'
import { createJankQueryRegion } from '../composables/useJankQuery'
import type { MemoryLeakReportDetail } from '../types/memoryLeak'
import { formatDateTime, formatNumber } from '../utils/format'
import { groupMemoryLeakThreads, highlightedMemoryLeakMetrics, parseMemoryLeakNumber } from '../utils/memoryLeakReport'

/** 当前路由。 */
const route = useRoute()
/** 当前应用身份。 */
const appId = computed(() => String(route.params.appId))
/** 当前报告事件身份。 */
const eventId = computed(() => String(route.params.eventId))
/** 独立请求区域，避免路由变化后旧响应覆盖当前报告。 */
const detail = createJankQueryRegion<MemoryLeakReportDetail>()
/** 原始 JSON 展开状态。 */
const rawExpanded = ref(false)
/** 线程区域展开状态。 */
const threadsExpanded = ref(false)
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
const running = computed(() => objectValue(detail.data.value?.report?.runningInfo))
/** 当前报告的转储触发原因。 */
const dumpReason = computed(() => detail.data.value?.dumpReason || textValue(running.value.dumpReason))
/** 应突出的运行时字段。 */
const highlights = computed(() => highlightedMemoryLeakMetrics(dumpReason.value))
/** SDK 上报的大对象集合。 */
const objects = computed(() => objectList(detail.data.value?.report?.leakObjects))
/** SDK 上报的类实例统计。 */
const classes = computed(() => objectList(detail.data.value?.report?.classInfos))
/** 所有线程名称分组。 */
const groups = computed(() => groupMemoryLeakThreads(running.value.threadList))
/** 当前可见的线程名称分组。 */
const visibleGroups = computed(() => showAllGroups.value ? groups.value : groups.value.slice(0, 8))
/** 仅展开原文时执行 JSON 格式化。 */
const rawJson = computed(() => rawExpanded.value && detail.data.value ? JSON.stringify(detail.data.value.report, null, 2) : '')
/** 从问题详情进入时记住原问题，不能把列表筛选签名误认为来源问题。 */
const sourceSignature = computed(() => {
  /** 从路由查询中取得来源签名。 */
  const value = route.query.issueSignature
  return Array.isArray(value) ? value[0] : value
})
/** 应用报告列表使用独立来源标记。 */
const fromReportList = computed(() => {
  /** 对重复查询参数只读取首个值。 */
  const value = route.query.fromReportList
  return (Array.isArray(value) ? value[0] : value) === '1'
})
/** 返回上级页面时保留的筛选。 */
const returnQuery = computed<LocationQueryRaw>(() => {
  /** 剔除报告页私有的来源签名。 */
  const query: LocationQueryRaw = { ...route.query }
  delete query.issueSignature
  delete query.fromReportList
  return query
})
/** 按来源优先返回问题详情、应用报告列表或问题列表。 */
const backTarget = computed(() => sourceSignature.value
  ? { name: 'memory-leak-issue-detail', params: { appId: appId.value, signature: sourceSignature.value }, query: returnQuery.value }
  : fromReportList.value
  ? { name: 'memory-leak-reports', params: { appId: appId.value }, query: returnQuery.value }
  : { name: 'memory-leaks', params: { appId: appId.value }, query: returnQuery.value })
/** 返回入口的页面名称。 */
const backLabel = computed(() => sourceSignature.value ? '问题详情' : fromReportList.value ? '内存报告列表' : '问题列表')

/** 跳转另一条问题时从该问题的第一页开始，原问题则保留页码。 */
function issueTarget(signature: string) {
  return { name: 'memory-leak-issue-detail', params: { appId: appId.value, signature },
    query: { ...returnQuery.value, reportPage: signature === sourceSignature.value ? returnQuery.value.reportPage : '1' } }
}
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
  const value = detail.data.value
  return value ? [
    ['包名', value.packageName], ['应用版本', value.appVersion], ['versionCode', value.versionCode],
    ['进程名', value.processName],
    ['环境', value.environment], ['渠道', value.channel], ['buildId', value.buildId],
    ['机型', value.deviceModel], ['厂商', value.manufacturer], ['SDK 版本', value.sdkInt],
    ['发生时间', formatDateTime(value.occurredAt)], ['接收时间', formatDateTime(value.receivedAt)],
  ] : []
})

/** 加载单份报告并记录结果，不输出报告正文。 */
async function load(): Promise<void> {
  await detail.run(async (signal) => {
    try {
      /** 后端返回的报告详情。 */
      const result = await memoryLeakApi.report(appId.value, eventId.value, signal)
      console.debug('[MemoryLeakReportDetail] 报告已加载', { paths: result.paths.length })
      return result
    } catch (error) {
      if (!(error instanceof DOMException && error.name === 'AbortError')) console.warn('[MemoryLeakReportDetail] 报告加载失败', error)
      throw error
    }
  })
}
/** 跟踪线程区的原生折叠状态。 */
function toggleThreads(event: Event): void { threadsExpanded.value = (event.target as HTMLDetailsElement).open }
/** 跟踪原文折叠状态，避免关闭时格式化大对象。 */
function toggleRaw(event: Event): void { rawExpanded.value = (event.target as HTMLDetailsElement).open }
/** 复制原始报告文本。 */
async function copyJson(): Promise<void> {
  try {
    await navigator.clipboard.writeText(rawJson.value)
    console.debug('[MemoryLeakReportDetail] 已复制原始报告')
  } catch (error) {
    console.warn('[MemoryLeakReportDetail] 复制原始报告失败', error)
  }
}

watch(() => route.fullPath, () => { detail.reset(); rawExpanded.value = false; threadsExpanded.value = false; showAllGroups.value = false; void load() }, { immediate: true })
watch(() => detail.data.value, (value) => {
  /** 兼容转储原因只存在于原始报告中的情况。 */
  const info = objectValue(value?.report?.runningInfo)
  threadsExpanded.value = value?.dumpReason === 'reason_thread_oom' || info.dumpReason === 'reason_thread_oom' || (Boolean(value) && groupMemoryLeakThreads(info.threadList).length === 0)
})
onBeforeUnmount(detail.cancel)
</script>

<template>
  <AppLayout :app-id="appId">
    <div class="breadcrumb"><RouterLink :to="backTarget">{{ backLabel }}</RouterLink><span class="breadcrumb-separator">/</span><span>报告详情</span></div>
    <header class="page-header"><div><h1>内存报告详情</h1><p class="subtitle"><code>{{ eventId }}</code><template v-if="detail.data.value"> · {{ formatDateTime(detail.data.value.occurredAt) }}</template></p></div><RouterLink class="button" :to="backTarget">返回{{ backLabel }}</RouterLink></header>
    <StatusMessage v-if="detail.error.value" kind="error" :message="detail.error.value" @retry="load" />
    <StatusMessage v-else-if="detail.loading.value" kind="loading" message="正在加载报告详情…" />
    <StatusMessage v-else-if="!detail.data.value" kind="empty" message="没有报告数据" />
    <template v-else>
      <div class="report-headline"><span class="badge badge-warning">{{ dumpReason }}</span><span>页面：{{ detail.data.value.scene || textValue(running.currentPage) }}</span></div>
      <div class="report-columns">
        <section class="panel report-panel"><div class="panel-header"><div><h2>运行时快照</h2><p>SDK 报告的现场状态</p></div></div><div class="snapshot-grid"><div v-for="metric in metrics" :key="metric.key" class="snapshot-card" :class="{ highlighted: highlights.includes(metric.key) }" :data-metric="metric.key"><span>{{ metric.label }}</span><strong>{{ metricValue(running[metric.key], metric.unit) }}</strong></div></div></section>
        <section class="panel report-panel"><div class="panel-header"><div><h2>事件元数据</h2><p>标识、版本与设备信息</p></div></div><dl class="metadata-list"><div v-for="entry in metadata" :key="String(entry[0])"><dt>{{ entry[0] }}</dt><dd>{{ textValue(entry[1]) }}</dd></div></dl><EventIdentityFields :app-id="appId" :occurred-at="detail.data.value.occurredAt" :key="detail.data.value.eventId" :anonymous-device-id="detail.data.value.anonymousDeviceId" :session-id="detail.data.value.sessionId" :process-id="detail.data.value.processId ?? null" /></section>
      </div>

      <section class="panel report-panel report-section" aria-label="疑似问题"><div class="panel-header"><div><h2>疑似问题</h2><p>报告中的引用链按 SDK 原始顺序展示</p></div><span class="badge">{{ detail.data.value.paths.length }} 条</span></div>
        <StatusMessage v-if="!detail.data.value.paths.length" kind="empty" message="该报告没有疑似问题引用链" />
        <details v-for="path in detail.data.value.paths" :key="path.signature" class="report-path" :open="path.signature === sourceSignature" :class="{ selected: path.signature === sourceSignature }"><summary><strong>{{ path.path[path.path.length - 1]?.reference || '未知类名' }}</strong><span>{{ path.leakReason || '未知原因' }} · {{ path.path.length }} 个节点</span></summary><div class="report-path-body"><p>GC Root：{{ path.gcRoot || '—' }} · Signature：<code>{{ path.signature }}</code></p><MemoryLeakPathChain :path="path.path" :package-name="detail.data.value.packageName" /><RouterLink class="link-button issue-link" :to="issueTarget(path.signature)">查看问题详情</RouterLink></div></details>
      </section>

      <div class="report-columns report-section"><section class="panel report-panel" aria-label="大对象"><div class="panel-header"><div><h2>大对象</h2><p>size 为 SDK 原值，不换算为内存字节</p></div></div><div v-if="objects.length" class="table-wrap"><table class="data-table"><thead><tr><th>类名</th><th>objectId</th><th>size（SDK 原值）</th><th>说明</th></tr></thead><tbody><tr v-for="(item, index) in objects" :key="index"><td>{{ textValue(item.className) }}</td><td>{{ textValue(item.objectId) }}</td><td>{{ textValue(item.size) }}</td><td>{{ textValue(item.extDetail) }}</td></tr></tbody></table></div><StatusMessage v-else kind="empty" message="没有大对象数据" /></section>
        <section class="panel report-panel" aria-label="类实例统计"><div class="panel-header"><div><h2>类实例统计</h2><p>SDK 提供的类名及实例数</p></div></div><div v-if="classes.length" class="table-wrap"><table class="data-table"><thead><tr><th>类名</th><th>实例数</th></tr></thead><tbody><tr v-for="(item, index) in classes" :key="index"><td>{{ textValue(item.className) }}</td><td>{{ textValue(item.instanceCount) }}</td></tr></tbody></table></div><StatusMessage v-else kind="empty" message="没有类实例统计" /></section></div>

      <details class="panel report-panel report-section" aria-label="线程分组" :open="threadsExpanded" @toggle="toggleThreads"><summary class="section-summary"><span><strong>线程分组</strong><small>按名称前缀归组，保留完整线程名</small></span><span class="badge">{{ groups.length ? `${groups.reduce((total, group) => total + group.threads.length, 0)} 个线程` : '无数据' }}</span></summary><div class="threads-body"><StatusMessage v-if="!groups.length" kind="empty" message="没有线程列表数据" /><template v-else><details v-for="group in visibleGroups" :key="group.name" class="thread-group"><summary>{{ group.name }}-* ×{{ group.threads.length }}</summary><ul><li v-for="(thread, index) in group.threads" :key="index"><code>{{ thread }}</code></li></ul></details><button v-if="groups.length > 8" class="link-button" type="button" @click="showAllGroups = !showAllGroups">{{ showAllGroups ? '收起其他分组' : `展开其他 ${groups.length - 8} 组` }}</button></template></div></details>
      <details class="panel report-panel report-section" aria-label="原始报告" @toggle="toggleRaw"><summary class="section-summary"><span><strong>原始报告 JSON</strong><small>查看 SDK 接收原文</small></span></summary><div v-if="rawExpanded" class="raw-report"><button class="button" type="button" @click="copyJson">复制 JSON</button><pre>{{ rawJson }}</pre></div></details>
    </template>
  </AppLayout>
</template>

<style scoped>
.report-headline { display: flex; align-items: center; gap: 12px; margin: 12px 0 16px; color: #53677e; font-size: 13px; }
.report-columns { display: grid; grid-template-columns: minmax(0, 1.5fr) minmax(280px, 1fr); gap: 16px; }
.report-panel { min-width: 0; padding: 18px; }
.report-section { margin-top: 16px; }
.snapshot-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.snapshot-card { display: grid; gap: 8px; min-height: 76px; padding: 11px; border: 1px solid #e2e9f1; border-radius: 8px; background: #f8fafc; overflow-wrap: anywhere; }
.snapshot-card span { font-size: 12px; color: #64748b; }.snapshot-card strong { font-size: 16px; color: #203954; }
.snapshot-card.highlighted { border-color: #e7b660; background: #fff8e9; box-shadow: inset 0 0 0 1px #e7b660; }
.metadata-list { display: grid; gap: 0; margin: 0; }.metadata-list div { display: grid; grid-template-columns: 90px 1fr; gap: 10px; padding: 7px 0; border-bottom: 1px solid #edf1f5; font-size: 12px; }.metadata-list dt { color: #718096; }.metadata-list dd { margin: 0; overflow-wrap: anywhere; color: #283d54; }
:deep(.identity-fields) { grid-template-columns: minmax(0, 1fr); }
.report-path { border: 1px solid #e2e9f1; border-radius: 8px; margin-top: 8px; }.report-path.selected { border-color: #82afd9; }.report-path summary { display: flex; flex-wrap: wrap; gap: 8px 14px; justify-content: space-between; cursor: pointer; padding: 12px; overflow-wrap: anywhere; }.report-path summary span { color: #718096; font-size: 12px; }.report-path-body { padding: 0 12px 12px; overflow-wrap: anywhere; }.issue-link { display: inline-block; margin-top: 12px; }
.section-summary { display: flex; justify-content: space-between; align-items: center; gap: 12px; cursor: pointer; }.section-summary span:first-child { display: grid; gap: 4px; }.section-summary small { color: #718096; }.threads-body { margin-top: 14px; }.thread-group { padding: 8px 0; border-bottom: 1px solid #edf1f5; }.thread-group summary { cursor: pointer; }.thread-group ul { max-height: 300px; overflow: auto; }.thread-group li { overflow-wrap: anywhere; }
.raw-report { margin-top: 14px; }.raw-report pre { max-height: 560px; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; background: #f6f8fb; padding: 12px; border-radius: 8px; }
@media (max-width: 900px) { .report-columns { grid-template-columns: 1fr; } }
@media (max-width: 600px) { .snapshot-grid { grid-template-columns: 1fr; } }
</style>
