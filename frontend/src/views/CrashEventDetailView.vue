<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import AppButton from '../components/common/AppButton.vue'
import { parseVersionOrigin, versionOrigin } from '../utils/versionReturn'
import IssueTrackingPanel from '../components/IssueTrackingPanel.vue'
import type { IssueKey } from '../types/issueTracking'
import AnalysisReturn from '../components/AnalysisReturn.vue'
import CopyableValue from '../components/CopyableValue.vue'
import TruncatedId from '../components/TruncatedId.vue'
import ReportListToggle from '../components/ReportListToggle.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import CrashReports from '../components/CrashReports.vue'
import FilterBar from '../components/FilterBar.vue'
import { useRoute, useRouter } from 'vue-router'
import CrashAnalysisPanel from '../components/CrashAnalysisPanel.vue'
import DetailTabs from '../components/DetailTabs.vue'
import DiagnosticLogcat from '../components/DiagnosticLogcat.vue'
import DiagnosticMemory from '../components/DiagnosticMemory.vue'
import DiagnosticOpenFiles from '../components/DiagnosticOpenFiles.vue'
import DiagnosticProcess from '../components/DiagnosticProcess.vue'
import DiagnosticThreads from '../components/DiagnosticThreads.vue'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import AppLayout from '../components/AppLayout.vue'
import EventIdentityFields from '../components/EventIdentityFields.vue'
import StackTrace from '../components/StackTrace.vue'
import NativeCrashPanel from '../components/NativeCrashPanel.vue'
import StatusMessage from '../components/StatusMessage.vue'
import { crashApi, errorMessage, isAbortError } from '../api/crashApi'
import type { CrashFilterForm, CrashEventDetailResponse } from '../types/crash'
import { formatDateTime } from '../utils/format'
import { createDefaultFilters, filtersToQuery, issueOrigin, parseFilters, parseIssueOrigin } from '../utils/query'

/** 当前应用角色只适用于相同 appId，防止切换时沿用其他应用权限。 */
const apps = useAppStore()
/** 当前用户用于创建者取消判断。 */
const session = useSessionStore()
/** 详情和记录共用路由。 */
const route = useRoute()
/** 选择事件通过替换地址同步。 */
const router = useRouter()
/** 当前应用身份。 */
const appId = computed(() => String(route.params.appId))
/** 返回链接只由当前应用和合法的对比快照构造。 */
const versionBack = computed(() => parseVersionOrigin(route.query, appId.value))
/** 切换现场时仅延续校验后的快照。 */
const versionSource = computed(() => versionBack.value ? versionOrigin(versionBack.value.query) : {})
/** 直达路径优先，问题路径允许指定上报。 */
const eventId = computed(() => String(route.params.eventId || route.query.eventId || ''))
/** 直达时从事件确定指纹。 */
const fingerprint = ref('')
/** 原始筛选和路径指纹分开保存。 */
const filters = ref(parseFilters(route.query))
/** 切换事件和折叠不改变记录列表的身份。 */
const scopeKey = computed(() => JSON.stringify([appId.value, fingerprint.value, filters.value]))
/** 左栏默认展开。 */
const expanded = ref(true)
// 新问题或筛选窗口应展示加载、空态及重试入口，单纯折叠不改变请求范围。
watch(scopeKey, () => { expanded.value = true })
/** 右栏切换事件时滚回顶部。 */
const pane = ref<HTMLElement>()
/** 进入详情时的原始位置。 */
const origin = computed(() => parseIssueOrigin(route.query))
/** 切换现场或调整筛选后仍在地址中保留原始位置。 */
const source = computed(() => origin.value ? issueOrigin(origin.value.filters, origin.value.paging) : versionSource.value)
/** 面包屑只向列表传递页码。 */
const overviewTarget = computed(() => ({ name: 'crash-overview', params: { appId: appId.value },
  query: filtersToQuery(origin.value?.filters ?? filters.value) }))
/** 直达事件时沿用原有列表入口。 */
const listTarget = computed(() => ({ name: 'crash-issues', params: { appId: appId.value },
  query: { ...overviewTarget.value.query, ...origin.value?.paging } }))

/** 切换记录时保留列表并避免增加历史记录。 */
function selectEvent(id: string) {
  if (authInvalidated.value || id === eventId.value) return
  void router.replace({ name: 'crash-issue-events', params: { appId: appId.value, fingerprint: fingerprint.value },
    query: { ...filtersToQuery(filters.value), ...source.value, eventId: id } })
}

/** 变更筛选后，不沿用原来的事件选择。 */
function applyFilters(next: CrashFilterForm) {
  void router.push({ name: 'crash-issue-events', params: { appId: appId.value, fingerprint: fingerprint.value },
    query: { ...filtersToQuery(next), ...source.value } })
}

/** 创建与管理权限来自当前应用实时角色，后端独立验证。 */
const analysisRole = computed(() => apps.apps.find(app => app.appId === appId.value)?.role ?? null)
/** Developer 也可创建。 */
const canAnalyze = computed(() => ['OWNER', 'ADMIN', 'DEVELOPER'].includes(analysisRole.value ?? ''))
/** 构建登记与停止核验仅管理员。 */
const canManageAnalysis = computed(() => ['OWNER', 'ADMIN'].includes(analysisRole.value ?? ''))
/** 当前单次现场。 */
const event = ref<CrashEventDetailResponse | null>(null)
/** 仅同应用、同路由正式组加载下一条上报时保留已确认的身份。 */
const trackingIssue = computed<IssueKey | null>((previous) => {
  // 直达事件及重新归组以实际返回值为准。
  const item = event.value
  if (!item) {
    return loading.value && previous?.appId === appId.value && previous.fingerprint === route.params.fingerprint
      ? previous : null
  }
  return item.crashKind === 'jvm' && item.groupingKind === 'resolved' && item.symbolicationStatus === 'symbolicated'
    && item.fingerprintVersion === 'resolved-v1' && /^[a-f0-9]{64}$/.test(item.fingerprint)
    ? { appId: appId.value, module: 'jvm', fingerprintVersion: 'resolved-v1', fingerprint: item.fingerprint } : null
})
/** 单次请求状态。 */
const loading = ref(false)
/** 详情错误。 */
const error = ref<string | null>(null)
/** 认证失效后阻止当前页面重新加载，直到建立新的会话。 */
const authInvalidated = ref(false)
/** 在途详情请求。 */
let controller: AbortController | null = null
/** 隔离过期请求。 */
let requestToken = 0

/** 返回符号化失败原因的中文说明。 */
function symbolicationReason(reason: string | null): string {
  /** 失败原因翻译。 */
  const labels: Record<string, string> = {
    awaiting_processing: '等待后台处理；请确认此 buildId 的 mapping 已上传',
    mapping_missing: '当前 buildId 没有可用 mapping',
    mapping_unavailable: '符号表存储暂时不可用',
    parser_busy: '符号解析资源繁忙，请稍后刷新',
    retrace_failed: 'R8 Retrace 未能完成本次还原',
    output_limit: '还原结果超过响应大小上限',
    native_symbolication_deferred: '等待后台 Native 符号还原',
  }
  return reason ? (labels[reason] ?? reason) : '无失败原因'
}

/** 当前选中的详情分区；事件切换后回到堆栈。 */
const activeTab = ref('stack')
/** JVM 还原堆栈自动换行开关。 */
const wrapRetraceStack = ref(false)
/** 将还原堆栈文本解析为带行号与业务帧标记的行列表。 */
const retraceLines = computed(() => {
  if (event.value?.stack.format !== 'retrace_text') return []
  /** 应用包名用于高亮业务堆栈帧。 */
  const pkg = event.value.packageName?.trim() || ''
  return event.value.stack.content.split('\n').map((text, index) => ({
    lineNumber: index + 1,
    text,
    isApp: Boolean(pkg && text.includes(pkg)),
  }))
})
/** 详情分区按钮列表；本地分析仅 JVM fatal 事件提供。 */
const detailTabs = computed(() => {
  /** 基础分区。 */
  const tabs = [
    { key: 'stack', label: '崩溃堆栈' },
    { key: 'threads', label: '线程快照' },
    { key: 'logcat', label: '日志' },
    { key: 'memory', label: '内存快照' },
    { key: 'openFiles', label: 'FD 信息' },
    { key: 'process', label: '进程信息' },
  ]
  if (event.value?.crashKind === 'jvm' && event.value.fatal) tabs.push({ key: 'analysis', label: '本地分析' })
  return tabs
})
/** 详情仅读取持久化状态，不触发还原。 */
async function load() {
  // 跳转登录页可能被延迟，期间的路由变化和重试不能重新加载旧详情。
  if (authInvalidated.value) return
  /** 本次请求序号。 */
  const token = ++requestToken
  controller?.abort()
  controller = new AbortController()
  event.value = null
  error.value = null
  activeTab.value = 'stack'
  if (pane.value) pane.value.scrollTop = 0
  loading.value = Boolean(eventId.value)
  if (!eventId.value) return
  try {
    /** 选中的完整诊断。 */
    const result = await crashApi.event(appId.value, eventId.value, controller.signal)
    if (token !== requestToken) return
    event.value = result
    if (!route.params.fingerprint) {
      // 上界为开区间，保留事件发生的那一毫秒。
      if (!route.query.from && !route.query.to && Number.isFinite(Date.parse(result.occurredAt))) {
        /** 历史事件的默认查询范围。 */
        const range = createDefaultFilters(new Date(Date.parse(result.occurredAt) + 1))
        filters.value = { ...filters.value, from: range.from, to: range.to }
      }
      fingerprint.value = result.fingerprint
    }
    console.debug('[CrashEventDetailView] 事件详情加载完成')
  } catch (requestError) {
    if (token === requestToken && !isAbortError(requestError)) {
      console.warn('[CrashEventDetailView] 事件详情加载失败')
      error.value = errorMessage(requestError)
    }
  } finally {
    if (token === requestToken) {
      loading.value = false
    }
  }
}

/** 认证失效时立即取消在途请求并清除当前详情，不依赖页面跳转完成。 */
function invalidateDetailForAuth() {
  if (authInvalidated.value) return
  authInvalidated.value = true
  requestToken += 1
  controller?.abort()
  controller = null
  event.value = null
  error.value = null
  loading.value = false
  console.info('[CrashEventDetailView] 会话失效，已清除详情并取消请求')
}

// HTTP 401 事件和主动退出登录都可能先于路由卸载，分别接入同一失效处理。
window.addEventListener('apm:auth-expired', invalidateDetailForAuth)
watch(() => session.isAuthenticated, (authenticated, previouslyAuthenticated) => {
  if (!authenticated && previouslyAuthenticated) {
    invalidateDetailForAuth()
  } else if (authenticated && !previouslyAuthenticated && authInvalidated.value) {
    // 只有建立新会话后才允许重新请求，旧请求仍受原令牌隔离。
    authInvalidated.value = false
    console.info('[CrashEventDetailView] 新会话已建立，重新加载详情')
    void load()
  }
}, { flush: 'sync' })
watch(() => route.fullPath, () => {
  if (!route.params.fingerprint && !route.params.eventId) return
  fingerprint.value = String(route.params.fingerprint || '')
  /** 地址中的已提交条件，切换记录时不覆盖未提交的输入。 */
  const next = parseFilters(route.query)
  if (JSON.stringify(next) !== JSON.stringify(filters.value)) filters.value = next
  void load()
}, { immediate: true })
onBeforeUnmount(() => {
  window.removeEventListener('apm:auth-expired', invalidateDetailForAuth)
  requestToken += 1
  controller?.abort()
})
</script>

<template>
  <AppLayout :app-id="appId" :crash-filters="filters">
    <div class="breadcrumb">
      <RouterLink :to="overviewTarget">崩溃</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <RouterLink :to="listTarget">问题列表</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <span>问题详情</span>
    </div>
    <div v-if="authInvalidated" class="notice notice-warning" role="status">登录状态已失效，请重新登录。</div>
    <template v-else>
      <header class="issue-heading">
        <h1>问题详情</h1>
        <div class="issue-heading-id-wrap">
          <TruncatedId :value="fingerprint" class="issue-heading-id" />
          <CopyableValue button-only label="指纹" :value="fingerprint" />
        </div>
        <div class="issue-heading-actions">
          <RouterLink v-if="versionBack" class="button" :to="versionBack">返回版本分析</RouterLink>
          <AnalysisReturn v-else :app-id="appId">
            <RouterLink v-if="origin && !origin.paging" class="button" :to="overviewTarget">返回概述</RouterLink>
            <RouterLink v-else class="button" :to="listTarget">返回问题列表</RouterLink>
          </AnalysisReturn>
        </div>
      </header>
      <details v-if="fingerprint" class="issue-filter">
        <summary>筛选上报（本地，结束不含）　{{ formatDateTime(filters.from) }} — {{ formatDateTime(filters.to) }}</summary>
        <FilterBar :model-value="filters" fixed-issue hide-interval @submit="applyFilters" />
      </details>
      <section class="panel crash-workspace" :class="{ split: expanded && fingerprint }">
        <div v-if="fingerprint" v-show="expanded" class="crash-rail">
          <CrashReports :key="scopeKey" :app-id="appId"
            :fingerprint="fingerprint" :filters="filters" :selected="eventId" @select="selectEvent" />
        </div>
        <ReportListToggle v-if="fingerprint" controls="crash-reports" :expanded="expanded" @toggle="expanded = !expanded" />
        <article ref="pane" class="crash-pane">
          <div v-if="event && event.fingerprint !== fingerprint" class="notice">
            指定事件已重新归组，右侧仍展示该事件。
            <RouterLink :to="{ name: 'crash-issue-events', params: { appId, fingerprint: event.fingerprint },
              query: { ...filtersToQuery(filters), ...source, eventId } }">查看当前归组</RouterLink>
          </div>
          <IssueTrackingPanel v-if="!authInvalidated && (event || trackingIssue)" v-show="!!event"
            :issue="trackingIssue" :version-source="versionSource" :role="analysisRole" :sample="event ?? undefined" />
          <StatusMessage
            v-if="error"
            kind="error"
            :message="error"
            @retry="load"
          />
          <StatusMessage v-else-if="loading" kind="loading" message="正在加载事件详情…" />

          <template v-else-if="event">
            <div v-if="event.crashKind === 'native'" class="notice notice-info native-info-banner">Native 帧按实际符号来源独立处理；归组仍按构建隔离。</div>
            <div v-if="event.nativeFrameCounts" class="native-frame-summary" aria-label="主栈还原统计">
              <span class="native-frame-label">主栈：</span><span class="native-frame-chip is-success">已还原 {{ event.nativeFrameCounts.symbolicated }}</span><span class="native-frame-sep" aria-hidden="true"> · </span><span class="native-frame-chip is-warning">等待 {{ event.nativeFrameCounts.pending }}</span><span class="native-frame-sep" aria-hidden="true"> · </span><span class="native-frame-chip is-danger">失败 {{ event.nativeFrameCounts.failed }}</span><span class="native-frame-sep" aria-hidden="true"> · </span><span class="native-frame-chip is-neutral">无法处理 {{ event.nativeFrameCounts.notApplicable }}</span>
            </div>
            <div v-else-if="event.symbolicationStatus === 'pending'" class="notice">
              {{ symbolicationReason(event.symbolicationReason) }}。{{ event.crashKind === 'native' ? '以下为待处理的原始 Native 现场。' : '以下为待处理的脱敏原始异常链。' }}
            </div>
            <div v-else-if="event.symbolicationStatus === 'failed'" class="notice notice-warning">
              {{ symbolicationReason(event.symbolicationReason) }}，已保留脱敏原始异常链；上传新的 mapping 可触发重试。
            </div>

            <section class="panel detail-card event-context" :key="appId + eventId">
              <h2>错误详情 · {{ formatDateTime(event.occurredAt) }} · {{ event.appVersion }} · {{ event.exceptionType || event.crashKind }}
                <AppBadge :tone="event.symbolicationStatus === 'symbolicated' ? 'success' : 'warning'">{{ { pending: '待处理', failed: '还原失败', symbolicated: '已还原' }[event.symbolicationStatus] }}</AppBadge>
              </h2>
              <p>包名 {{ event.packageName }}</p>
              <dl class="meta-grid">
                <div class="meta-item"><dt>发生时间</dt><dd>{{ formatDateTime(event.occurredAt) }}</dd></div>
                <div class="meta-item"><dt>接收时间</dt><dd>{{ formatDateTime(event.receivedAt) }}</dd></div>
                <div class="meta-item"><dt>崩溃类型</dt><dd>{{ event.crashKind === 'native' ? 'Native' : 'JVM' }}</dd></div>
                <div class="meta-item"><dt>异常类型</dt><dd>{{ event.exceptionType || '未知异常' }}</dd></div>
                <div class="meta-item"><dt>应用版本</dt><dd>{{ event.appVersion }}（{{ event.versionCode ?? '—' }}）</dd></div>
                <div class="meta-item"><dt>构建</dt><dd class="id-inline-row"><TruncatedId :value="event.buildId" /></dd></div>
                <div class="meta-item"><dt>渠道 / 环境</dt><dd>{{ event.channel || '—' }} / {{ event.environment || '—' }}</dd></div>
                <div class="meta-item"><dt>Android / 设备</dt><dd>{{ event.osVersion || '—' }} / {{ event.deviceModel || '—' }}</dd></div>
                <div class="meta-item"><dt>网络类型</dt><dd>{{ event.networkType || '—' }}</dd></div>
                <div class="meta-item"><dt>事件 ID</dt><dd class="id-inline-row"><TruncatedId :value="eventId" /><CopyableValue button-only label="事件 ID" :value="eventId" /></dd></div>
                <div class="meta-item"><dt>指纹版本</dt><dd>{{ event.fingerprintVersion || '—' }}</dd></div>
                <template v-if="event.crashKind === 'jvm'">
                  <div class="meta-item"><dt>符号表版本</dt><dd>{{ event.symbolFileRevision ? `revision ${event.symbolFileRevision}` : '—' }}</dd></div>
                  <div class="meta-item"><dt>处理时间</dt><dd>{{ event.processedAt ? formatDateTime(event.processedAt) : '—' }}</dd></div>
                  <div class="meta-item"><dt>处理原因</dt><dd>{{ symbolicationReason(event.symbolicationReason) }}</dd></div>
                </template>
                <div class="meta-item">
                  <dt>归组</dt>
                  <dd v-if="event.groupingKind === 'temporary'" class="id-inline-row">
                    <TruncatedId as="span" :mono="false" :value="`临时问题 · ${event.buildId}`" />
                  </dd>
                  <dd v-else>正式问题</dd>
                </div>
              </dl>
              <EventIdentityFields :app-id="appId" :occurred-at="event.occurredAt"
                :anonymous-device-id="event.anonymousDeviceId"
                :session-id="event.sessionId"
                :process-id="event.processId"
              />
            </section>

            <div v-if="event.diagnostics?.coreTruncation?.truncated" class="notice notice-warning">{{ event.crashKind === 'native' ? '主崩溃信息' : '主异常' }}在设备端因大小限制被裁剪，以下堆栈可能不完整。</div>
            <DetailTabs v-model="activeTab" :tabs="detailTabs" id-prefix="crash-detail" />
            <div v-show="activeTab === 'stack'" id="crash-detail-panel-stack" class="detail-tab-panel" role="tabpanel" aria-labelledby="crash-detail-tab-stack" tabindex="0">
              <section v-if="event.stack.format === 'retrace_text'" class="panel detail-card symbolicated-panel">
                <div class="panel-header retrace-header">
                  <div>
                    <h2>还原堆栈</h2>
                    <p>首次成功结果已固定。完整保留内联与候选；成功不保证每一帧都准确。</p>
                  </div>
                  <AppButton
                    type="button"
                    class="retrace-wrap-toggle"
                    :aria-pressed="wrapRetraceStack ? 'true' : 'false'"
                    @click="wrapRetraceStack = !wrapRetraceStack"
                  >
                    {{ wrapRetraceStack ? '关闭换行' : '自动换行' }}
                  </AppButton>
                </div>
                <pre class="symbolicated-stack retrace-lines" :class="{ 'is-wrapped': wrapRetraceStack }">
                  <span
                    v-for="line in retraceLines"
                    :key="line.lineNumber"
                    class="retrace-line"
                    :class="{ 'is-app-frame': line.isApp }"
                  >
                    <span class="retrace-line-no" aria-hidden="true">{{ line.lineNumber }}</span>
                    <code class="retrace-line-text">{{ line.text || ' ' }}</code>
                    <span v-if="line.isApp" class="frame-app">APP</span>
                  </span>
                </pre>
              </section>
              <NativeCrashPanel :app-id="appId" :app-version="event.appVersion" :build-id="event.buildId" :can-manage="canManageAnalysis" v-else-if="event.stack.format === 'native_stack'" :crash="event.stack.content" />
              <StackTrace v-else :crash="event.stack.content" />
              <div v-if="event.crashKind === 'jvm' && canManageAnalysis && event.symbolicationStatus !== 'symbolicated'" class="detail-actions"><RouterLink class="button" :to="{ name: 'app-symbols', params: { appId }, query: { type: 'MAPPING', appVersion: event.appVersion, buildId: event.buildId } }">上传此版本的 mapping</RouterLink></div>
            </div>
            <DiagnosticThreads v-show="activeTab === 'threads'" :key="`${appId}:${eventId}`" id="crash-detail-panel-threads" role="tabpanel" aria-labelledby="crash-detail-tab-threads" tabindex="0" :diagnostics="event.diagnostics" :app-id="appId" :app-version="event.appVersion" :build-id="event.buildId" :can-manage="canManageAnalysis" :native-crash="event.stack.format === 'native_stack' ? event.stack.content : null" />
            <DiagnosticLogcat v-show="activeTab === 'logcat'" id="crash-detail-panel-logcat" role="tabpanel" aria-labelledby="crash-detail-tab-logcat" tabindex="0" :logcat="event.diagnostics?.logcat ?? null" />
            <DiagnosticMemory v-show="activeTab === 'memory'" id="crash-detail-panel-memory" role="tabpanel" aria-labelledby="crash-detail-tab-memory" tabindex="0" :memory="event.diagnostics?.memory ?? null" />
            <DiagnosticOpenFiles v-show="activeTab === 'openFiles'" id="crash-detail-panel-openFiles" role="tabpanel" aria-labelledby="crash-detail-tab-openFiles" tabindex="0" :open-files="event.diagnostics?.openFiles ?? null" />
            <DiagnosticProcess v-show="activeTab === 'process'" id="crash-detail-panel-process" role="tabpanel" aria-labelledby="crash-detail-tab-process" tabindex="0" :process="event.diagnostics?.process ?? null" :device="event.diagnostics?.device ?? null" />
            <CrashAnalysisPanel v-if="event.crashKind === 'jvm' && event.fatal" v-show="activeTab === 'analysis'" id="crash-detail-panel-analysis" role="tabpanel" aria-labelledby="crash-detail-tab-analysis" tabindex="0" :app-id="appId" :event-id="eventId" :can-create="canAnalyze" :can-manage="canManageAnalysis" :user-id="session.user?.id ?? null" />
          </template>
          <StatusMessage v-else kind="empty" message="暂无选中的上报记录" />
        </article>
      </section>
    </template>
  </AppLayout>
</template>

<style scoped>
.issue-heading { display: flex; align-items: center; gap: var(--space-16); min-width: 0; }
.issue-heading h1, .issue-heading-actions { flex-shrink: 0; margin: 0; }
.issue-heading-id-wrap { display: flex; align-items: center; gap: var(--space-6); flex: 1 1 auto; min-width: 0; }
.issue-heading-id { flex: 0 1 auto; min-width: 0; font-size: var(--font-size-13); color: var(--muted); }
.issue-heading-actions { margin-left: auto; }
.issue-filter { margin: var(--space-8) 0 var(--space-16); font-size: var(--font-size-13); color: var(--muted-strong); }
.issue-filter summary { cursor: pointer; width: fit-content; padding: var(--space-4) 0; }
.crash-workspace {
  --reports-width: clamp(300px, 24vw, 360px);
  position: relative;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  align-items: start;
}
.crash-workspace.split { grid-template-columns: var(--reports-width) minmax(0, 1fr); }
.crash-rail {
  position: sticky;
  top: 72px;
  height: max(360px, calc(100dvh - 104px));
  display: flex;
  flex-direction: column;
  min-width: 0;
  overflow: hidden;
}
.crash-rail > :deep(aside) {
  height: 100%;
  min-height: 0;
  overflow-y: auto;
}
.split .report-toggle { left: var(--reports-width); }
.crash-pane { min-width: 0; padding: var(--space-20) var(--space-20) var(--space-24) var(--space-28); overflow-wrap: break-word; }
.crash-pane > .detail-card { padding: 0; border: 0; box-shadow: none; }
.crash-pane h2 { border-left: 4px solid var(--primary); padding-left: var(--space-9); overflow-wrap: break-word; }
.native-info-banner { margin-bottom: var(--space-10); }
.native-frame-summary {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-8);
  margin-bottom: var(--space-12);
  padding: var(--space-9) var(--space-12);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface-soft);
  font-size: var(--font-size-12);
}
.native-frame-label { color: var(--muted-strong); font-weight: 600; }
.native-frame-sep { color: var(--line-strong); font-size: var(--font-size-11); }
.native-frame-chip {
  display: inline-flex;
  align-items: center;
  min-height: 22px;
  padding: 0 var(--space-8);
  border-radius: var(--radius-5);
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--muted-strong);
  font-size: var(--font-size-11);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.native-frame-chip.is-success { border-color: var(--success-border); background: var(--success-soft); color: var(--success); }
.native-frame-chip.is-warning { border-color: var(--warning-border); background: var(--warning-soft); color: var(--warning); }
.native-frame-chip.is-danger { border-color: var(--danger-border); background: var(--danger-soft); color: var(--danger); }
.crash-pane > .detail-card :deep(.meta-grid) { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--space-14) var(--space-24); }
.crash-pane > .detail-card :deep(.meta-item) {
  display: flex; align-items: center; gap: var(--space-10); background: transparent; padding: 0; border: 0; line-height: var(--leading-1-6); min-width: 0;
}
.crash-pane > .detail-card :deep(dt) { color: var(--muted); white-space: nowrap; font-size: var(--font-size-13); font-weight: 400; margin: 0; }
.crash-pane > .detail-card :deep(dd) { min-width: 0; flex: 1 1 auto; max-width: none; font-size: var(--font-size-13); overflow-wrap: break-word; }
.crash-pane > .detail-card :deep(dd.id-inline-row),
.crash-pane > .detail-card :deep(dd.identity-value) { overflow-wrap: normal; }
.crash-pane :deep(.identity-link) { min-width: 0; }
.crash-pane :deep(.detail-tabs button) { padding: 0 var(--space-10); }
.crash-pane :deep(.detail-tab-panel) { min-width: 0; }
.retrace-header { padding: 0 0 var(--space-14); }
.retrace-wrap-toggle { min-height: 30px; padding: 0 var(--space-10); font-size: var(--font-size-12); }
.retrace-lines {
  max-height: none;
  overflow-x: auto;
  padding: var(--space-8) 0;
  white-space: pre;
}
.retrace-lines.is-wrapped {
  white-space: pre-wrap;
  overflow-wrap: break-word;
}
.retrace-line {
  display: grid;
  grid-template-columns: 44px minmax(0, 1fr) auto;
  align-items: start;
  gap: var(--space-10);
  padding: var(--space-2) var(--space-14) var(--space-2) var(--space-8);
}
.retrace-line.is-app-frame {
  background: var(--success-soft);
}
.retrace-line-no {
  color: var(--muted);
  text-align: right;
  user-select: none;
  font-variant-numeric: tabular-nums;
}
.retrace-line-text {
  min-width: 0;
  color: var(--text-strong);
  font-family: var(--font-mono);
  font-size: var(--font-size-12);
  line-height: var(--leading-1-65);
}
</style>
