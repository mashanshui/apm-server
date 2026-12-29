<script setup lang="ts">
import AppButton from '../components/common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import CopyableValue from '../components/CopyableValue.vue'
import StatusMessage from '../components/StatusMessage.vue'
import SymbolUploadDialog, { type SymbolUploadCompleted } from '../components/SymbolUploadDialog.vue'
import TruncatedId from '../components/TruncatedId.vue'
import { ApiError, errorMessage } from '../api/http'
import { symbolApi } from '../api/symbolApi'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import type { SymbolFileMetadata, SymbolVersionProgress, SymbolVersionSummary } from '../types/symbol'
import {
  ACTIVE_PROGRESS_STATES,
  SUPPORTED_ABIS,
  SYMBOL_PROGRESS_LABELS,
  formatSymbolBytes,
  formatSymbolTime,
  formatSymbolUploadSource,
} from '../utils/symbolFormat'

const route = useRoute()
const router = useRouter()
const apps = useAppStore()
/** 会话变化可能早于路由跳转完成。 */
const session = useSessionStore()
/** 认证失效后拒绝继续请求，直到新会话建立。 */
const authInvalidated = ref(false)
const appId = computed(() => String(route.params.appId))
const app = computed(() => apps.apps.find(item => item.appId === appId.value))
const canEdit = computed(() => !authInvalidated.value && (app.value?.role === 'OWNER' || app.value?.role === 'ADMIN'))
/** 当前路由指定的精确应用版本。 */
const appVersion = computed(() => (typeof route.query.appVersion === 'string' ? route.query.appVersion : ''))
/** 与后端 validateIdentity 一致，按 UTF-16 长度判断，禁止控制字符及首尾 Unicode 分隔符。 */
const hasValidVersion = computed(() => {
  /** 路由原值必须精确匹配，保留版本内部空格、斜杠和加号。 */
  const version = appVersion.value
  return version.length > 0 && version.length <= 128 && !/\p{Cc}|^\p{Z}|\p{Z}$/u.test(version)
})

/** 当前内嵌文件类型标签。 */
const symbolType = ref<'MAPPING' | 'NATIVE_SO'>('MAPPING')
/** 当前版本覆盖汇总（用于顶部概览与 ABI 快捷筛选）。 */
const versionSummary = ref<SymbolVersionSummary | null>(null)
/** 仅成功响应可以判定文件覆盖为空。 */
const summaryState = ref<'loading' | 'ready' | 'error'>('loading')
/** 当前标签下的符号文件列表。 */
const items = ref<SymbolFileMetadata[]>([])
/** 下一页游标。 */
const nextCursor = ref<string | null>(null)
/** 列表加载状态。 */
const loading = ref(false)
const loadingMore = ref(false)
/** 删除操作进行中。 */
const mutating = ref(false)
/** 列表与操作错误/成功反馈。 */
const error = ref<string | null>(null)
const success = ref<string | null>(null)

/** 明细筛选状态。 */
const filterScope = ref<'' | 'default' | 'build'>('')
const filterBuildId = ref('')
const filterAbi = ref('')
const filterElf = ref('')

/** 展开查看完整详情的行集合。 */
const expandedIds = ref<Set<string>>(new Set())
/** 剪贴板不可用时退化展示可手动选中的完整 ELF Build ID。 */
const copyFallbackId = ref<string | null>(null)

/** 上传弹窗状态与深链预填参数。 */
const uploadOpen = ref(false)
const uploadInitialType = ref<'MAPPING' | 'NATIVE_SO'>('MAPPING')
const uploadInitialBuildId = ref('')
const uploadTargetAbi = ref<string | undefined>()
const uploadTargetElfBuildId = ref<string | undefined>()

/** 列表与汇总请求控制。 */
let listToken = 0
let listController: AbortController | null = null
let summaryController: AbortController | null = null
let deleteController: AbortController | null = null

/** 版本双进度状态与有界轮询（最多每 5 秒一次、最多 5 分钟）。 */
const progress = ref<SymbolVersionProgress | null>(null)
const progressLoading = ref(false)
const progressError = ref<string | null>(null)
const progressPolling = ref(false)
const progressTimedOut = ref(false)
let progressGeneration = 0
let progressController: AbortController | null = null
let progressTimer: ReturnType<typeof setTimeout> | null = null
let progressDeadlineTimer: ReturnType<typeof setTimeout> | null = null
let progressDeadline = 0
const progressIntervalMs = 5_000
const progressLimitMs = 300_000

/** 当前版本可用 ABI 快捷选项：优先展示该版本实际存在的 ABI，无汇总时回退全部支持架构。 */
const availableAbis = computed(() => {
  const present = versionSummary.value?.nativeAbis ?? []
  return present.length > 0 ? present : [...SUPPORTED_ABIS]
})

/** 结束本轮进度轮询，保留已获取的进度内容。 */
function finishProgress(timedOut = false) {
  progressGeneration += 1
  progressLoading.value = false
  progressPolling.value = false
  progressTimedOut.value = timedOut
  progressController?.abort()
  progressController = null
  if (progressTimer) clearTimeout(progressTimer)
  if (progressDeadlineTimer) clearTimeout(progressDeadlineTimer)
  progressTimer = null
  progressDeadlineTimer = null
  progressDeadline = 0
}

/** 清理全部进度状态。 */
function resetProgress() {
  finishProgress()
  progress.value = null
  progressError.value = null
  progressLoading.value = false
}

/** 判断 JVM 或 Native 是否仍处于活跃处理态。 */
function isProgressActive(value: SymbolVersionProgress): boolean {
  return ACTIVE_PROGRESS_STATES.has(value.jvm.state) || ACTIVE_PROGRESS_STATES.has(value.native.state)
}

/** 执行一次版本双进度查询；按需续约下一次有界轮询。 */
async function pollProgress(generation: number, allowSchedule: boolean) {
  if (!hasValidVersion.value || generation !== progressGeneration || authInvalidated.value) return
  if (allowSchedule && performance.now() >= progressDeadline) {
    finishProgress(true)
    return
  }
  const requestedAppId = appId.value
  const requestedVersion = appVersion.value
  const operation = new AbortController()
  progressController = operation
  progressLoading.value = true
  progressError.value = null
  try {
    const result = await symbolApi.versionProgress(requestedAppId, requestedVersion, operation.signal)
    if (generation !== progressGeneration || operation.signal.aborted
      || requestedAppId !== appId.value || requestedVersion !== appVersion.value) return
    progress.value = result
    console.info('[SymbolVersionDetailView] 版本双进度查询完成', {
      appId: requestedAppId,
      appVersion: requestedVersion,
      jvmState: result.jvm.state,
      nativeState: result.native.state,
    })
    if (allowSchedule && isProgressActive(result)) {
      if (performance.now() >= progressDeadline) {
        finishProgress(true)
        return
      }
      progressPolling.value = true
      progressTimer = setTimeout(() => {
        void pollProgress(generation, true)
      }, Math.min(progressIntervalMs, Math.max(0, progressDeadline - performance.now())))
    } else {
      finishProgress()
    }
  } catch (failure) {
    if (generation === progressGeneration && !operation.signal.aborted) {
      console.warn('[SymbolVersionDetailView] 版本双进度查询失败', { appId: requestedAppId, appVersion: requestedVersion })
      progressError.value = errorMessage(failure)
      finishProgress()
    }
  } finally {
    if (progressController === operation) progressController = null
    if (generation === progressGeneration) progressLoading.value = false
  }
}

/** 触发版本进度读取；withPolling 为 true 时在活跃状态下开启 5 秒/5 分钟有界轮询。 */
function loadProgress(withPolling: boolean) {
  finishProgress()
  if (!hasValidVersion.value || authInvalidated.value) return
  const generation = progressGeneration
  if (withPolling) {
    progressDeadline = performance.now() + progressLimitMs
    progressDeadlineTimer = setTimeout(() => {
      if (generation === progressGeneration) finishProgress(true)
    }, progressLimitMs)
  }
  void pollProgress(generation, withPolling)
}

/** 加载当前版本的聚合覆盖摘要，供顶部双卡片与计数徽章展示。 */
async function loadSummary() {
  if (!hasValidVersion.value || authInvalidated.value) return
  summaryController?.abort()
  /** 旧请求即使晚于重试完成，也不能覆盖当前摘要。 */
  const operation = new AbortController()
  summaryController = operation
  summaryState.value = 'loading'
  versionSummary.value = null
  try {
    const page = await symbolApi.listVersions(appId.value, { appVersion: appVersion.value, limit: 1 }, operation.signal)
    if (operation.signal.aborted) return
    versionSummary.value = page.items[0] ?? null
    summaryState.value = 'ready'
    console.info('[SymbolVersionDetailView] 版本覆盖摘要加载完成', { hasFiles: !!versionSummary.value })
  } catch {
    if (operation.signal.aborted) return
    summaryState.value = 'error'
    console.warn('[SymbolVersionDetailView] 版本覆盖摘要加载失败')
  }
}

/** 加载当前版本下选定类型的符号文件分页列表。 */
async function loadFiles(cursor?: string) {
  if (!hasValidVersion.value || authInvalidated.value) return
  const token = ++listToken
  const requestedAppId = appId.value
  const requestedVersion = appVersion.value
  listController?.abort()
  listController = new AbortController()
  if (cursor) {
    loadingMore.value = true
  } else {
    loading.value = true
    items.value = []
    nextCursor.value = null
    expandedIds.value = new Set()
  }
  error.value = null
  try {
    const page = await symbolApi.list(
      requestedAppId,
      {
        type: symbolType.value,
        appVersion: requestedVersion,
        mappingScope: symbolType.value === 'MAPPING' ? (filterScope.value || undefined) : undefined,
        buildId: symbolType.value === 'MAPPING' ? (filterBuildId.value.trim() || undefined) : undefined,
        abi: symbolType.value === 'NATIVE_SO' ? (filterAbi.value || undefined) : undefined,
        elfBuildId: symbolType.value === 'NATIVE_SO' ? (filterElf.value.trim() || undefined) : undefined,
        cursor,
      },
      listController.signal,
    )
    if (token !== listToken || appId.value !== requestedAppId || appVersion.value !== requestedVersion) return
    items.value = cursor ? [...items.value, ...page.items] : page.items
    nextCursor.value = page.nextCursor
    console.info('[SymbolVersionDetailView] 单版本符号明细加载完成', {
      appId: requestedAppId,
      appVersion: requestedVersion,
      type: symbolType.value,
      loadedCount: items.value.length,
    })
  } catch (requestError) {
    if (token === listToken && !(requestError instanceof DOMException && requestError.name === 'AbortError')) {
      console.warn('[SymbolVersionDetailView] 单版本符号明细加载失败', { appId: requestedAppId, appVersion: requestedVersion })
      error.value = errorMessage(requestError)
    }
  } finally {
    if (token === listToken) {
      loading.value = false
      loadingMore.value = false
    }
  }
}

/** 切换内嵌标签（mapping / SO）并重置对应明细筛选。 */
function changeType(nextType: 'MAPPING' | 'NATIVE_SO') {
  if (symbolType.value === nextType) return
  symbolType.value = nextType
  filterScope.value = ''
  filterBuildId.value = ''
  filterAbi.value = ''
  filterElf.value = ''
  void loadFiles()
}

/** 键盘左右切换内嵌标签。 */
function moveTab() {
  changeType(symbolType.value === 'MAPPING' ? 'NATIVE_SO' : 'MAPPING')
  document.getElementById(`version-tab-${symbolType.value}`)?.focus()
}

/** 点击 ABI 快捷筛选项立即刷新 SO 列表。 */
function selectAbi(abi: string) {
  if (filterAbi.value === abi) return
  filterAbi.value = abi
  void loadFiles()
}

/** 点击 mapping 范围快捷筛选项立即刷新 mapping 列表。 */
function selectScope(scope: '' | 'default' | 'build') {
  if (filterScope.value === scope) return
  filterScope.value = scope
  if (scope === 'default') filterBuildId.value = ''
  void loadFiles()
}

/** 提交精确过滤（buildId / ELF Build ID）。 */
function applyFilter() {
  void loadFiles()
}

/** 重置当前标签下的筛选条件。 */
function resetFilters() {
  filterScope.value = ''
  filterBuildId.value = ''
  filterAbi.value = ''
  filterElf.value = ''
  void loadFiles()
}

/** 加载下一页文件。 */
function loadNextPage() {
  if (!nextCursor.value || loading.value || loadingMore.value) return
  void loadFiles(nextCursor.value)
}

/** 切换单行文件详情展开状态。 */
function toggleDetails(symbolId: string) {
  const next = new Set(expandedIds.value)
  if (next.has(symbolId)) next.delete(symbolId)
  else next.add(symbolId)
  expandedIds.value = next
}

/**
 * 列表内完整 ELF Build ID 复制成功时清除旧的手动降级提示。
 *
 * @param symbol 当前符号文件记录
 */
function handleElfCopied(symbol: SymbolFileMetadata): void {
  if (copyFallbackId.value === symbol.symbolId) {
    copyFallbackId.value = null
  }
  console.info('[SymbolVersionDetailView] 已复制完整 ELF Build ID', { symbolId: symbol.symbolId })
}

/**
 * 剪贴板不可用时展开当前行详情抽屉，保留手动选择完整 ELF Build ID 的降级通道。
 *
 * @param symbol 当前符号文件记录
 */
function handleElfCopyFailed(symbol: SymbolFileMetadata): void {
  copyFallbackId.value = symbol.symbolId
  const next = new Set(expandedIds.value)
  next.add(symbol.symbolId)
  expandedIds.value = next
  console.warn('[SymbolVersionDetailView] 复制 ELF Build ID 失败，已展开详情供手动复制', { symbolId: symbol.symbolId })
}

/** 带修订号条件删除单个符号文件，成功后同步刷新摘要与列表。 */
async function removeFile(symbol: SymbolFileMetadata) {
  if (!canEdit.value || mutating.value) return
  const label = symbol.abi ?? symbol.buildId ?? '版本默认'
  if (!window.confirm(`确认删除 ${symbol.appVersion ?? appVersion.value} / ${label} 的文件修订号 ${symbol.revision}？已有成功 Crash 保持固定，Native 原始现场不变。`)) return
  const requestedAppId = appId.value
  const operation = new AbortController()
  deleteController = operation
  mutating.value = true
  error.value = null
  success.value = null
  try {
    await symbolApi.remove(requestedAppId, symbol.symbolId, symbol.revision, operation.signal)
    if (operation.signal.aborted || appId.value !== requestedAppId) return
    console.info('[SymbolVersionDetailView] 符号文件删除成功', { symbolId: symbol.symbolId, revision: symbol.revision })
    success.value = '文件已删除并保留审计；已有成功 Crash 结果保持固定，Native 原始现场不变。'
    await Promise.all([loadSummary(), loadFiles()])
    loadProgress(false)
  } catch (failure) {
    if (operation.signal.aborted || appId.value !== requestedAppId) return
    const message = failure instanceof ApiError && failure.status === 409
      ? '符号表版本已变化，请刷新列表后重新确认。'
      : errorMessage(failure)
    await Promise.all([loadSummary(), loadFiles()])
    error.value = message
  } finally {
    if (deleteController === operation) {
      deleteController = null
      mutating.value = false
    }
  }
}

/** 手动打开本版本上传弹窗，默认选中当前标签类型并锁定版本号。 */
function openUpload(type: 'MAPPING' | 'NATIVE_SO' = symbolType.value) {
  if (!canEdit.value || !hasValidVersion.value) return
  uploadInitialType.value = type
  uploadInitialBuildId.value = ''
  uploadTargetAbi.value = undefined
  uploadTargetElfBuildId.value = undefined
  uploadOpen.value = true
}

/** 上传或冲突替换成功后刷新本版本明细、覆盖摘要并启动版本进度轮询。 */
function handleUploaded(payload: SymbolUploadCompleted) {
  uploadOpen.value = false
  uploadTargetAbi.value = undefined
  uploadTargetElfBuildId.value = undefined
  uploadInitialBuildId.value = ''
  success.value = payload.message
  symbolType.value = payload.type
  void Promise.all([loadSummary(), loadFiles()])
  loadProgress(true)
}

/** 认证失效时立即中止在途请求并清空敏感元数据与进度。 */
function invalidateForAuth() {
  if (authInvalidated.value) return
  authInvalidated.value = true
  uploadOpen.value = false
  listToken += 1
  listController?.abort()
  summaryController?.abort()
  deleteController?.abort()
  resetProgress()
  items.value = []
  versionSummary.value = null
  nextCursor.value = null
  loading.value = false
  loadingMore.value = false
  copyFallbackId.value = null
  error.value = null
  success.value = null
  console.info('[SymbolVersionDetailView] 会话失效，已清除单版本符号明细与进度')
}

window.addEventListener('apm:auth-expired', invalidateForAuth)
watch(() => session.isAuthenticated, (authenticated, previouslyAuthenticated) => {
  if (!authenticated && previouslyAuthenticated) invalidateForAuth()
  else if (authenticated && !previouslyAuthenticated && authInvalidated.value) {
    authInvalidated.value = false
    console.info('[SymbolVersionDetailView] 新会话已建立，重新加载单版本符号详情')
    void Promise.all([loadSummary(), loadFiles()])
    loadProgress(false)
  }
}, { flush: 'sync' })

/** 监听应用与版本参数变化，加载版本摘要、明细与一次双进度，并处理崩溃详情深链。 */
watch(
  () => [
    appId.value,
    route.query.appVersion,
    route.query.type,
    route.query.buildId,
    route.query.targetAbi,
    route.query.targetElfBuildId,
  ],
  () => {
    listToken += 1
    listController?.abort()
    summaryController?.abort()
    deleteController?.abort()
    resetProgress()
    versionSummary.value = null
    items.value = []
    nextCursor.value = null
    filterScope.value = ''
    filterBuildId.value = ''
    filterAbi.value = ''
    filterElf.value = ''
    copyFallbackId.value = null
    error.value = null
    success.value = null

    if (!hasValidVersion.value) {
      uploadOpen.value = false
      return
    }
    const deepType = route.query.type === 'NATIVE_SO' ? 'NATIVE_SO' : route.query.type === 'MAPPING' ? 'MAPPING' : null
    const deepBuildId = typeof route.query.buildId === 'string' ? route.query.buildId : ''
    const deepAbi = typeof route.query.targetAbi === 'string' ? route.query.targetAbi : undefined
    const deepElf = typeof route.query.targetElfBuildId === 'string' ? route.query.targetElfBuildId : undefined
    symbolType.value = deepType ?? 'MAPPING'

    const hasUploadIntent = Boolean(deepType || deepBuildId || (deepAbi && deepElf))
    if (hasUploadIntent) {
      uploadInitialType.value = deepType ?? 'MAPPING'
      uploadInitialBuildId.value = deepType === 'NATIVE_SO' ? '' : deepBuildId
      uploadTargetAbi.value = deepType === 'NATIVE_SO' ? deepAbi : undefined
      uploadTargetElfBuildId.value = deepType === 'NATIVE_SO' ? deepElf : undefined
      uploadOpen.value = canEdit.value
    } else {
      uploadOpen.value = false
    }
    void Promise.all([loadSummary(), loadFiles()])
    loadProgress(false)
  },
  { immediate: true },
)

/** 应用权限异步就绪后，来自崩溃详情的深链仍可自动打开上传弹窗。 */
watch(canEdit, allowed => {
  const hasUploadIntent = Boolean(route.query.type || route.query.buildId || (route.query.targetAbi && route.query.targetElfBuildId))
  if (allowed && hasValidVersion.value && hasUploadIntent) {
    uploadOpen.value = true
  } else if (!allowed) {
    uploadOpen.value = false
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('apm:auth-expired', invalidateForAuth)
  listToken += 1
  listController?.abort()
  summaryController?.abort()
  deleteController?.abort()
  finishProgress()
})
</script>

<template>
  <AppLayout :app-id="appId">
    <div class="breadcrumb">
      <RouterLink :to="{ name: 'app-settings', params: { appId } }">应用设置</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <RouterLink :to="{ name: 'app-symbols', params: { appId } }">符号表管理</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <span>{{ hasValidVersion ? `版本 ${appVersion}` : '未指定版本' }}</span>
    </div>

    <section v-if="!hasValidVersion" class="panel empty-state symbol-invalid-version">
      <h2>缺少有效的应用版本参数</h2>
      <p>请从符号表版本总览选择一个应用版本，再查看其符号文件与还原进度。</p>
      <RouterLink class="button button-primary" :to="{ name: 'app-symbols', params: { appId } }">返回版本总览</RouterLink>
    </section>

    <template v-else>
      <header class="page-header symbol-page-heading">
        <div>
          <h1>版本 {{ appVersion }}</h1>
          <p class="subtitle">集中管理本版本的 mapping 与 SO 符号文件，并查看同版本 JVM / Native 后台还原进展。</p>
        </div>
        <div class="symbol-header-actions">
          <AppButton v-if="canEdit" variant="primary" class="symbol-upload-trigger" type="button" @click="openUpload()">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
              <path d="M12 16V4m-4 4 4-4 4 4M4 15v5h16v-5" />
            </svg>
            上传符号表
          </AppButton>
          <span v-else class="symbol-readonly">只读权限</span>
          <AppButton type="button" @click="router.push({ name: 'app-symbols', params: { appId } })">返回版本列表</AppButton>
        </div>
      </header>

      <StatusMessage v-if="error" kind="error" :message="error" @retry="loadFiles" />
      <div v-if="success" class="notice notice-success symbol-banner-space" role="status">{{ success }}</div>

      <section class="panel symbol-progress-panel" aria-label="版本符号覆盖与后台还原进度">
        <div class="symbol-progress-header">
          <div>
            <h2>版本覆盖与后台还原进度</h2>
            <p class="symbol-progress-note">同版本文件共享进度；计数仅表示本轮后台工作，空闲不证明全部历史事件已成功。</p>
          </div>
          <div class="symbol-progress-controls">
            <span v-if="progressPolling" class="symbol-polling-tag" role="status">每 5 秒追踪中…</span>
            <span v-else-if="progressTimedOut" class="symbol-timeout-tag" role="status">自动查询已停止，可刷新进度。</span>
            <AppButton type="button" :disabled="progressLoading" @click="loadProgress(true)">
              {{ progressLoading ? '查询中…' : '刷新进度' }}
            </AppButton>
          </div>
        </div>

        <StatusMessage v-if="summaryState === 'error'" kind="error" message="版本覆盖摘要加载失败，暂时无法确认文件覆盖情况。" action-label="重试加载摘要" @retry="loadSummary" />
        <p v-if="progressError" class="field-error symbol-progress-error" role="alert">{{ progressError }}</p>
        <div class="symbol-progress-grid">
          <article class="symbol-summary-card">
            <div class="symbol-summary-top">
              <strong>JVM mapping</strong>
              <span v-if="progress" class="symbol-state-badge" :class="`state-${progress.jvm.state}`">
                {{ SYMBOL_PROGRESS_LABELS[progress.jvm.state] ?? progress.jvm.state }}
              </span>
            </div>
            <p class="symbol-summary-coverage">
              <template v-if="summaryState === 'loading'">正在加载覆盖摘要…</template>
              <template v-else-if="summaryState === 'error'">覆盖情况未知</template>
              <template v-else-if="versionSummary && versionSummary.mappingCount > 0">
                默认：{{ versionSummary.hasDefaultMapping ? '已上传' : '未上传' }} · 构建专用：{{ versionSummary.buildMappingCount }} 份
              </template>
              <template v-else>尚未上传本版本 mapping</template>
            </p>
            <p v-if="progress" class="symbol-summary-metrics">
              本轮成功确认 {{ progress.jvm.succeededCount }} · 失败尝试 {{ progress.jvm.failedCount }}
            </p>
            <p v-else-if="progressLoading" class="symbol-summary-metrics">正在查询进度…</p>
            <p v-if="progress?.jvm.errorCategory" class="symbol-summary-error">原因：{{ progress.jvm.errorCategory }}</p>
          </article>

          <article class="symbol-summary-card">
            <div class="symbol-summary-top">
              <strong>Native SO</strong>
              <span v-if="progress" class="symbol-state-badge" :class="`state-${progress.native.state}`">
                {{ SYMBOL_PROGRESS_LABELS[progress.native.state] ?? progress.native.state }}
              </span>
            </div>
            <p class="symbol-summary-coverage">
              <template v-if="summaryState === 'loading'">正在加载覆盖摘要…</template>
              <template v-else-if="summaryState === 'error'">覆盖情况未知</template>
              <template v-else-if="versionSummary && versionSummary.nativeSoCount > 0">
                SO：{{ versionSummary.nativeSoCount }} 份 · 架构：{{ versionSummary.nativeAbis.join('、') }}
              </template>
              <template v-else>尚未上传本版本 SO 符号</template>
            </p>
            <p v-if="progress" class="symbol-summary-metrics">
              状态更新 {{ progress.native.publishedCount }} 次 · 新增失败单元 {{ progress.native.failedUnitCount }} 次（不是完成事件数）
            </p>
            <p v-else-if="progressLoading" class="symbol-summary-metrics">正在查询进度…</p>
            <p v-if="progress?.native.errorCategory" class="symbol-summary-error">原因：{{ progress.native.errorCategory }}</p>
          </article>
        </div>
      </section>

      <section class="panel symbol-workspace" aria-label="单版本符号文件列表">
        <div class="symbol-tabs" role="tablist" aria-label="符号文件类型">
          <button
            id="version-tab-MAPPING"
            type="button"
            role="tab"
            :aria-selected="symbolType === 'MAPPING'"
            :tabindex="symbolType === 'MAPPING' ? 0 : -1"
            aria-controls="version-symbol-content"
            @click="changeType('MAPPING')"
            @keydown.left.prevent="moveTab"
            @keydown.right.prevent="moveTab"
          >
            mapping 符号表
            <span v-if="versionSummary" class="symbol-tab-count">{{ versionSummary.mappingCount }}</span>
          </button>
          <button
            id="version-tab-NATIVE_SO"
            type="button"
            role="tab"
            :aria-selected="symbolType === 'NATIVE_SO'"
            :tabindex="symbolType === 'NATIVE_SO' ? 0 : -1"
            aria-controls="version-symbol-content"
            @click="changeType('NATIVE_SO')"
            @keydown.left.prevent="moveTab"
            @keydown.right.prevent="moveTab"
          >
            SO 符号表
            <span v-if="versionSummary" class="symbol-tab-count">{{ versionSummary.nativeSoCount }}</span>
          </button>
        </div>

        <div id="version-symbol-content" role="tabpanel" :aria-labelledby="`version-tab-${symbolType}`">
          <form class="symbol-subfilter-bar" @submit.prevent="applyFilter">
            <div v-if="symbolType === 'NATIVE_SO'" class="symbol-pill-group" role="group" aria-label="ABI 快捷筛选">
              <button type="button" class="symbol-pill" :class="{ active: filterAbi === '' }" @click="selectAbi('')">全部架构</button>
              <button
                v-for="abi in availableAbis"
                :key="abi"
                type="button"
                class="symbol-pill"
                :class="{ active: filterAbi === abi }"
                @click="selectAbi(abi)"
              >{{ abi }}</button>
            </div>
            <div v-else class="symbol-pill-group" role="group" aria-label="mapping 范围快捷筛选">
              <button type="button" class="symbol-pill" :class="{ active: filterScope === '' }" @click="selectScope('')">全部范围</button>
              <button type="button" class="symbol-pill" :class="{ active: filterScope === 'default' }" @click="selectScope('default')">版本默认</button>
              <button type="button" class="symbol-pill" :class="{ active: filterScope === 'build' }" @click="selectScope('build')">构建专用</button>
            </div>

            <div class="symbol-search-inline">
              <template v-if="symbolType === 'NATIVE_SO'">
                <label class="sr-only" for="version-filter-elf">ELF Build ID</label>
                <input id="version-filter-elf" v-model="filterElf" maxlength="128" placeholder="输入完整 ELF Build ID">
              </template>
              <template v-else>
                <label class="sr-only" for="version-filter-build-id">构建标识</label>
                <input id="version-filter-build-id" v-model="filterBuildId" maxlength="256" :disabled="filterScope === 'default'" placeholder="输入完整 buildId">
              </template>
              <AppButton type="button" :disabled="loading" @click="resetFilters">重置</AppButton>
              <AppButton variant="primary" type="submit" :disabled="loading">{{ loading ? '查询中…' : '查询' }}</AppButton>
            </div>
          </form>

          <div v-if="loading" class="loading-state"><p>正在加载符号文件…</p></div>
          <div v-else-if="items.length === 0" class="empty-state symbol-empty">
            <h3>暂无符合条件的{{ symbolType === 'MAPPING' ? ' mapping ' : ' SO ' }}文件</h3>
            <p>版本 {{ appVersion }} 当前筛选下没有活动符号文件。</p>
            <p class="symbol-empty-help">{{ canEdit ? '调整筛选条件，或点击右上角上传符号表。' : '请调整筛选条件，或联系应用管理员上传。' }}</p>
          </div>

          <div v-else class="table-wrap">
            <table class="data-table symbol-detail-table">
              <thead v-if="symbolType === 'NATIVE_SO'">
                <tr>
                  <th class="so-col-file">模块文件</th>
                  <th class="so-col-abi">CPU 架构</th>
                  <th class="so-col-cap">符号能力</th>
                  <th class="so-col-elf">ELF Build ID</th>
                  <th class="so-col-time">更新时间</th>
                  <th class="so-col-actions">操作</th>
                </tr>
              </thead>
              <thead v-else>
                <tr>
                  <th class="map-col-scope">适用范围</th>
                  <th class="map-col-build">构建标识</th>
                  <th class="map-col-file">符号文件</th>
                  <th class="map-col-time">更新时间</th>
                  <th class="map-col-actions">操作</th>
                </tr>
              </thead>

              <tbody v-if="symbolType === 'NATIVE_SO'">
                <template v-for="item in items" :key="item.symbolId">
                  <tr>
                    <td>
                      <strong class="symbol-filename">{{ item.originalFilename }}</strong>
                      <span class="symbol-meta-line">
                        {{ formatSymbolBytes(item.sizeBytes) }} · r{{ item.revision }}
                        <span v-if="item.uploadSource === 'BUILD_PLUGIN'" class="symbol-source-badge">构建自动上传</span>
                      </span>
                    </td>
                    <td><span class="symbol-badge">{{ item.abi }}</span></td>
                    <td>
                      <div class="symbol-cap-badges" :aria-label="`函数符号${item.hasFunctionSymbols ? '有' : '无'}，调试信息${item.hasDebugInfo ? '有' : '无'}，行信息${item.hasDebugLine ? '有' : '无'}`">
                        <span class="cap-chip" :class="{ present: item.hasFunctionSymbols }" :title="item.hasFunctionSymbols ? '包含已定义函数符号' : '无函数符号'">函数</span>
                        <span class="cap-chip" :class="{ present: item.hasDebugInfo }" :title="item.hasDebugInfo ? '包含调试信息' : '无调试信息'">调试</span>
                        <span class="cap-chip" :class="{ present: item.hasDebugLine }" :title="item.hasDebugLine ? '包含行号信息' : '无行号信息'">行号</span>
                      </div>
                    </td>
                    <td>
                      <div v-if="item.elfBuildId" class="symbol-elf-cell">
                        <TruncatedId :value="item.elfBuildId" class="symbol-elf-short" />
                        <CopyableValue
                          button-only
                          :label="`${item.originalFilename} 的完整 ELF Build ID`"
                          :value="item.elfBuildId"
                          :show-fallback="false"
                          class="symbol-copy-btn"
                          @copied="handleElfCopied(item)"
                          @failed="handleElfCopyFailed(item)"
                        />
                      </div>
                    </td>
                    <td>
                      <span class="symbol-date">{{ formatSymbolTime(item.updatedAt, 'date') }}</span>
                      <small class="symbol-secondary">{{ formatSymbolTime(item.updatedAt, 'time') }}</small>
                    </td>
                    <td>
                      <div class="symbol-inline-actions">
                        <button class="link-button" type="button" :aria-expanded="expandedIds.has(item.symbolId)" @click="toggleDetails(item.symbolId)">
                          {{ expandedIds.has(item.symbolId) ? '收起' : '详情' }}
                        </button>
                        <button v-if="canEdit" class="link-button danger symbol-delete" type="button" :disabled="mutating" @click="removeFile(item)">删除</button>
                      </div>
                    </td>
                  </tr>
                  <tr v-if="expandedIds.has(item.symbolId)" class="symbol-detail-drawer-row">
                    <td colspan="6">
                      <dl class="symbol-expanded-dl">
                        <div>
                          <dt>完整 ELF Build ID</dt>
                          <dd v-if="copyFallbackId === item.symbolId">
                            <code class="symbol-fallback-code">{{ item.elfBuildId }}</code>
                            <span class="copy-fallback-hint" role="alert">剪贴板不可用，请手动复制上方完整标识。</span>
                          </dd>
                          <dd v-else class="id-inline-row">
                            <TruncatedId :value="item.elfBuildId" />
                            <CopyableValue button-only label="完整 ELF Build ID" :value="item.elfBuildId" />
                          </dd>
                        </div>
                        <div>
                          <dt>SHA-256</dt>
                          <dd class="id-inline-row">
                            <TruncatedId :value="item.sha256" />
                            <CopyableValue button-only label="SHA-256" :value="item.sha256" />
                          </dd>
                        </div>
                        <div><dt>文件修订号 / 上传来源</dt><dd>修订号 {{ item.revision }} · {{ formatSymbolUploadSource(item) }}</dd></div>
                      </dl>
                    </td>
                  </tr>
                </template>
              </tbody>

              <tbody v-else>
                <template v-for="item in items" :key="item.symbolId">
                  <tr>
                    <td>
                      <span class="symbol-badge" :class="{ 'symbol-badge-default': !item.buildId }">
                        {{ item.buildId ? '构建专用' : '版本默认' }}
                      </span>
                    </td>
                    <td>
                      <div v-if="item.buildId" class="id-inline-row">
                        <TruncatedId :value="item.buildId" class="symbol-build" />
                        <CopyableValue button-only label="构建标识" :value="item.buildId" />
                      </div>
                      <span v-else class="symbol-secondary">无专用登记时使用</span>
                    </td>
                    <td>
                      <strong class="symbol-filename">{{ item.originalFilename }}</strong>
                      <span class="symbol-meta-line">
                        {{ formatSymbolBytes(item.sizeBytes) }} · r{{ item.revision }}
                        <span v-if="item.uploadSource === 'BUILD_PLUGIN'" class="symbol-source-badge">构建自动上传</span>
                      </span>
                    </td>
                    <td>
                      <span class="symbol-date">{{ formatSymbolTime(item.updatedAt, 'date') }}</span>
                      <small class="symbol-secondary">{{ formatSymbolTime(item.updatedAt, 'time') }}</small>
                    </td>
                    <td>
                      <div class="symbol-inline-actions">
                        <button class="link-button" type="button" :aria-expanded="expandedIds.has(item.symbolId)" @click="toggleDetails(item.symbolId)">
                          {{ expandedIds.has(item.symbolId) ? '收起' : '详情' }}
                        </button>
                        <button v-if="canEdit" class="link-button danger symbol-delete" type="button" :disabled="mutating" @click="removeFile(item)">删除</button>
                      </div>
                    </td>
                  </tr>
                  <tr v-if="expandedIds.has(item.symbolId)" class="symbol-detail-drawer-row">
                    <td colspan="5">
                      <dl class="symbol-expanded-dl">
                        <div>
                          <dt>SHA-256</dt>
                          <dd class="id-inline-row">
                            <TruncatedId :value="item.sha256" />
                            <CopyableValue button-only label="SHA-256" :value="item.sha256" />
                          </dd>
                        </div>
                        <div><dt>文件修订号 / 上传来源</dt><dd>修订号 {{ item.revision }} · {{ formatSymbolUploadSource(item) }}</dd></div>
                      </dl>
                    </td>
                  </tr>
                </template>
              </tbody>
            </table>
          </div>

          <div v-if="!loading" class="symbol-list-footer">
            <span>{{ nextCursor ? '还有更多文件，可继续加载' : `已显示全部 ${items.length} 份文件` }}</span>
            <AppButton v-if="nextCursor" class="symbol-pagination" type="button" :disabled="loading || loadingMore" @click="loadNextPage">
              {{ loadingMore ? '正在加载…' : '加载更多' }}
            </AppButton>
          </div>
        </div>
      </section>

      <SymbolUploadDialog
        :open="uploadOpen"
        :app-id="appId"
        :can-edit="canEdit"
        :initial-type="uploadInitialType"
        :initial-app-version="appVersion"
        :lock-app-version="true"
        :initial-build-id="uploadInitialBuildId"
        :target-abi="uploadTargetAbi"
        :target-elf-build-id="uploadTargetElfBuildId"
        @close="uploadOpen = false"
        @uploaded="handleUploaded"
      />
    </template>
  </AppLayout>
</template>

<style scoped>
.symbol-page-heading { margin-bottom: var(--space-20); }
.breadcrumb > span:last-child, .symbol-page-heading > div:first-child, .symbol-empty {
  min-width: 0;
  overflow-wrap: anywhere;
}
.symbol-header-actions { flex-shrink: 0; display: flex; align-items: center; gap: var(--space-10); }
.symbol-upload-trigger { display: inline-flex; gap: var(--space-8); align-items: center; }
.symbol-readonly { font-size: var(--font-size-12); color: var(--muted); }
.symbol-banner-space { margin-bottom: var(--space-16); }
.symbol-invalid-version { padding: var(--space-48) var(--space-24); }
.symbol-progress-panel { padding: var(--space-20) var(--space-24); margin-bottom: var(--space-18); }
.symbol-progress-header { display: flex; justify-content: space-between; align-items: flex-start; gap: var(--space-16); margin-bottom: var(--space-14); }
.symbol-progress-header h2 { margin: 0; font-size: var(--font-size-15); }
.symbol-progress-note { margin: var(--space-4) 0 0; color: var(--muted); font-size: var(--font-size-12); }
.symbol-progress-controls { display: flex; align-items: center; gap: var(--space-10); flex-shrink: 0; }
.symbol-polling-tag { font-size: var(--font-size-12); color: var(--primary); }
.symbol-timeout-tag { font-size: var(--font-size-12); color: var(--warning); }
.symbol-progress-error { margin: 0 0 var(--space-12); }
.symbol-progress-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--space-14); }
.symbol-summary-card { padding: var(--space-14) var(--space-16); border: 1px solid var(--line); border-radius: var(--radius-md); background: var(--surface-soft); }
.symbol-summary-top { display: flex; justify-content: space-between; align-items: center; gap: var(--space-8); margin-bottom: var(--space-8); }
.symbol-summary-coverage { margin: 0 0 var(--space-6); font-size: var(--font-size-12); color: var(--muted-strong); }
.symbol-summary-metrics { margin: 0; font-size: var(--font-size-12); color: var(--muted); }
.symbol-summary-error { margin: var(--space-6) 0 0; font-size: var(--font-size-12); color: var(--danger); }
.symbol-state-badge { display: inline-block; padding: var(--space-2) var(--space-8); border-radius: var(--radius-999); font-size: var(--font-size-11); font-weight: 600; background: var(--surface-muted); color: var(--muted-strong); }
.symbol-state-badge.state-running, .symbol-state-badge.state-queued { background: var(--primary-soft); color: var(--primary); }
.symbol-state-badge.state-retry_wait, .symbol-state-badge.state-waiting_mapping, .symbol-state-badge.state-waiting_symbols { background: var(--warning-soft); color: var(--warning); }
.symbol-workspace { overflow: hidden; margin-bottom: var(--space-20); }
.symbol-tabs { display: flex; gap: var(--space-28); padding: 0 var(--space-24); border-bottom: 1px solid var(--line); }
.symbol-tabs [role="tab"] { position: relative; display: inline-flex; align-items: center; gap: var(--space-8); border: 0; background: none; padding: var(--space-16) 0 var(--space-14); color: var(--muted-strong); font: inherit; font-size: var(--font-size-14); font-weight: 600; cursor: pointer; }
.symbol-tabs [aria-selected="true"] { color: var(--primary); }
.symbol-tabs [aria-selected="true"]::after { content: ''; position: absolute; height: 3px; border-radius: var(--radius-3) var(--radius-3) 0 0; background: var(--primary); bottom: -1px; left: 0; right: 0; }
.symbol-tab-count { display: inline-flex; align-items: center; justify-content: center; min-width: 20px; height: 18px; padding: 0 var(--space-6); border-radius: var(--radius-999); background: var(--surface-muted); color: var(--muted-strong); font-size: var(--font-size-11); font-weight: 600; }
.symbol-subfilter-bar { display: flex; justify-content: space-between; align-items: center; gap: var(--space-14); flex-wrap: wrap; padding: var(--space-14) var(--space-24); border-bottom: 1px solid var(--line); background: var(--surface-soft); }
.symbol-pill-group { display: flex; align-items: center; gap: var(--space-6); flex-wrap: wrap; }
.symbol-pill { border: 1px solid var(--line); background: var(--surface); color: var(--muted-strong); border-radius: var(--radius-999); padding: var(--space-5) var(--space-12); font: inherit; font-size: var(--font-size-12); cursor: pointer; }
.symbol-pill.active { border-color: var(--primary); background: var(--primary-soft); color: var(--primary); font-weight: 600; }
.symbol-search-inline { display: flex; align-items: center; gap: var(--space-8); }
.symbol-search-inline input { width: 240px; min-width: 0; height: var(--control-sm); padding: 0 var(--space-10); font-size: var(--font-size-12-5); }
.sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0 0 0 0); white-space: nowrap; }
.symbol-detail-table { width: 100%; table-layout: fixed; }
.symbol-detail-table th, .symbol-detail-table td { white-space: normal; overflow-wrap: anywhere; padding: var(--space-12) var(--space-16); vertical-align: middle; }
.symbol-detail-table th { background: var(--surface-soft); font-size: var(--font-size-11); font-weight: 600; }
.so-col-file { width: 28%; }
.so-col-abi { width: 12%; }
.so-col-cap { width: 16%; }
.so-col-elf { width: 22%; }
.so-col-time { width: 11%; }
.so-col-actions { width: 11%; }
.map-col-scope { width: 15%; }
.map-col-build { width: 25%; }
.map-col-file { width: 32%; }
.map-col-time { width: 15%; }
.map-col-actions { width: 13%; }
.symbol-filename { font-weight: 600; font-size: var(--font-size-13); display: block; line-height: var(--leading-1-4); }
.symbol-meta-line { display: block; color: var(--muted); font-size: var(--font-size-11); margin-top: var(--space-2); }
.symbol-source-badge { display: inline-block; margin-left: var(--space-6); padding: var(--space-1) var(--space-6); border-radius: var(--radius-4); font-size: var(--font-size-11); color: var(--primary); background: var(--primary-soft); }
.symbol-badge { display: inline-block; padding: var(--space-2) var(--space-8); border-radius: var(--radius-4); background: var(--surface-muted); color: var(--muted-strong); font-size: var(--font-size-11); line-height: var(--leading-1-6); }
.symbol-badge-default { color: var(--primary); background: var(--primary-soft); }
.symbol-cap-badges { display: flex; align-items: center; gap: var(--space-4); flex-wrap: nowrap; }
.cap-chip { display: inline-block; padding: var(--space-1) var(--space-6); border-radius: var(--radius-4); font-size: var(--font-size-11); line-height: var(--leading-1-6); border: 1px dashed var(--line-strong); color: var(--muted); background: var(--surface-soft); }
.cap-chip.present { border-style: solid; border-color: var(--symbol-tab-border); background: var(--primary-soft); color: var(--primary); font-weight: 600; }
.symbol-elf-cell { display: flex; align-items: center; gap: var(--space-6); min-width: 0; }
.symbol-elf-short { flex: 0 1 auto; min-width: 0; font-size: var(--font-size-11); color: var(--muted-strong); }
.symbol-copy-btn { flex-shrink: 0; }
.symbol-build { flex: 0 1 auto; min-width: 0; font-size: var(--font-size-12); color: var(--muted-strong); }
.symbol-date { white-space: nowrap; font-size: var(--font-size-12); display: block; }
.symbol-secondary { color: var(--muted); font-size: var(--font-size-11); display: block; margin-top: var(--space-2); }
.symbol-inline-actions { display: flex; align-items: center; gap: var(--space-10); }
.symbol-inline-actions .link-button { font-size: var(--font-size-12); white-space: nowrap; }
.symbol-detail-drawer-row td { background: var(--surface-soft); padding: var(--space-12) var(--space-20); }
.symbol-expanded-dl { margin: 0; display: grid; grid-template-columns: repeat(auto-fit, minmax(260px, 1fr)); gap: var(--space-12) var(--space-20); }
.symbol-expanded-dl > div { min-width: 0; }
.symbol-expanded-dl dt { font-size: var(--font-size-11); color: var(--muted); margin-bottom: var(--space-4); }
.symbol-expanded-dl dd { margin: 0; min-width: 0; font-size: var(--font-size-11); overflow-wrap: anywhere; }
.symbol-expanded-dl dd.id-inline-row { overflow-wrap: normal; }
.symbol-fallback-code { display: block; overflow-wrap: anywhere; user-select: all; }
.copy-fallback-hint { display: block; margin-top: var(--space-4); color: var(--warning); }
.symbol-list-footer { padding: var(--space-14) var(--space-24); display: flex; justify-content: space-between; align-items: center; gap: var(--space-12); border-top: 1px solid var(--line); color: var(--muted); font-size: var(--font-size-12); }
.symbol-empty { padding: var(--space-44) var(--space-24); }
.symbol-empty h3 { color: var(--muted-strong); font-size: var(--font-size-14); margin: 0 0 var(--space-8); }
.symbol-empty-help { font-size: var(--font-size-12); margin-top: var(--space-6); }
</style>
