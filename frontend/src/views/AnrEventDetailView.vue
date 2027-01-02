<script setup lang="ts">
import EventAnalysisPanel from '../components/EventAnalysisPanel.vue'
import AppBadge from '../components/common/AppBadge.vue'
import AppButton from '../components/common/AppButton.vue'
import { parseVersionOrigin, versionOrigin } from '../utils/versionReturn'
import IssueTrackingPanel from '../components/IssueTrackingPanel.vue'
import type { IssueKey } from '../types/issueTracking'
import { useAppStore } from '../stores/apps'
import AnalysisReturn from '../components/AnalysisReturn.vue'
import CopyableValue from '../components/CopyableValue.vue'
import TruncatedId from '../components/TruncatedId.vue'
import ReportListToggle from '../components/ReportListToggle.vue'
import { computed, reactive, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { anrApi } from '../api/anrApi'
import { errorMessage, isAbortError } from '../api/http'
import AnrStackPanel from '../components/AnrStackPanel.vue'
import AnrDispatchTimelinePanel from '../components/AnrDispatchTimelinePanel.vue'
import AnrPrecursorJankPanel from '../components/AnrPrecursorJankPanel.vue'
import AppLayout from '../components/AppLayout.vue'
import DetailTabs from '../components/DetailTabs.vue'
import DiagnosticLogcat from '../components/DiagnosticLogcat.vue'
import DiagnosticMemory from '../components/DiagnosticMemory.vue'
import DiagnosticOpenFiles from '../components/DiagnosticOpenFiles.vue'
import DiagnosticProcess from '../components/DiagnosticProcess.vue'
import EventIdentityFields from '../components/EventIdentityFields.vue'
import StatusMessage from '../components/StatusMessage.vue'
import { useSessionStore } from '../stores/session'
import type { AnrEventDetail, AnrTextPartition, AnrOverview, AnrEventSummary, AnrFilters } from '../types/anr'
import { createJankCursorQuery, createJankQueryRegion } from '../composables/useJankQuery'
import { anrSourceLabel, anrFiltersToQuery, parseAnrFilters, anrPage } from '../utils/anrQuery'
import { formatDateTime } from '../utils/format'

/** 应用和事件身份始终由路由提供。 */
const route = useRoute()
/** 替换详情历史。 */
const router = useRouter()
/** 登录会话。 */
const session = useSessionStore()
/** 当前授权应用。 */
const appId = computed(() => String(route.params.appId))
/** 返回链接只由当前应用和合法的对比快照构造。 */
const versionBack = computed(() => parseVersionOrigin(route.query, appId.value))
/** 切换现场时仅延续校验后的快照。 */
const versionSource = computed(() => versionBack.value ? versionOrigin(versionBack.value.query) : {})
/** 旧地址优先取路径身份，问题地址取指定上报。 */
const eventId = computed(() => String(route.params.eventId || route.query.eventId || ''))
/** 当前事件现场。 */
const event = ref<AnrEventDetail | null>(null)
/** 仅同应用、同路由正式组加载下一条上报时保留已确认的身份。 */
const trackingIssue = computed<IssueKey | null>((previous) => {
  // 直达事件及重新归组以实际返回值为准。
  const item = event.value
  if (!item) {
    return loading.value && previous?.appId === appId.value && previous.fingerprint === route.params.fingerprint
      ? previous : null
  }
  return item.group.status === 'formal' && item.group.fingerprintVersion === 'anr-v1'
    && /^[a-f0-9]{64}$/.test(item.group.fingerprint)
    ? { appId: appId.value, module: 'anr', fingerprintVersion: 'anr-v1', fingerprint: item.group.fingerprint } : null
})
/** 只读取当前应用的成员角色。 */
const apps = useAppStore()
/** 应用切换时旧角色不生效。 */
const analysisRole = computed(() => apps.apps.find(app => app.appId === appId.value)?.role ?? null)
/** 详情读取状态。 */
const loading = ref(false)
/** 当前诊断错误。 */
const error = ref<string | null>(null)
/** 认证失效后禁止恢复旧结果。 */
const authInvalidated = ref(false)
/** 当前选中的详情分区；事件切换后回到主线程 Java 栈。 */
const activeTab = ref('main')
/** ANR 详情分区按钮列表，顺序与采集现场一致。 */
const detailTabs = [
  { key: 'main', label: '主线程 Java 栈' },
  { key: 'dispatch', label: '消息调度时序图' },
  { key: 'trace', label: '系统 trace' },
  { key: 'anrInfo', label: 'ANR_INFO' },
  { key: 'logcat', label: '日志' },
  { key: 'memory', label: '内存快照' },
  { key: 'openFiles', label: 'FD 信息' },
  { key: 'process', label: '进程信息' },
  { key: 'analysis', label: 'AI分析' },
] as const
// 更换事件后不沿用上一个事件的分区选择。
watch(() => eventId.value, () => { activeTab.value = 'main' })
/** 详情请求序号。 */
let token = 0
/** 可取消的详情请求。 */
let controller: AbortController | null = null

/** 独立的左栏统计及游标。 */
const stats = reactive(createJankQueryRegion<AnrOverview>())
/** 只按事件身份去重。 */
const reports = reactive(createJankCursorQuery<AnrEventSummary>(row => row.eventId))
/** 手动收起只隐藏 DOM。 */
const collapsed = ref(false)
/** 固定的问题窗口。 */
const scope = ref<AnrFilters | null>(null)
/** 路由指定问题。 */
const fingerprint = computed(() => String(route.params.fingerprint ?? ''))
/** 来源只允许概述和列表。 */
const fromIssues = computed(() => route.query.origin === 'issues')
/** 返回时去掉事件、问题以及不受信任的参数。 */
const back = computed(() => ({
  name: fromIssues.value ? 'anr-issues' : 'anr-list', params: { appId: appId.value },
  query: { ...anrFiltersToQuery(scope.value ?? parseAnrFilters(route.query)), ...(fromIssues.value ? anrPage(route.query) : {}) },
}))
/** 显式直达事件在列表外时继续显示原现场。 */
const notice = computed(() => {
  if (!event.value || !scope.value) return ''
  if (event.value.group.fingerprint !== scope.value.fingerprint) return '该事件归组已变化，当前仍展示指定现场。'
  /** 按发生毫秒判定是否在已提交窗口中。 */
  const time = Date.parse(event.value.metadata.occurredAt)
  if (time < Date.parse(scope.value.from) || time >= Date.parse(scope.value.to)) return '指定事件在当前时间范围外。'
  if (!reports.loading && !reports.items.some(row => row.eventId === eventId.value)) return '指定事件不在已加载记录中。'
  return ''
})

/** 查询整个问题的统计，不依赖首批条数。 */
function loadStats() {
  if (scope.value) void stats.run(signal => anrApi.overview(appId.value, scope.value!, signal))
}

/** 首屏和续页共享固定窗口。 */
async function readPage(cursor: string | undefined, signal: AbortSignal) {
  /** 同组上报页。 */
  const page = await anrApi.events(appId.value, scope.value!, cursor, signal)
  return { items: page.events, nextCursor: page.nextCursor }
}

/** 替换当前历史记录，返回一步即可恢复来源。 */
function select(id: string) {
  if (!scope.value || id === eventId.value) return
  void router.replace({ name: 'anr-issue-events', params: { appId: appId.value, fingerprint: scope.value.fingerprint },
    query: { ...back.value.query, ...versionSource.value, origin: fromIssues.value ? 'issues' : 'overview', eventId: id } })
}

/** 仅在没有直达身份时选择第一条。 */
async function loadReports() {
  if (!scope.value) return
  /** 避免重试或切换后使用旧批次。 */
  const current = scope.value
  await reports.load(readPage)
  if (scope.value === current && !eventId.value && reports.items.length) select(reports.items[0].eventId)
}

/** 初始化或恢复左栏，切换右栏不清空已加载页。 */
function openScope(filters: AnrFilters, fp: string) {
  scope.value = { ...filters, fingerprint: fp }
  loadStats()
  void loadReports()
}

/** 应用、筛选和指纹变化时才需要重置左栏。 */
function clearScope() {
  scope.value = null
  stats.reset()
  reports.reset()
  collapsed.value = false
}

/** 已打开问题的应用标识。 */
let currentApp = ''
/** 直达事件独立读取，有绝对时间窗与问题时两栏并行。 */
function refresh() {
  if (authInvalidated.value) return
  /** 规范化路由筛选。 */
  const filters = parseAnrFilters(route.query)
  /** 精确比较已提交范围。 */
  const same = currentApp === appId.value && fingerprint.value && scope.value?.fingerprint === fingerprint.value
    && JSON.stringify(anrFiltersToQuery(scope.value)) === JSON.stringify(anrFiltersToQuery(filters))
  if (!same) {
    clearScope()
    currentApp = appId.value
    if (fingerprint.value && (!eventId.value || (route.query.from && route.query.to))) {
      openScope(filters, fingerprint.value)
    }
  }
  if (eventId.value) void load()
  else {
    token++
    controller?.abort()
    event.value = null
    error.value = null
    loading.value = false
  }
}

/** 路由变化后取消旧请求，并禁止迟到结果覆盖当前事件。 */
async function load(): Promise<void> {
  if (authInvalidated.value) return
  /** 仅最后一次选择可以刷新诊断。 */
  const requestToken = ++token
  controller?.abort()
  controller = new AbortController()
  event.value = null
  error.value = null
  loading.value = true
  try {
    /** 单独按事件授权。 */
    const result = await anrApi.event(appId.value, eventId.value, controller.signal)
    if (requestToken === token) {
      event.value = result
      if (!scope.value) {
        // 旧事件地址缺省以发生时间后 1 毫秒作为右端点。
        openScope(parseAnrFilters(route.query, Date.parse(result.metadata.occurredAt) + 1), fingerprint.value || result.group.fingerprint)
      }
      console.info('[AnrEventDetailView] ANR 详情已加载')
    }
  } catch (failure) {
    if (requestToken === token && !isAbortError(failure)) {
      error.value = errorMessage(failure)
      console.warn('[AnrEventDetailView] ANR 详情加载失败')
    }
  } finally {
    if (requestToken === token) loading.value = false
  }
}

/** 明确区分缺失、失败与截断。 */
function partitionText(part: AnrTextPartition | null | undefined): string {
  if (!part) return '未采集'
  const labels: Record<string, string> = { ok: '采集成功', partial: '部分采集', unavailable: '不可用', skipped: '已跳过' }
  const reasons: Record<string, string> = { permission_denied: '权限受限', timeout: '采集超时', io_error: '读取失败',
    interrupted: '采集被中断', not_found: '系统未提供', ambiguous: '归属不明确', size_limit: '大小受限', unsupported: '系统不支持' }
  return `${labels[part.status] ?? '状态未知'}${part.reason ? ` · ${reasons[part.reason] ?? part.reason}` : ''}${part.truncated ? ' · 已截断' : ''}`
}

/** 显示有效的原进程采集时间。 */
function captureTime(value: number | null | undefined): string {
  if (value == null || !Number.isFinite(value)) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '—' : formatDateTime(date.toISOString())
}

/** 会话失效后立即清空原始现场。 */
function invalidate(): void {
  clearScope()
  authInvalidated.value = true
  token++
  controller?.abort()
  event.value = null
  loading.value = false
  error.value = null
}

watch(() => route.fullPath, refresh, { immediate: true })
window.addEventListener('apm:auth-expired', invalidate)
watch(() => session.isAuthenticated, (authenticated, previous) => {
  if (!authenticated && previous) invalidate()
  else if (authenticated && !previous && authInvalidated.value) { authInvalidated.value = false; refresh() }
}, { flush: 'sync' })
onBeforeUnmount(() => {
  clearScope()
  window.removeEventListener('apm:auth-expired', invalidate)
  token++
  controller?.abort()
})
</script>

<template>
  <AppLayout :app-id="appId">
    <div class="breadcrumb">
      <RouterLink :to="{ name: 'anr-list', params: { appId }, query: back.query }">ANR</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <RouterLink :to="{ name: 'anr-issues', params: { appId }, query: back.query }">问题列表</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <span>问题详情</span>
    </div>
    <header class="page-header">
      <div><h1>ANR 问题详情</h1><p v-if="event" class="subtitle">{{ event.group.summary }} · {{ event.group.fingerprintVersion }}</p></div>
      <RouterLink v-if="versionBack" class="button" :to="versionBack">返回版本分析</RouterLink>
      <AnalysisReturn v-else :app-id="appId">
        <RouterLink class="button" :to="back">返回{{ fromIssues ? '问题列表' : '概述' }}</RouterLink>
      </AnalysisReturn>
    </header>
    <div class="anr-workspace" :class="{ collapsed }">
      <div v-if="!authInvalidated" class="anr-rail">
        <ReportListToggle class="rail-toggle" controls="anr-reports" :expanded="!collapsed" @toggle="collapsed = !collapsed" />
        <aside id="anr-reports" v-show="!collapsed" class="panel">
          <StatusMessage v-if="stats.error" kind="error" :message="stats.error" @retry="loadStats" />
          <p v-else-if="stats.loading" class="subtitle">统计加载中…</p>
          <h2 v-else-if="stats.data">{{ stats.data.eventCount }} 次 · {{ stats.data.deviceCount }} 台设备</h2>
          <StatusMessage v-if="reports.error" kind="error" :message="reports.error" @retry="loadReports" />
          <p v-else-if="reports.loading" class="subtitle">正在读取上报…</p>
          <p v-else-if="scope && !reports.items.length" class="notice">当前问题已无上报，请返回调整筛选。</p>
          <div class="report-scroll">
            <button v-for="row in reports.items" :key="row.eventId" class="report" :aria-pressed="row.eventId === eventId"
              :aria-label="formatDateTime(row.occurredAt) + ' ' + row.eventId" @click="select(row.eventId)">
              <strong>{{ formatDateTime(row.occurredAt) }}</strong>
              <span>{{ anrSourceLabel(row.source) }}</span>
              <span class="report-id-line"><span class="report-id-label">{{ row.appVersion }} ({{ row.versionCode }}) ·</span><TruncatedId :focusable="false" :value="row.buildId" /></span>
              <span>{{ row.deviceModel }} · Android {{ row.osVersion }}</span>
              <TruncatedId :focusable="false" :value="row.anonymousDeviceId" class="report-device-id" />
            </button>
            <StatusMessage v-if="reports.appendError" kind="error" :message="reports.appendError"
              :action-label="reports.cursorInvalid ? '重新查询' : '重试'" @retry="reports.cursorInvalid ? loadReports() : reports.loadMore(readPage)" />
            <AppButton v-else-if="reports.nextCursor" :disabled="reports.loadingMore" @click="reports.loadMore(readPage)">加载更多</AppButton>
          </div>
        </aside>
      </div>
      <div class="diagnosis">
        <p v-if="notice" class="notice notice-warning">{{ notice }}</p>
        <p v-if="event" class="subtitle id-inline-row"><span class="event-id-label">事件 ID</span><TruncatedId :value="eventId" /><CopyableValue button-only label="事件 ID" :value="eventId" /></p>
        <IssueTrackingPanel v-if="!authInvalidated && (event || trackingIssue)" v-show="!!event"
          :issue="trackingIssue" :version-source="versionSource" :role="analysisRole" :sample="event?.metadata ?? undefined" />
        <div v-if="authInvalidated" class="notice notice-warning" role="status">登录状态已失效，请重新登录。</div>
        <StatusMessage v-else-if="error" kind="error" :message="error" @retry="load" />
        <StatusMessage v-else-if="loading" kind="loading" message="正在加载 ANR 详情…" />
        <template v-else-if="event">
          <section class="panel detail-card event-context" :key="event.metadata.eventId">
            <h2>事件信息 · {{ formatDateTime(event.metadata.occurredAt) }} · {{ event.metadata.appVersion }} · {{ anrSourceLabel(event.anr.source) }}</h2>
            <p>发生时间和身份来自原进程，诊断分区按实际采集状态展示。</p>
            <dl class="meta-grid"><div class="meta-item"><dt>发生时间</dt><dd>{{ formatDateTime(event.metadata.occurredAt) }}</dd></div><div class="meta-item"><dt>应用版本 / 构建</dt><dd class="id-inline-row"><span class="version-prefix">{{ event.metadata.appVersion }} /</span><TruncatedId :value="event.metadata.buildId" /></dd></div><div class="meta-item"><dt>设备 / 系统</dt><dd>{{ event.metadata.deviceModel }} / Android {{ event.metadata.osVersion }}</dd></div><div class="meta-item"><dt>前后台</dt><dd>{{ event.anr.foreground == null ? '未知' : event.anr.foreground ? '前台' : '后台' }}</dd></div><div class="meta-item"><dt>消息时间差</dt><dd>{{ event.anr.messageWhenMillis == null ? '—' : `${event.anr.messageWhenMillis} ms` }}</dd></div><div class="meta-item"><dt>队首消息</dt><dd>{{ event.anr.message ?? '—' }}</dd></div></dl>
            <EventIdentityFields :app-id="appId" :occurred-at="event.metadata.occurredAt" :key="event.metadata.eventId" :anonymous-device-id="event.metadata.anonymousDeviceId" :session-id="event.metadata.sessionId" :process-id="event.metadata.processId" />
          </section>
          <DetailTabs v-model="activeTab" :tabs="detailTabs" id-prefix="anr-detail" />
          <AnrStackPanel :package-name="event.metadata.packageName" v-show="activeTab === 'main'" :key="`${appId}-${event.metadata.eventId}-main`" id="anr-detail-panel-main" role="tabpanel" aria-labelledby="anr-detail-tab-main" tabindex="0" title="主线程 Java 栈" :event-id="event.metadata.eventId" :raw="event.anr.mainThreadStack" :truncated="event.anr.mainThreadStackTruncated" :view="event.mainThreadJava" />
          <div
            v-show="activeTab === 'dispatch'"
            id="anr-detail-panel-dispatch"
            role="tabpanel"
            aria-labelledby="anr-detail-tab-dispatch"
            tabindex="0"
          >
            <AnrDispatchTimelinePanel
              :key="`${event.metadata.eventId}-dispatch`"
              :active="activeTab === 'dispatch'"
              :timeline="event.anr.dispatchTimeline"
              :message="event.anr.message"
              :message-when-millis="event.anr.messageWhenMillis"
            />
            <AnrPrecursorJankPanel
              :key="`${appId}-${event.metadata.eventId}-precursor-janks`"
              :app-id="appId"
              :event-id="event.metadata.eventId"
              :active="activeTab === 'dispatch'"
              :occurred-at="event.metadata.occurredAt"
              :captured-at="event.anr.dispatchTimeline?.capturedAt"
              :anonymous-device-id="event.metadata.anonymousDeviceId"
              :process-id="event.metadata.processId"
            />
          </div>
          <AnrStackPanel :package-name="event.metadata.packageName" v-show="activeTab === 'trace'" :key="`${appId}-${event.metadata.eventId}-trace`" id="anr-detail-panel-trace" role="tabpanel" aria-labelledby="anr-detail-tab-trace" tabindex="0" title="系统 trace（采集片段）" :event-id="event.metadata.eventId" :raw="event.anr.trace?.text" :truncated="event.anr.trace?.truncated" :part="event.anr.trace" :view="event.traceJava" trace />
          <section v-show="activeTab === 'anrInfo'" id="anr-detail-panel-anrInfo" class="panel detail-card anr-info" role="tabpanel" aria-labelledby="anr-detail-tab-anrInfo" tabindex="0"><div class="panel-header"><div><h2>ANR_INFO</h2><p>系统进程错误状态提供的详细说明。<template v-if="event.anr.anrInfo?.capturedAt != null"> 采集于 {{ captureTime(event.anr.anrInfo.capturedAt) }}。</template></p></div><AppBadge>{{ partitionText(event.anr.anrInfo) }}</AppBadge></div><pre v-if="event.anr.anrInfo?.text" class="anr-pre">{{ event.anr.anrInfo.text }}</pre><p v-else class="subtitle">未取得可展示的系统说明。</p></section>
          <DiagnosticLogcat v-show="activeTab === 'logcat'" id="anr-detail-panel-logcat" role="tabpanel" aria-labelledby="anr-detail-tab-logcat" tabindex="0" :logcat="event.anr.diagnostics?.logcat ?? null" />
          <DiagnosticMemory v-show="activeTab === 'memory'" id="anr-detail-panel-memory" role="tabpanel" aria-labelledby="anr-detail-tab-memory" tabindex="0" :memory="event.anr.diagnostics?.memory ?? null" />
          <DiagnosticOpenFiles v-show="activeTab === 'openFiles'" id="anr-detail-panel-openFiles" role="tabpanel" aria-labelledby="anr-detail-tab-openFiles" tabindex="0" :open-files="event.anr.diagnostics?.openFiles ?? null" />
          <div v-show="activeTab === 'analysis'" id="anr-detail-panel-analysis" role="tabpanel"
            aria-labelledby="anr-detail-tab-analysis" tabindex="0">
            <EventAnalysisPanel v-if="activeTab === 'analysis'" event-type="anr" :app-id="appId" :event-id="event.metadata.eventId" />
          </div>
          <DiagnosticProcess v-show="activeTab === 'process'" id="anr-detail-panel-process" role="tabpanel" aria-labelledby="anr-detail-tab-process" tabindex="0" :process="event.anr.diagnostics?.process ?? null" :device="event.anr.diagnostics?.device ?? null" />
        </template>
      </div>
    </div>
  </AppLayout>
</template>

<style scoped>
.page-header .subtitle { overflow-wrap: break-word; }
.anr-workspace { display: grid; grid-template-columns: 265px minmax(0, 1fr); gap: var(--space-22); align-items: start; }
.collapsed { grid-template-columns: 0 minmax(0, 1fr); }
.anr-rail { position: sticky; top: 72px; min-width: 0; height: max(360px, calc(100dvh - 104px)); }
.anr-rail .rail-toggle { left: 100%; }
#anr-reports { height: 100%; display: flex; flex-direction: column; padding: var(--space-14) var(--space-10); }
#anr-reports h2 { font-size: var(--font-size-17); margin: var(--space-2) var(--space-8) var(--space-12); }
.report-scroll { min-height: 0; overflow-y: auto; }
.report { width: 100%; display: grid; gap: var(--space-4); padding: var(--space-12); text-align: left; cursor: pointer; font-size: var(--font-size-13);
  border: 0; border-top: 1px solid var(--line); background: var(--surface); color: var(--muted-strong); overflow-wrap: break-word; }
.report strong { font-size: var(--font-size-14); color: var(--text-strong); }
.report-id-line { display: inline-flex; align-items: center; gap: var(--space-5); min-width: 0; max-width: 100%; overflow: hidden; }
.report-id-label { flex-shrink: 0; white-space: nowrap; }
.report-id-line > .truncated-id { flex: 0 1 auto; min-width: 0; font-size: var(--font-size-12); }
.report-device-id { font-size: var(--font-size-11); }
.event-id-label, .version-prefix { flex-shrink: 0; white-space: nowrap; }
.report:hover { background: var(--surface-soft); }
.report[aria-pressed=true] { box-shadow: var(--shadow-selected-row); background: var(--primary-soft); color: var(--primary-dark); }
.diagnosis { min-width: 0; overflow-wrap: break-word; }
.diagnosis > p { margin-bottom: var(--space-12); }

.anr-info { margin-top: var(--space-20); }
.anr-pre { max-height: 360px; overflow: auto; padding: var(--space-14); border: 1px solid var(--line); border-radius: var(--radius-md); background: var(--surface-muted); white-space: pre-wrap; overflow-wrap: anywhere; font: var(--font-size-12)/var(--leading-1-6) var(--font-anr); }
</style>
