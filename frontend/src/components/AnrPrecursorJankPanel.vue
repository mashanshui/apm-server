<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ApiError, errorMessage, isAbortError } from '../api/http'
import { errorMessage as jankErrorMessage, jankApi } from '../api/jankApi'
import {
  isValidDeviceId,
  isValidProcessId,
  prepareTarget,
  queryUserAnalysis,
  resolveAnrPrecursorWindow,
  type AnrJankTarget,
  type UserAnalysisItem,
  type UserAnalysisQueryRequest,
} from '../api/userAnalysis'
import type { JankEventDetailResponse } from '../types/jank'
import { formatDateTime } from '../utils/format'
import { coverage, formatNanoseconds } from '../utils/jankEvidence'
import AppBadge from './common/AppBadge.vue'
import AppButton from './common/AppButton.vue'
import JankCallTree from './JankCallTree.vue'
import JankTimeline from './JankTimeline.vue'
import StatusMessage from './StatusMessage.vue'
import TruncatedId from './TruncatedId.vue'

/** ANR 前序卡顿关联面板入参。 */
const props = defineProps<{
  /** 当前授权应用标识。 */ appId: string
  /** 当前 ANR 事件标识。 */ eventId: string
  /** 所在调度时序分区是否处于激活状态，未激活时不发请求。 */ active: boolean
  /** ANR 发生时间（ISO 字符串）。 */ occurredAt: string
  /** 可选 SDK 现场采样时间戳（毫秒），优先对齐时序图 0s 基准线。 */ capturedAt?: number | null
  /** 可选匿名设备摘要（64 位十六进制）。 */ anonymousDeviceId?: string | null
  /** 可选进程启动 ID（UUID v4）。 */ processId?: string | null
}>()

/** 前序卡顿查询身份范围类型。 */
type ScopeMode = 'process' | 'device'
/** 页内展开的卡顿堆栈标签类型。 */
type DetailTab = 'callTree' | 'timeline'

/** 单页拉取条数上限，与后端用户分析上限一致。 */
const PAGE_LIMIT = 50

/** 路由对象，用于一次性内存跳转用户分析时间线。 */
const router = useRouter()

/** 经校验后的合法设备摘要。 */
const validDeviceId = computed(() => (isValidDeviceId(props.anonymousDeviceId) ? props.anonymousDeviceId : null))
/** 经校验后的合法进程启动 ID。 */
const validProcessId = computed(() => (isValidProcessId(props.processId) ? props.processId : null))
/** 解析后的锚点与半开查询窗口 `[max(0, anchor - 60s), anchor + 5s)`。 */
const windowInfo = computed(() => resolveAnrPrecursorWindow(props.capturedAt, props.occurredAt))
/** 当前是否满足发起查询与时间线跳转所需的最小身份与时间条件。 */
const canQuery = computed(() => Boolean(validDeviceId.value && windowInfo.value))
/** 用户手动选择的范围；存在有效进程 ID 时默认采用同进程。 */
const scopeMode = ref<ScopeMode>('process')
/** 实际生效的范围：缺少有效进程 ID 时自动退化为同设备。 */
const effectiveScope = computed<ScopeMode>(() => (validProcessId.value ? scopeMode.value : 'device'))
/** 是否因缺少有效进程 ID 而自动退化为同设备范围。 */
const processDegraded = computed(() => Boolean(canQuery.value && !validProcessId.value))
/** 锚点来源展示文案。 */
const anchorSourceLabel = computed(() => (windowInfo.value?.anchorSource === 'capturedAt' ? 'SDK 采样点' : 'ANR 发生时间'))
/** 锚点格式化展示时间。 */
const anchorTimeText = computed(() => {
  if (!windowInfo.value) return '—'
  return formatDateTime(new Date(windowInfo.value.anchorMs).toISOString())
})
/** 当前查询作用域唯一键，切离再切回分区时用于避免重复请求。 */
const queryKey = computed(() => {
  if (!canQuery.value || !windowInfo.value) return ''
  return `${props.appId}::${props.eventId}::${effectiveScope.value}::${windowInfo.value.fromMs}::${windowInfo.value.toMs}`
})

/** 已加载的前序卡顿记录列表（按发生时间升序，按 eventId 去重）。 */
const items = ref<UserAnalysisItem[]>([])
/** 服务端返回的续页游标。 */
const nextCursor = ref<string | null>(null)
/** 首页加载状态。 */
const loading = ref(false)
/** 续页加载状态。 */
const loadingMore = ref(false)
/** 首页加载错误信息。 */
const listError = ref<string | null>(null)
/** 续页加载错误信息（续页失败时保留已有记录）。 */
const appendError = ref<string | null>(null)
/** 续页游标是否已失效。 */
const cursorInvalid = ref(false)
/** 后端当前存储模式是否不支持用户分析查询（非 APP_NOT_FOUND 的 404）。 */
const storageUnsupported = ref(false)
/** 最近一次已完成加载的作用域键。 */
const loadedKey = ref<string | null>(null)

/** 当前展开查看堆栈的卡顿事件 ID。 */
const expandedEventId = ref<string | null>(null)
/** 组件局部按 eventId 缓存的卡顿详情，切换事件/范围/应用时立即清空。 */
const detailCache = ref<Record<string, JankEventDetailResponse>>({})
/** 单条卡顿详情加载状态。 */
const detailLoading = ref(false)
/** 单条卡顿详情加载错误。 */
const detailError = ref<string | null>(null)
/** 页内堆栈展示标签（调用树 / 采样时间线）。 */
const detailTab = ref<DetailTab>('callTree')
/** 调用树定位到时间线的高亮栈 ID 集合。 */
const locateMatches = ref<string[]>([])
/** 调用树定位反馈文案。 */
const locateNotice = ref('')

/** 列表查询取消控制器。 */
let listController: AbortController | null = null
/** 列表查询代次序号，屏蔽迟到响应。 */
let listToken = 0
/** 详情查询取消控制器。 */
let detailController: AbortController | null = null
/** 详情查询代次序号，屏蔽迟到响应。 */
let detailToken = 0

/** 当前展开项已加载的卡顿详情。 */
const expandedDetail = computed<JankEventDetailResponse | null>(() => {
  if (!expandedEventId.value) return null
  return detailCache.value[expandedEventId.value] ?? null
})

/** 是否应展示查询成功但无命中的空态与采集边界说明。 */
const showEmptyState = computed(
  () =>
    canQuery.value &&
    !loading.value &&
    !listError.value &&
    !storageUnsupported.value &&
    loadedKey.value === queryKey.value &&
    items.value.length === 0,
)

/**
 * 格式化前序卡顿相对锚点的时间偏移，便于与消息调度时序图对照。
 *
 * @param occurredAtMs 卡顿发生时间戳（毫秒）
 * @returns 人类可读偏移文案与带符号秒级偏移
 */
function formatRelativeOffset(occurredAtMs: number): { label: string; signed: string; afterAnchor: boolean } {
  /** 当前有效时间锚点。 */
  const currentWindow = windowInfo.value
  if (!currentWindow) return { label: '—', signed: '—', afterAnchor: false }
  /** 相对锚点的有符号毫秒差值。 */
  const diffMs = occurredAtMs - currentWindow.anchorMs
  /** 锚点前缀描述。 */
  const prefix = currentWindow.anchorSource === 'capturedAt' ? '采样' : 'ANR '
  if (diffMs === 0) {
    return {
      label: currentWindow.anchorSource === 'capturedAt' ? '采样点' : 'ANR 锚点',
      signed: '0.0 s',
      afterAnchor: false,
    }
  }
  /** 绝对差值毫秒数。 */
  const absMs = Math.abs(diffMs)
  /** 秒级数值展示，保留 1~2 位小数。 */
  const secondsText = `${(absMs / 1000).toLocaleString('zh-CN', { minimumFractionDigits: 1, maximumFractionDigits: 2 })} s`
  /** 可读量级：小于 1 秒显示毫秒，其余显示秒。 */
  const magnitude = absMs < 1000 ? `${absMs} ms` : secondsText
  if (diffMs < 0) {
    return { label: `${prefix}前 ${magnitude}`, signed: `-${secondsText}`, afterAnchor: false }
  }
  return { label: `${prefix}后 ${magnitude}`, signed: `+${secondsText}`, afterAnchor: true }
}

/**
 * 格式化单条卡顿记录的绝对发生时间。
 *
 * @param occurredAtMs 发生时间戳（毫秒）
 * @returns 本地时间字符串
 */
function formatOccurredTime(occurredAtMs: number): string {
  if (!Number.isFinite(occurredAtMs)) return '—'
  /** 日期对象。 */
  const date = new Date(occurredAtMs)
  return Number.isNaN(date.getTime()) ? '—' : formatDateTime(date.toISOString())
}

/**
 * 取消在途详情请求并重置展开堆栈状态。
 */
function clearDetailState(): void {
  detailToken++
  detailController?.abort()
  detailController = null
  expandedEventId.value = null
  detailCache.value = {}
  detailLoading.value = false
  detailError.value = null
  detailTab.value = 'callTree'
  locateMatches.value = []
  locateNotice.value = ''
}

/**
 * 取消所有在途请求并清空前序卡顿列表与展开详情。
 */
function clearAllState(): void {
  listToken++
  listController?.abort()
  listController = null
  items.value = []
  nextCursor.value = null
  loading.value = false
  loadingMore.value = false
  listError.value = null
  appendError.value = null
  cursorInvalid.value = false
  storageUnsupported.value = false
  loadedKey.value = null
  clearDetailState()
}

/**
 * 查询 ANR 前 60 秒（含后 5 秒余量）内的卡顿个例列表。
 *
 * @param more 是否为游标续页加载
 */
async function loadList(more = false): Promise<void> {
  if (!canQuery.value || !validDeviceId.value || !windowInfo.value) return
  if (more && (!nextCursor.value || loading.value || loadingMore.value)) return

  /** 本次请求对应的快照键与代次。 */
  const targetKey = queryKey.value
  const requestToken = ++listToken
  listController?.abort()
  const controller = new AbortController()
  listController = controller

  if (more) {
    loadingMore.value = true
    appendError.value = null
    cursorInvalid.value = false
  } else {
    loading.value = true
    loadingMore.value = false
    listError.value = null
    appendError.value = null
    cursorInvalid.value = false
    storageUnsupported.value = false
    items.value = []
    nextCursor.value = null
    clearDetailState()
  }

  /** 仅通过 POST 请求体传递身份，不写入 URL 或日志。 */
  const body: UserAnalysisQueryRequest = {
    view: 'timeline',
    timeField: 'occurredAt',
    from: windowInfo.value.fromMs,
    to: windowInfo.value.toMs,
    types: ['jank'],
    deviceId: validDeviceId.value,
    ...(effectiveScope.value === 'process' && validProcessId.value ? { processId: validProcessId.value } : {}),
    cursor: more ? nextCursor.value : null,
    limit: PAGE_LIMIT,
  }

  try {
    /** 服务端分页结果。 */
    const page = await queryUserAnalysis(props.appId, body, controller.signal)
    if (requestToken !== listToken || controller.signal.aborted) return

    // 按 eventId 去重同时保留服务端发生时间升序。
    const seen = new Set(more ? items.value.map(row => row.eventId) : [])
    const appended: UserAnalysisItem[] = []
    for (const row of page.items) {
      if (seen.has(row.eventId)) continue
      seen.add(row.eventId)
      appended.push(row)
    }
    items.value = more ? [...items.value, ...appended] : appended
    nextCursor.value = page.nextCursor
    loadedKey.value = targetKey
    console.info('[AnrPrecursorJankPanel] 前序卡顿列表加载完成', {
      scope: effectiveScope.value,
      more,
      total: items.value.length,
      hasMore: nextCursor.value !== null,
    })
  } catch (failure) {
    if (requestToken !== listToken || isAbortError(failure)) return
    // 首屏 404 才提示存储限制，续页失败保留列表和游标供重试。
    if (!more && failure instanceof ApiError && failure.status === 404 && failure.code !== 'APP_NOT_FOUND') {
      storageUnsupported.value = true
      nextCursor.value = null
      loadedKey.value = targetKey
      console.warn('[AnrPrecursorJankPanel] 当前存储模式不支持前序卡顿关联查询')
      return
    }
    if (more) {
      // 续页失败保留已有列表，区分游标失效与可重试异常。
      if (failure instanceof ApiError && failure.code === 'INVALID_USER_ANALYSIS') {
        nextCursor.value = null
        cursorInvalid.value = true
        appendError.value = '续页游标已失效，当前结果不完整，请重新查询。'
      } else {
        appendError.value = `${errorMessage(failure)}（续页失败，当前结果不完整）`
      }
      console.warn('[AnrPrecursorJankPanel] 前序卡顿续页失败')
    } else {
      listError.value = errorMessage(failure)
      loadedKey.value = null
      console.warn('[AnrPrecursorJankPanel] 前序卡顿查询失败')
    }
  } finally {
    if (requestToken === listToken) {
      loading.value = false
      loadingMore.value = false
    }
  }
}

/**
 * 切换「同进程 / 同设备」查询范围，立即取消旧请求并重查。
 *
 * @param next 目标范围
 */
function selectScope(next: ScopeMode): void {
  if (!validProcessId.value || scopeMode.value === next) return
  scopeMode.value = next
  console.info('[AnrPrecursorJankPanel] 已切换前序卡顿查询范围', { scope: next })
}

/**
 * 展开或收起单条前序卡顿记录，并在首次展开时按需拉取堆栈详情。
 *
 * @param jankEventId 目标卡顿事件 ID
 */
function toggleExpand(jankEventId: string): void {
  if (expandedEventId.value === jankEventId) {
    detailToken++
    detailController?.abort()
    detailController = null
    expandedEventId.value = null
    detailLoading.value = false
    detailError.value = null
    locateMatches.value = []
    locateNotice.value = ''
    return
  }
  expandedEventId.value = jankEventId
  detailTab.value = 'callTree'
  locateMatches.value = []
  locateNotice.value = ''
  detailError.value = null
  if (detailCache.value[jankEventId]) {
    detailToken++
    detailController?.abort()
    detailController = null
    detailLoading.value = false
    console.debug('[AnrPrecursorJankPanel] 命中本地缓存的卡顿详情')
    return
  }
  void loadJankDetail(jankEventId)
}

/**
 * 按需拉取指定卡顿事件的采样调用树与时间线详情。
 *
 * @param jankEventId 目标卡顿事件 ID
 */
async function loadJankDetail(jankEventId: string): Promise<void> {
  /** 本次详情请求代次。 */
  const requestToken = ++detailToken
  detailController?.abort()
  const controller = new AbortController()
  detailController = controller
  detailLoading.value = true
  detailError.value = null

  try {
    /** 服务端返回的完整卡顿事件详情。 */
    const result = await jankApi.event(props.appId, jankEventId, controller.signal)
    if (requestToken !== detailToken || controller.signal.aborted) return
    if (result.appId !== props.appId || result.eventId !== jankEventId) {
      detailError.value = '返回的卡顿详情与所选事件不匹配，请重试。'
      console.warn('[AnrPrecursorJankPanel] 卡顿详情身份校验不匹配')
      return
    }
    detailCache.value = { ...detailCache.value, [jankEventId]: result }
    console.info('[AnrPrecursorJankPanel] 卡顿详情加载成功')
  } catch (failure) {
    if (requestToken !== detailToken || isAbortError(failure)) return
    detailError.value = jankErrorMessage(failure)
    console.warn('[AnrPrecursorJankPanel] 卡顿详情加载失败')
  } finally {
    if (requestToken === detailToken) {
      detailLoading.value = false
    }
  }
}

/**
 * 响应调用树节点的定位动作，校验时间片命中后切至采样时间线并高亮。
 *
 * @param stackIds 调用树节点关联的堆栈字典键列表
 */
function locateSlice(stackIds: string[]): void {
  /** 当前展开的卡顿详情。 */
  const current = expandedDetail.value
  if (
    !stackIds.length ||
    !current?.analysis.sampleSlices.some(slice => slice.covered && slice.stackId && stackIds.includes(slice.stackId))
  ) {
    locateNotice.value = '无法可靠匹配时间片'
    return
  }
  locateNotice.value = ''
  locateMatches.value = stackIds
  detailTab.value = 'timeline'
  console.debug('[AnrPrecursorJankPanel] 调用树已定位到采样时间片', { matchedStacks: stackIds.length })
}

/**
 * 通过一次性内存目标跳转到同应用用户分析「时间线」视图。
 * 身份仅存内存且在跳转取消或未到达目标页时立即撤销。
 */
async function openUserAnalysisTimeline(): Promise<void> {
  if (!canQuery.value || !validDeviceId.value || !windowInfo.value) return
  /** 构造一次性内存跳转目标。 */
  const target: AnrJankTarget = {
    kind: 'anr-jank',
    appId: props.appId,
    fromMs: windowInfo.value.fromMs,
    toMs: windowInfo.value.toMs,
    deviceId: validDeviceId.value,
    ...(effectiveScope.value === 'process' && validProcessId.value ? { processId: validProcessId.value } : {}),
  }
  /** 仅撤销当前跳转目标的回调。 */
  const cancel = prepareTarget(target)
  try {
    /** 触发路由跳转，URL 中不携带任何设备或进程 ID。 */
    const failure = await router.push({ name: 'user-analysis', params: { appId: props.appId } })
    if (failure || router.currentRoute.value.name !== 'user-analysis') {
      cancel()
      console.warn('[AnrPrecursorJankPanel] 用户分析时间线跳转未完成，已撤销预填')
    } else {
      console.info('[AnrPrecursorJankPanel] 已跳转至用户分析时间线', { scope: effectiveScope.value })
    }
  } catch {
    cancel()
    console.warn('[AnrPrecursorJankPanel] 用户分析时间线跳转失败，已撤销预填')
  }
}

// 切换应用或 ANR 事件时同步恢复默认同进程范围，交由统一作用域监听器执行清理与按需查询。
watch(
  () => [props.appId, props.eventId],
  () => {
    scopeMode.value = 'process'
  },
  { flush: 'sync' },
)

// 统一响应作用域变化与分区激活状态，避免事件/范围变更时触发重复请求。
watch(
  [queryKey, () => props.active],
  ([nextKey, nextActive], [prevKey] = ['', false]) => {
    if (nextKey !== prevKey) {
      clearAllState()
      if (nextActive && nextKey) {
        void loadList(false)
      }
      return
    }
    if (nextActive && nextKey && loadedKey.value !== nextKey && !loading.value) {
      void loadList(false)
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  clearAllState()
})
</script>

<template>
  <section class="panel detail-card precursor-panel" aria-label="ANR 前 60 秒卡顿个例">
    <div class="panel-header precursor-header">
      <div>
        <div class="precursor-title-row">
          <h2>ANR 前 60 秒卡顿个例</h2>
          <AppBadge v-if="canQuery" :tone="effectiveScope === 'process' ? 'primary' : 'warning'">
            {{ effectiveScope === 'process' ? '同进程' : '同设备' }}
          </AppBadge>
        </div>
        <p class="subtitle">
          <template v-if="windowInfo">
            以 {{ anchorSourceLabel }}（{{ anchorTimeText }}）为基准，查询前 60 秒至后 5 秒内按发生时间升序上报的卡顿记录。
          </template>
          <template v-else>
            当前事件缺少有效采样时间与发生时间，无法计算前序卡顿窗口。
          </template>
        </p>
      </div>
      <div class="precursor-actions">
        <div v-if="canQuery && validProcessId" class="segmented-control" role="group" aria-label="前序卡顿查询范围">
          <button
            type="button"
            :aria-pressed="effectiveScope === 'process'"
            :class="{ active: effectiveScope === 'process' }"
            @click="selectScope('process')"
          >
            同进程
          </button>
          <button
            type="button"
            :aria-pressed="effectiveScope === 'device'"
            :class="{ active: effectiveScope === 'device' }"
            @click="selectScope('device')"
          >
            同设备
          </button>
        </div>
        <AppButton size="sm" :disabled="!canQuery" @click="openUserAnalysisTimeline">
          在用户分析时间线中查看
        </AppButton>
      </div>
    </div>

    <p v-if="processDegraded" class="notice precursor-degraded" role="status">
      当前 ANR 事件缺少有效进程 ID，已自动按同设备范围查询前序卡顿。
    </p>

    <div v-if="!canQuery" class="notice precursor-guard" role="status">
      缺少有效设备摘要或有效时间锚点，无法关联前序卡顿个例。
    </div>
    <div v-else-if="storageUnsupported" class="notice notice-warning precursor-unsupported" role="status">
      当前存储模式不支持前序卡顿关联查询（需启用 ClickHouse 用户分析存储）。
    </div>
    <StatusMessage v-else-if="listError" kind="error" :message="listError" @retry="loadList(false)" />
    <StatusMessage v-else-if="loading" kind="loading" message="正在关联 ANR 前 60 秒内的卡顿个例…" />

    <div v-else-if="showEmptyState" class="empty-state precursor-empty" role="status">
      <div class="precursor-empty-content">
        <p class="precursor-empty-title">当前时间窗口内未查到前序卡顿个例。</p>
        <p class="precursor-empty-desc">
          未命中不代表主线程未发生阻塞，常见采集边界包括：
        </p>
        <ul class="precursor-empty-reasons">
          <li>单条消息持续阻塞直至进程被系统终止时，卡顿文件需在消息结束后导出，因此不会产生卡顿记录；</li>
          <li>端侧卡顿监控开关未开启、单次耗时未达到卡顿采样阈值或触发限流；</li>
          <li>卡顿上报存在延迟补报，或数据已超出 30 天保留期限。</li>
        </ul>
      </div>
    </div>

    <template v-else-if="items.length">
      <p class="precursor-summary-line">
        已找到 <strong>{{ items.length }}</strong> 条卡顿个例{{ nextCursor ? '（还有更多记录）' : '' }}，点击单条可展开采样调用树与时间线堆栈。
      </p>
      <ul class="precursor-list">
        <li v-for="item in items" :key="item.eventId" class="precursor-item" :class="{ expanded: expandedEventId === item.eventId }">
          <button
            type="button"
            class="precursor-row"
            :aria-expanded="expandedEventId === item.eventId"
            @click="toggleExpand(item.eventId)"
          >
            <span class="precursor-offset" :class="{ 'is-after': formatRelativeOffset(item.occurredAt).afterAnchor }">
              <strong>{{ formatRelativeOffset(item.occurredAt).label }}</strong>
              <small>{{ formatRelativeOffset(item.occurredAt).signed }}</small>
            </span>
            <span class="precursor-main">
              <strong class="precursor-item-summary">{{ item.summary || '卡顿个例' }}</strong>
              <span class="precursor-item-meta">
                <span>发生于 {{ formatOccurredTime(item.occurredAt) }}</span>
                <span>·</span>
                <TruncatedId :focusable="false" :value="item.eventId" />
              </span>
            </span>
            <span class="precursor-toggle-label">
              {{ expandedEventId === item.eventId ? '收起堆栈' : '展开堆栈' }}
            </span>
          </button>

          <div v-if="expandedEventId === item.eventId" class="precursor-detail">
            <div class="precursor-detail-toolbar">
              <span class="precursor-detail-caption">卡顿采样堆栈证据</span>
              <RouterLink
                class="link-button"
                target="_blank"
                rel="noopener noreferrer"
                :to="{ name: 'jank-event-detail', params: { appId, eventId: item.eventId } }"
              >
                新标签打开完整卡顿详情
              </RouterLink>
            </div>

            <StatusMessage v-if="detailLoading" kind="loading" message="正在加载该卡顿个例的堆栈详情…" />
            <StatusMessage v-else-if="detailError" kind="error" :message="detailError" @retry="loadJankDetail(item.eventId)" />
            <template v-else-if="expandedDetail">
              <div class="precursor-metrics">
                <span>
                  精确消息耗时
                  <strong>{{ formatNanoseconds(expandedDetail.analysis.exactMessageDurationNs) }}</strong>
                </span>
                <span>
                  阈值 {{ formatNanoseconds(expandedDetail.jank.thresholdNs) }}
                </span>
                <span>
                  采样覆盖率
                  <strong>{{ coverage(expandedDetail.analysis.coveredDurationNs, expandedDetail.analysis.exactMessageDurationNs) }}</strong>
                </span>
              </div>
              <p v-if="expandedDetail.criticalPath?.length" class="precursor-critical-path">
                <span>关键路径</span>
                <code>{{ expandedDetail.criticalPath.join(' → ') }}</code>
              </p>

              <div class="precursor-evidence-head">
                <div class="segmented-control" role="tablist" aria-label="卡顿堆栈视图">
                  <button
                    type="button"
                    role="tab"
                    :aria-selected="detailTab === 'callTree'"
                    :class="{ active: detailTab === 'callTree' }"
                    @click="detailTab = 'callTree'"
                  >
                    调用树
                  </button>
                  <button
                    type="button"
                    role="tab"
                    :aria-selected="detailTab === 'timeline'"
                    :class="{ active: detailTab === 'timeline' }"
                    @click="detailTab = 'timeline'"
                  >
                    采样时间线
                  </button>
                </div>
                <p class="precursor-estimation-note">
                  精确消息耗时来自主线程调度计时；以下调用树与时间片耗时为采样估算，业务帧按应用包名前缀推断。
                </p>
              </div>

              <p v-if="locateNotice" class="precursor-locate-notice" role="status">{{ locateNotice }}</p>

              <div v-if="detailTab === 'callTree'" class="precursor-call-tree" tabindex="0" aria-label="前序卡顿采样调用树">
                <JankCallTree
                  :key="expandedDetail.eventId"
                  :nodes="expandedDetail.analysis.callTree"
                  :covered="expandedDetail.analysis.coveredDurationNs"
                  @locate="locateSlice"
                />
              </div>
              <JankTimeline
                v-else
                :key="expandedDetail.eventId"
                :matches="locateMatches"
                :slices="expandedDetail.analysis.sampleSlices"
                :stack-dictionary="expandedDetail.analysis.stackDictionary"
                :exact-message-duration-ns="expandedDetail.analysis.exactMessageDurationNs"
              />
            </template>
          </div>
        </li>
      </ul>

      <div v-if="appendError || nextCursor" class="precursor-footer">
        <StatusMessage
          v-if="appendError"
          kind="error"
          :message="appendError"
          :action-label="cursorInvalid ? '重新查询' : '重试续页'"
          @retry="cursorInvalid ? loadList(false) : loadList(true)"
        />
        <AppButton v-else-if="nextCursor" size="sm" :disabled="loadingMore" @click="loadList(true)">
          {{ loadingMore ? '正在加载更多…' : '加载更多' }}
        </AppButton>
      </div>
    </template>
  </section>
</template>

<style scoped>
.precursor-panel {
  margin-top: var(--space-20);
}

.precursor-header {
  align-items: flex-start;
  flex-wrap: wrap;
  gap: var(--space-12) var(--space-16);
}

.precursor-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-8);
}

.precursor-header .subtitle {
  margin: var(--space-4) 0 0;
}

.precursor-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-10);
}

.precursor-degraded,
.precursor-guard,
.precursor-unsupported {
  margin: var(--space-14) 0 0;
}

.precursor-empty {
  margin-top: var(--space-16);
  text-align: left;
}

.precursor-empty-content {
  display: grid;
  gap: var(--space-8);
  max-width: 720px;
}

.precursor-empty-title {
  margin: 0;
  color: var(--text-strong);
  font-size: var(--font-size-14);
  font-weight: 600;
}

.precursor-empty-desc {
  margin: 0;
  color: var(--text-secondary);
  font-size: var(--font-size-13);
}

.precursor-empty-reasons {
  margin: 0;
  padding-left: var(--space-18);
  color: var(--muted);
  font-size: var(--font-size-12);
  line-height: var(--leading-1-65);
}

.precursor-summary-line {
  margin: var(--space-16) 0 var(--space-10);
  color: var(--muted-strong);
  font-size: var(--font-size-12);
  font-variant-numeric: tabular-nums;
}

.precursor-summary-line strong {
  color: var(--text-strong);
}

.precursor-list {
  list-style: none;
  margin: 0;
  padding: 0;
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  overflow: hidden;
  background: var(--surface);
}

.precursor-item + .precursor-item {
  border-top: 1px solid var(--line);
}

.precursor-item.expanded {
  background: var(--surface-subtle);
}

.precursor-row {
  width: 100%;
  display: grid;
  grid-template-columns: 160px minmax(0, 1fr) auto;
  gap: var(--space-14);
  align-items: center;
  padding: var(--space-12) var(--space-16);
  border: 0;
  background: transparent;
  color: var(--text);
  text-align: left;
  cursor: pointer;
}

.precursor-row:hover {
  background: var(--row-hover);
}

.precursor-row:focus-visible {
  outline: 2px solid var(--primary);
  outline-offset: -2px;
}

.precursor-item.expanded > .precursor-row {
  background: var(--primary-soft);
  box-shadow: var(--shadow-selected-row);
}

.precursor-offset {
  display: grid;
  gap: var(--space-2);
  font-variant-numeric: tabular-nums;
  color: var(--text-strong);
}

.precursor-offset strong {
  font-size: var(--font-size-13);
}

.precursor-offset small {
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: var(--font-size-11);
}

.precursor-offset.is-after strong {
  color: var(--warning);
}

.precursor-main {
  display: grid;
  gap: var(--space-4);
  min-width: 0;
}

.precursor-item-summary {
  color: var(--text-strong);
  font-size: var(--font-size-13);
  overflow-wrap: anywhere;
}

.precursor-item-meta {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-6);
  color: var(--muted);
  font-size: var(--font-size-12);
  font-variant-numeric: tabular-nums;
}

.precursor-toggle-label {
  color: var(--primary);
  font-size: var(--font-size-12);
  font-weight: 600;
  white-space: nowrap;
}

.precursor-detail {
  padding: var(--space-16);
  border-top: 1px solid var(--line);
  background: var(--surface);
}

.precursor-detail-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-10);
  margin-bottom: var(--space-12);
}

.precursor-detail-caption {
  color: var(--text-strong);
  font-size: var(--font-size-13);
  font-weight: 600;
}

.precursor-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-8) var(--space-20);
  padding: var(--space-10) var(--space-12);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface-soft);
  color: var(--text-secondary);
  font-size: var(--font-size-12);
  font-variant-numeric: tabular-nums;
}

.precursor-metrics strong {
  color: var(--text-strong);
  margin-left: var(--space-4);
}

.precursor-critical-path {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: var(--space-8);
  margin: var(--space-12) 0 0;
  font-size: var(--font-size-12);
  color: var(--text-secondary);
}

.precursor-critical-path code {
  font-family: var(--font-mono);
  color: var(--text-strong);
  overflow-wrap: anywhere;
}

.precursor-evidence-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-10) var(--space-16);
  margin: var(--space-14) 0 var(--space-10);
}

.precursor-estimation-note {
  margin: 0;
  color: var(--muted);
  font-size: var(--font-size-12);
}

.precursor-locate-notice {
  margin: var(--space-8) 0;
  color: var(--warning-text);
  font-size: var(--font-size-12);
}

.precursor-call-tree {
  overflow-x: auto;
}

.precursor-footer {
  margin-top: var(--space-14);
}

@media (max-width: 760px) {
  .precursor-row {
    grid-template-columns: minmax(0, 1fr);
    gap: var(--space-6);
  }
}
</style>
