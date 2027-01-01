<script setup lang="ts">
import EventAnalysisPanel from '../components/EventAnalysisPanel.vue'
import AppButton from '../components/common/AppButton.vue'
import AnalysisReturn from '../components/AnalysisReturn.vue'
import ReportListToggle from '../components/ReportListToggle.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import EventIdentityFields from '../components/EventIdentityFields.vue'
import JankCallTree from '../components/JankCallTree.vue'
import JankFlameGraph from '../components/JankFlameGraph.vue'
import JankTimeline from '../components/JankTimeline.vue'
import { useJankIssueEvents } from '../composables/useJankIssueEvents'
import StatusMessage from '../components/StatusMessage.vue'
import { jankApi } from '../api/jankApi'
import { createJankQueryRegion } from '../composables/useJankQuery'
import type { JankEventDetailResponse } from '../types/jank'
import { formatDateTime } from '../utils/format'
import CopyableValue from '../components/CopyableValue.vue'
import TruncatedId from '../components/TruncatedId.vue'
import { coverage, formatNanoseconds } from '../utils/jankEvidence'
import { issueOrder, jankFiltersToQuery, parseJankFilters } from '../utils/jankQuery'

/** 路由与应用作用域。 */
const route = useRoute()
/** 样本切换只替换当前历史。 */
const router = useRouter()
/** 当前应用。 */
const appId = computed(() => String(route.params.appId))
/** 指定样本优先。 */
const eventId = computed(() => String(route.params.eventId || route.query.eventId || ''))
/** 组地址的可信指纹。 */
const expected = computed(() => String(route.params.fingerprint || ''))
/** 实际查询组。 */
const fingerprint = ref('')
/** 组内翻页沿用相同范围。 */
const filters = ref(parseJankFilters(route.query))
/** 左栏独立请求。 */
const group = useJankIssueEvents(appId, fingerprint, filters)
/** 右栏代次保护。 */
const detail = createJankQueryRegion<JankEventDetailResponse>()
/** 指定事件必须与当前组一致。 */
const mismatch = computed(
  () =>
    !!detail.data.value &&
    (detail.data.value.appId !== appId.value ||
      detail.data.value.eventId !== eventId.value ||
      (!!expected.value && detail.data.value.fingerprint !== expected.value)),
)
/** 不显示不匹配证据。 */
const event = computed(() => (mismatch.value ? null : detail.data.value))
/** 展开状态。 */
const collapsed = ref(false)
/** 切换样本保留标签。 */
const tab = ref('调用树')
/** 选中路径匹配的原始栈。 */
const matches = ref<string[]>([])
/** 操作反馈。 */
const notice = ref('')
/** 左栏作用域，排除事件 ID。 */
let scope = ''
/** 仅返回受支持的来源。 */
const back = computed(() => ({
  name: route.query.source === 'overview' ? 'jank-overview' : 'jank-issues',
  params: { appId: appId.value },
  query: { ...jankFiltersToQuery(filters.value), ...issueOrder(route.query) },
}))

/** 保持直达和组内两种链接的身份。 */
function select(id: string) {
  // 仅替换事件，保持同组左栏的查询键不变。
  const query = { ...route.query }
  if (!expected.value && (!query.from || !query.to)) {
    query.from = filters.value.from
    query.to = filters.value.to
    scope = scopeKey(query)
  }
  if (expected.value)
    void router.replace({
      name: 'jank-issue-events',
      params: { appId: appId.value, fingerprint: expected.value },
      query: { ...query, eventId: id },
    })
  else void router.replace({ name: 'jank-event-detail', params: { appId: appId.value, eventId: id }, query })
}

/** 无指定事件时选择首条。 */
async function first() {
  await group.load()
  if (route.name === 'jank-issue-events' && !eventId.value && group.items.value.length) select(group.items.value[0].eventId)
}

/** 样本切换不重置已追加的上报列表。 */
function scopeKey(query: typeof route.query) {
  return JSON.stringify([
    appId.value,
    expected.value,
    Object.entries(query)
      .filter(([k]) => k !== 'eventId')
      .sort(),
  ])
}
/** 应用和已提交窗口变化时清空左栏，切换事件仅刷新右栏。 */
async function load() {
  if (!['jank-event-detail', 'jank-issue-events'].includes(String(route.name))) return
  detail.reset()
  matches.value = []
  notice.value = ''
  // 路由上下文不包含所选样本。
  const key = scopeKey(route.query)
  if (key !== scope) {
    scope = key
    group.reset()
    filters.value = parseJankFilters(route.query)
    fingerprint.value = expected.value
    if (fingerprint.value) void first()
  }
  // 指定样本缺失时禁止回退到其他上报。
  const id = eventId.value
  if (!id) {
    if (group.items.value.length) select(group.items.value[0].eventId)
    return
  }
  // 事件直达先从详情获取可信归组。
  const result = await detail.run((signal) => jankApi.event(appId.value, id, signal))
  if (!result || mismatch.value || expected.value) return
  if ((!route.query.from || !route.query.to) && !fingerprint.value) {
    // 在绝对窗口内包含该事件。
    const time = Date.parse(result.occurredAt)
    filters.value = {
      ...filters.value,
      from: new Date(time - 43200000).toISOString(),
      to: new Date(time + 43200000).toISOString(),
    }
  }
  if (fingerprint.value !== result.fingerprint) {
    group.reset()
    fingerprint.value = result.fingerprint
    if (fingerprint.value) void first()
  }
}
/** 复制当前页面的原始地址，不追加身份。 */
function detailUrl() { return window.location.href }
/** 定位当前证据中的真实采样。 */
function locate(ids: string[]) {
  if (!ids.length || !event.value?.analysis.sampleSlices.some(slice => slice.covered && slice.stackId && ids.includes(slice.stackId))) {
    notice.value = '无法可靠匹配时间片'
    return
  }
  notice.value = ''
  matches.value = ids
  tab.value = '时间线'
}
watch(() => route.fullPath, load, { immediate: true })
onBeforeUnmount(() => {
  group.cancel()
  detail.cancel()
})
</script>

<template>
  <AppLayout :app-id="appId">
    <div class="breadcrumb">
      <span>卡顿</span>
      <span class="breadcrumb-separator">/</span>
      <RouterLink :to="back" replace>{{ back.name === 'jank-overview' ? '概述' : '问题列表' }}</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <span>卡顿详情</span>
    </div>
    <header class="page-header">
      <div>
        <h1>卡顿详情</h1>
        <p v-if="event" class="subtitle">{{ event.scene || '未标注场景' }} · {{ formatDateTime(event.occurredAt) }}</p>
      </div>
      <AnalysisReturn :app-id="appId">
        <RouterLink class="button" :to="back" replace>返回{{ back.name === 'jank-overview' ? '概述' : '问题列表' }}</RouterLink>
      </AnalysisReturn>
    </header>
    <div class="reports">
      <aside id="jank-reports" v-show="!collapsed" class="panel">
        <h3>同组上报 · {{ group.items.value.length }}</h3>
        <StatusMessage v-if="group.error.value" kind="error" :message="group.error.value" @retry="first" />
        <p v-else-if="group.loading.value">加载中…</p>
        <p v-else-if="!group.items.value.length">当前窗口没有同组上报</p>
        <button
          v-for="row in group.items.value"
          :key="row.eventId"
          class="report"
          :aria-pressed="row.eventId === eventId"
          @click="select(row.eventId)"
        >
          <strong>{{ formatDateTime(row.occurredAt) }}</strong> · {{ row.exactMessageDurationMs ?? '—' }} ms
          <span class="report-meta">{{ row.deviceModel }} · Android {{ row.osVersion }}</span>
          <span class="report-id-line">
            <span class="report-id-label">{{ row.appVersion }}（{{ row.versionCode ?? '—' }}） ·</span>
            <TruncatedId :focusable="false" :value="row.buildId" />
          </span>
        </button>
        <p v-if="group.appendError.value">{{ group.appendError.value }}</p>
        <AppButton v-if="group.cursorInvalid.value" @click="first">重新查询</AppButton>
        <AppButton
          v-else-if="group.nextCursor.value"
          :disabled="group.loadingMore.value"
          @click="group.loadMore"
        >
          加载更多
        </AppButton>
      </aside>
      <div class="report-divider">
        <ReportListToggle controls="jank-reports" :expanded="!collapsed" @toggle="collapsed = !collapsed" />
      </div>
      <article :key="appId + eventId">
        <StatusMessage v-if="detail.error.value" kind="error" :message="detail.error.value" @retry="load" />
        <p v-else-if="mismatch">指定事件与当前问题不符，请重新选择上报。</p>
        <p v-else-if="detail.loading.value">正在加载采样证据…</p>
        <template v-else-if="event">
          <section class="panel summary">
            <h2>{{ event.scene }} · {{ formatDateTime(event.occurredAt) }}</h2>
            <p>
              {{ event.deviceModel }}　 Android {{ event.osVersion }}　 {{ event.appVersion }}（{{
                event.versionCode ?? '—'
              }}）
            </p>
            <p>
              精确消息总耗时 <b>{{ formatNanoseconds(event.analysis.exactMessageDurationNs) }}</b>　 阈值
              {{ formatNanoseconds(event.jank.thresholdNs) }}　 采样覆盖率
              {{ coverage(event.analysis.coveredDurationNs, event.analysis.exactMessageDurationNs) }}
            </p>
            <p v-if="event.criticalPath?.length">关键路径　{{ event.criticalPath.join(' → ') }}</p>
            <div class="summary-actions">
              <CopyableValue button-only show-label variant="button" label="详情链接" button-text="复制详情链接" :value="detailUrl()" />
            </div>
            <section>
              <h2>运行环境与用户分析</h2>
              <p>{{ event.packageName || '—' }}</p>
              <dl class="meta-grid">
                <div class="meta-item">
                  <dt>发生 / 接收时间</dt>
                  <dd>{{ formatDateTime(event.occurredAt) }} / {{ formatDateTime(event.receivedAt) }}</dd>
                </div>
                <div class="meta-item">
                  <dt>场景</dt>
                  <dd>{{ event.scene || '—' }}</dd>
                </div>
                <div class="meta-item">
                  <dt>应用版本 / 构建</dt>
                  <dd class="id-inline-row">
                    <span class="version-prefix">{{ event.appVersion || '—' }}（{{ event.versionCode ?? '—' }}）/</span>
                    <TruncatedId :value="event.buildId" />
                  </dd>
                </div>
                <div class="meta-item">
                  <dt>渠道 / 环境</dt>
                  <dd>{{ event.channel || '—' }} / {{ event.environment || '—' }}</dd>
                </div>
                <div class="meta-item">
                  <dt>Android / 设备</dt>
                  <dd>{{ event.osVersion || '—' }} / {{ event.deviceModel || '—' }}</dd>
                </div>
                <div class="meta-item">
                  <dt>网络类型</dt>
                  <dd>{{ event.networkType || '—' }}</dd>
                </div>
                <div class="meta-item">
                  <dt>事件 ID</dt>
                  <dd class="id-inline-row">
                    <TruncatedId :value="event.eventId" />
                    <CopyableValue button-only label="事件 ID" :value="event.eventId" />
                  </dd>
                </div>
                <div class="meta-item">
                  <dt>问题指纹</dt>
                  <dd class="id-inline-row">
                    <TruncatedId :value="event.fingerprint" />
                    <CopyableValue button-only label="问题指纹" :value="event.fingerprint" />
                  </dd>
                </div>
                <div class="meta-item">
                  <dt>指纹版本</dt>
                  <dd>{{ event.fingerprintVersion || '—' }}</dd>
                </div>
              </dl>
              <EventIdentityFields
                :app-id="appId"
                :occurred-at="event.occurredAt"
                :anonymous-device-id="event.anonymousDeviceId"
                :session-id="event.sessionId"
                :process-id="event.processId"
              />
            </section>
          </section>
          <section class="panel evidence-panel">
            <div class="panel-header">
              <div class="segmented-control" role="tablist">
                <button
                  v-for="name in ['调用树', '火焰图', '时间线', '采集信息', 'AI分析']"
                  :key="name"
                  role="tab"
                  :aria-selected="tab === name"
                  :class="{ active: tab === name }"
                  @click="tab = name"
                >
                  {{ name }}
                </button>
              </div>
            </div>
            <div class="evidence-body">
              <p>方法与时间片耗时为采样估算，业务帧按应用包名前缀推断。</p>
              <p role="status">{{ notice }}</p>
              <div v-if="tab === '调用树'" class="call-tree" tabindex="0" aria-label="采样调用树">
              <JankCallTree
                :nodes="event.analysis.callTree"
                :covered="event.analysis.coveredDurationNs"
                @locate="locate"
              />
              </div>
              <JankFlameGraph v-else-if="tab === '火焰图'" :nodes="event.analysis.callTree" @locate="locate" />
              <JankTimeline
                v-else-if="tab === '时间线'"
                :matches="matches"
                :slices="event.analysis.sampleSlices"
                :stack-dictionary="event.analysis.stackDictionary"
                :exact-message-duration-ns="event.analysis.exactMessageDurationNs"
              />
              <EventAnalysisPanel v-else-if="tab === 'AI分析'" event-type="jank" :app-id="appId" :event-id="event.eventId" />
              <div v-else>
                <p>
                  算法 {{ event.algorithmVersion }}　采样间隔
                  {{ formatNanoseconds(event.jank.samplingIntervalNs) }}
                </p>
                <p>
                  期望 {{ event.analysis.expectedSampleCount }}　已解析
                  {{ event.analysis.parsedSampleCount }}　缺失 {{ event.analysis.missingSampleCount }}
                </p>
                <p>
                  覆盖 {{ formatNanoseconds(event.analysis.coveredDurationNs) }}　未覆盖
                  {{ formatNanoseconds(event.analysis.uncoveredDurationNs) }}　未归属估算
                  {{ formatNanoseconds(event.analysis.estimatedUnattributedDurationNs) }}
                </p>
                <p v-for="warning in event.analysis.warnings" :key="warning" class="notice">{{ warning }}</p>
              </div>
            </div>
          </section>
        </template>
      </article>
    </div>
  </AppLayout>
</template>
<style scoped>
.reports {
  display: flex;
  gap: 0;
  height: calc(100vh - 180px);
  min-height: 450px;
}
/* 分隔条独立于两栏滚动区域，收起后仍贴在工作区左侧。 */
.report-divider {
  position: relative;
  flex: 0 0 22px;
}
aside,
article {
  overflow: auto;
  overflow-wrap: break-word;
}
aside {
  flex: 0 0 300px;
  padding: var(--space-12);
}
article {
  flex: 1;
  min-width: 0;
}
.report {
  display: grid;
  gap: var(--space-2);
  width: 100%;
  border: 0;
  border-bottom: 1px solid var(--line);
  padding: var(--space-14) var(--space-10);
  line-height: var(--leading-1-65);
  background: var(--surface);
  text-align: left;
  color: var(--muted-strong);
  cursor: pointer;
}
.report-meta {
  display: block;
}
.report-id-line {
  display: inline-flex;
  align-items: center;
  gap: var(--space-5);
  min-width: 0;
  max-width: 100%;
}
.report-id-label,
.version-prefix {
  flex-shrink: 0;
  white-space: nowrap;
}
.report-id-line > .truncated-id {
  flex: 0 1 auto;
  min-width: 0;
  font-size: var(--font-size-12);
}
.summary-actions {
  display: flex;
  align-items: center;
  gap: var(--space-10);
  margin-bottom: var(--space-10);
}
.report:hover,
.report[aria-pressed='true'] {
  background: var(--primary-soft);
  box-shadow: var(--shadow-selected-row);
}
.summary {
  padding: var(--space-18);
  line-height: var(--leading-1-65);
  margin-bottom: var(--space-14);
}
.summary b {
  color: var(--danger);
  font-size: var(--font-size-19);
}
.link-button {
  margin-right: var(--space-16);
}
.summary section h2 {
  margin: var(--space-12) 0; font-size: var(--font-size-14);
}
</style>
