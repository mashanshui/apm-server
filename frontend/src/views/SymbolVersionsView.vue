<script setup lang="ts">
import AppButton from '../components/common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import AppSelect from '../components/AppSelect.vue'
import StatusMessage from '../components/StatusMessage.vue'
import SymbolUploadDialog, { type SymbolUploadCompleted } from '../components/SymbolUploadDialog.vue'
import { errorMessage } from '../api/http'
import { symbolApi } from '../api/symbolApi'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import type { SymbolVersionSummary } from '../types/symbol'
import { SUPPORTED_ABIS, formatSymbolTime } from '../utils/symbolFormat'

const route = useRoute()
const router = useRouter()
const apps = useAppStore()
/** 会话变化可能早于路由跳转完成。 */
const session = useSessionStore()
/** 认证失效后拒绝重新请求，直到新会话建立。 */
const authInvalidated = ref(false)
const appId = computed(() => String(route.params.appId))
const app = computed(() => apps.apps.find(item => item.appId === appId.value))
const canEdit = computed(() => !authInvalidated.value && (app.value?.role === 'OWNER' || app.value?.role === 'ADMIN'))
/** 符号类型筛选项。 */
const symbolTypeOptions = [
  { value: '', label: '全部类型' },
  { value: 'MAPPING', label: '含 mapping' },
  { value: 'NATIVE_SO', label: '含 SO' },
]
/** CPU 架构筛选项。 */
const abiOptions = [
  { value: '', label: '全部架构' },
  ...SUPPORTED_ABIS.map((abi) => ({ value: abi, label: abi })),
]

/** 当前页版本汇总列表。 */
const versions = ref<SymbolVersionSummary[]>([])
/** 当前应用缺失版本号的旧 mapping 数量。 */
const legacyUnversionedCount = ref(0)
/** 下一页不透明游标。 */
const nextCursor = ref<string | null>(null)
/** 首页加载状态。 */
const loading = ref(false)
/** 追加翻页加载状态。 */
const loadingMore = ref(false)
/** 页面级安全错误提示。 */
const error = ref<string | null>(null)
/** 最近一次上传成功提示与目标版本。 */
const success = ref<{ message: string; appVersion: string } | null>(null)

/** 筛选条件：精确应用版本、包含符号类型、CPU 架构。 */
const filterVersion = ref('')
const filterType = ref<'' | 'MAPPING' | 'NATIVE_SO'>('')
const filterAbi = ref('')

/** 全局上传弹窗状态。 */
const uploadOpen = ref(false)
let requestToken = 0
let listController: AbortController | null = null

/** 切换为 mapping 筛选时自动清空不适用的 ABI 条件。 */
watch(filterType, next => {
  if (next === 'MAPPING') filterAbi.value = ''
})

/** 加载当前应用的版本聚合分页列表并隔离旧应用响应。 */
async function load(cursor?: string) {
  if (authInvalidated.value) return
  const token = ++requestToken
  const requestedAppId = appId.value
  listController?.abort()
  listController = new AbortController()
  if (cursor) {
    loadingMore.value = true
  } else {
    loading.value = true
    versions.value = []
    nextCursor.value = null
  }
  error.value = null
  try {
    const page = await symbolApi.listVersions(
      requestedAppId,
      {
        appVersion: filterVersion.value.trim() || undefined,
        type: filterType.value || undefined,
        abi: filterType.value === 'MAPPING' ? undefined : (filterAbi.value || undefined),
        cursor,
      },
      listController.signal,
    )
    if (token !== requestToken || appId.value !== requestedAppId) return
    versions.value = cursor ? [...versions.value, ...page.items] : page.items
    legacyUnversionedCount.value = page.legacyUnversionedCount
    nextCursor.value = page.nextCursor
    console.info('[SymbolVersionsView] 版本总览加载完成', {
      appId: requestedAppId,
      loadedCount: versions.value.length,
      legacyUnversionedCount: legacyUnversionedCount.value,
      hasMore: Boolean(page.nextCursor),
    })
  } catch (requestError) {
    if (token === requestToken && !(requestError instanceof DOMException && requestError.name === 'AbortError')) {
      console.warn('[SymbolVersionsView] 版本总览加载失败', { appId: requestedAppId })
      error.value = errorMessage(requestError)
    }
  } finally {
    if (token === requestToken) {
      loading.value = false
      loadingMore.value = false
    }
  }
}

/** 按当前筛选条件重新查询版本总览。 */
function applyFilter() {
  void load()
}

/** 清空筛选条件并刷新版本总览。 */
function resetFilters() {
  filterVersion.value = ''
  filterType.value = ''
  filterAbi.value = ''
  void load()
}

/** 追加加载下一页版本汇总。 */
function loadNextPage() {
  if (!nextCursor.value || loading.value || loadingMore.value) return
  void load(nextCursor.value)
}

/** 跳转到单个应用版本的独立详情页。 */
function openVersion(version: string) {
  void router.push({
    name: 'app-symbol-version',
    params: { appId: appId.value },
    query: { appVersion: version },
  })
}

/** 打开全局上传弹窗。 */
function openUpload() {
  if (!canEdit.value) return
  error.value = null
  uploadOpen.value = true
}

/** 上传成功后刷新总览并提供快捷进入版本详情入口。 */
function handleUploaded(payload: SymbolUploadCompleted) {
  uploadOpen.value = false
  success.value = { message: payload.message, appVersion: payload.appVersion }
  void load()
}

/** 格式化版本行内的 mapping 覆盖摘要。 */
function mappingSummaryText(item: SymbolVersionSummary): string {
  if (item.mappingCount === 0) return '未上传'
  if (item.hasDefaultMapping && item.buildMappingCount > 0) return `默认 + ${item.buildMappingCount} 份专用`
  if (item.hasDefaultMapping) return '仅版本默认'
  return `${item.buildMappingCount} 份专用`
}

/** 认证失效时立即中止在途请求并清空页面敏感数据。 */
function invalidateForAuth() {
  if (authInvalidated.value) return
  authInvalidated.value = true
  uploadOpen.value = false
  requestToken += 1
  listController?.abort()
  versions.value = []
  legacyUnversionedCount.value = 0
  nextCursor.value = null
  loading.value = false
  loadingMore.value = false
  success.value = null
  error.value = null
  console.info('[SymbolVersionsView] 会话失效，已清除符号版本列表')
}

window.addEventListener('apm:auth-expired', invalidateForAuth)
watch(() => session.isAuthenticated, (authenticated, previouslyAuthenticated) => {
  if (!authenticated && previouslyAuthenticated) invalidateForAuth()
  else if (authenticated && !previouslyAuthenticated && authInvalidated.value) {
    authInvalidated.value = false
    console.info('[SymbolVersionsView] 新会话已建立，重新加载符号版本总览')
    void load()
  }
}, { flush: 'sync' })

/** 监听应用变化及深链参数：带 appVersion 的旧入口自动重定向到单版本详情页。 */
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
    const deepLinkVersion = typeof route.query.appVersion === 'string' ? route.query.appVersion : ''
    if (deepLinkVersion) {
      const nextQuery: Record<string, string> = { appVersion: deepLinkVersion }
      for (const key of ['type', 'buildId', 'targetAbi', 'targetElfBuildId'] as const) {
        const value = route.query[key]
        if (typeof value === 'string' && value) nextQuery[key] = value
      }
      console.info('[SymbolVersionsView] 检测到版本深链，重定向至单版本详情页', { appId: appId.value, appVersion: deepLinkVersion })
      void router.replace({ name: 'app-symbol-version', params: { appId: appId.value }, query: nextQuery })
      return
    }
    uploadOpen.value = false
    success.value = null
    error.value = null
    filterVersion.value = ''
    filterType.value = ''
    filterAbi.value = ''
    void load()
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  window.removeEventListener('apm:auth-expired', invalidateForAuth)
  requestToken += 1
  listController?.abort()
})
</script>

<template>
  <AppLayout :app-id="appId">
    <div class="breadcrumb">
      <RouterLink :to="{ name: 'app-settings', params: { appId } }">应用设置</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <span>符号表管理</span>
    </div>
    <header class="page-header symbol-page-heading">
      <div>
        <h1>符号表管理</h1>
        <p class="subtitle">按应用版本汇总查看 mapping 与 SO 符号覆盖，点击版本进入详情查看还原进度与文件明细。</p>
      </div>
      <div class="symbol-header-actions">
        <AppButton v-if="canEdit" variant="primary" class="symbol-upload-trigger" type="button" @click="openUpload">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
            <path d="M12 16V4m-4 4 4-4 4 4M4 15v5h16v-5" />
          </svg>
          上传符号表
        </AppButton>
        <span v-else class="symbol-readonly">只读权限</span>
        <AppButton type="button" @click="router.push({ name: 'app-settings', params: { appId } })">返回设置</AppButton>
      </div>
    </header>

    <StatusMessage v-if="error" kind="error" :message="error" @retry="load" />
    <div v-if="success" class="notice notice-success symbol-success-banner" role="status">
      <span>{{ success.message }}</span>
      <button class="link-button" type="button" @click="openVersion(success.appVersion)">查看版本 {{ success.appVersion }} 详情 →</button>
    </div>

    <div v-if="legacyUnversionedCount > 0" class="notice symbol-legacy-banner" role="region" aria-label="旧无版本记录提示">
      <span>当前应用存在 <strong>{{ legacyUnversionedCount }}</strong> 份未登记版本的旧 mapping（不匹配事件，请按明确版本重新上传）。</span>
      <RouterLink class="button" :to="{ name: 'app-symbols-legacy', params: { appId } }">管理旧记录</RouterLink>
    </div>

    <section class="panel symbol-workspace" aria-label="符号版本总览">
      <form class="symbol-filter-form" @submit.prevent="applyFilter">
        <div class="symbol-filter-fields">
          <div class="field">
            <label for="symbol-version-filter-version">应用版本</label>
            <input id="symbol-version-filter-version" v-model="filterVersion" maxlength="128" placeholder="输入精确应用版本，如 1.1">
          </div>
          <div class="field">
            <label for="symbol-version-filter-type">符号类型</label>
            <AppSelect id="symbol-version-filter-type" v-model="filterType" :options="symbolTypeOptions" aria-label="符号类型筛选" />
          </div>
          <div class="field">
            <label for="symbol-version-filter-abi">CPU 架构</label>
            <AppSelect id="symbol-version-filter-abi" v-model="filterAbi" :options="abiOptions" :disabled="filterType === 'MAPPING'" aria-label="ABI 筛选" />
          </div>
          <div class="symbol-filter-actions">
            <AppButton size="lg" type="button" :disabled="loading" @click="resetFilters">重置</AppButton>
            <AppButton size="lg" variant="primary" type="submit" :disabled="loading">{{ loading ? '查询中…' : '查询' }}</AppButton>
          </div>
        </div>
      </form>

      <div class="symbol-list-panel">
        <div class="symbol-list-heading">
          <div class="symbol-list-title">
            <h2>应用版本列表</h2>
            <span class="symbol-count">已加载 {{ versions.length }} 个版本</span>
          </div>
          <span class="symbol-capability-hint">按最近更新时间排序；筛选类型或架构时仍显示命中版本的完整覆盖情况。</span>
        </div>

        <div v-if="loading" class="loading-state"><p>正在加载符号版本…</p></div>
        <div v-else-if="versions.length === 0" class="empty-state symbol-empty">
          <svg width="40" height="40" viewBox="0 0 40 40" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
            <path d="M11 5h13l7 7v23H11zM24 5v8h7M16 20h10m-10 6h7" />
          </svg>
          <h3>暂无符合条件的版本符号表</h3>
          <p>当前筛选下没有已登记版本的符号文件。</p>
          <p class="symbol-empty-help">{{ canEdit ? '调整筛选条件，或点击右上角上传符号表。' : '请调整筛选条件，或联系应用管理员上传。' }}</p>
        </div>
        <div v-else class="table-wrap">
          <table class="data-table symbol-versions-table">
            <thead>
              <tr>
                <th class="col-version">应用版本</th>
                <th class="col-mapping">mapping 覆盖</th>
                <th class="col-so">SO 覆盖</th>
                <th class="col-updated">最近更新</th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in versions" :key="item.appVersion">
                <td>
                  <button class="link-button symbol-version-link" type="button" @click="openVersion(item.appVersion)">
                    {{ item.appVersion }}
                  </button>
                </td>
                <td>
                  <span class="symbol-badge" :class="item.mappingCount > 0 ? 'symbol-badge-default' : 'symbol-badge-muted'">
                    {{ mappingSummaryText(item) }}
                  </span>
                </td>
                <td>
                  <div v-if="item.nativeSoCount > 0" class="symbol-so-coverage">
                    <strong class="symbol-so-count">{{ item.nativeSoCount }} 份</strong>
                    <span v-for="abi in item.nativeAbis" :key="abi" class="symbol-badge">{{ abi }}</span>
                  </div>
                  <span v-else class="symbol-badge symbol-badge-muted">未上传</span>
                </td>
                <td>
                  <span class="symbol-date">{{ formatSymbolTime(item.latestUpdatedAt, 'date') }}</span>
                  <small class="symbol-secondary">{{ formatSymbolTime(item.latestUpdatedAt, 'time') }}</small>
                </td>
                <td>
                  <button class="link-button" type="button" @click="openVersion(item.appVersion)">管理明细</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-if="!loading" class="symbol-list-footer">
          <span>{{ nextCursor ? '还有更多版本，可继续加载' : `已显示全部 ${versions.length} 个版本` }}</span>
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
      :initial-app-version="filterVersion.trim()"
      @close="uploadOpen = false"
      @uploaded="handleUploaded"
    />
  </AppLayout>
</template>

<style scoped>
.symbol-page-heading { margin-bottom: var(--space-20); }
.symbol-header-actions { display: flex; align-items: center; gap: var(--space-10); }
.symbol-upload-trigger { display: inline-flex; gap: var(--space-8); align-items: center; }
.symbol-readonly { font-size: var(--font-size-12); color: var(--muted); }
.symbol-success-banner { display: flex; justify-content: space-between; align-items: center; gap: var(--space-16); margin-bottom: var(--space-16); }
.symbol-legacy-banner { display: flex; justify-content: space-between; align-items: center; gap: var(--space-16); margin-bottom: var(--space-16); padding: var(--space-12) var(--space-18); border: 1px solid var(--symbol-warning-border); background: var(--symbol-warning-bg); color: var(--symbol-warning); border-radius: var(--radius-lg); font-size: var(--font-size-13); }
.symbol-workspace { overflow: hidden; margin-bottom: var(--space-20); }
.symbol-filter-form { display: block; padding: var(--space-18) var(--space-24); border-bottom: 1px solid var(--line); background: var(--alternate-row); }
.symbol-filter-fields { display: grid; grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr) minmax(0, 1fr) auto; gap: var(--space-16); align-items: end; }
.symbol-filter-form .field { gap: var(--space-6); min-width: 0; }
.symbol-filter-form input, .symbol-filter-form select { min-width: 0; width: 100%; }
.symbol-filter-actions { display: flex; align-items: center; gap: var(--space-8); }
.symbol-filter-actions .button { min-width: 68px; }
.symbol-list-heading { display: flex; justify-content: space-between; align-items: center; gap: var(--space-16); padding: var(--space-20) var(--space-24) var(--space-14); }
.symbol-list-title { display: flex; gap: var(--space-12); align-items: center; }
.symbol-list-title h2 { margin: 0; font-size: var(--font-size-16); }
.symbol-count { color: var(--muted); font-size: var(--font-size-12); }
.symbol-capability-hint { color: var(--muted); font-size: var(--font-size-12); }
.symbol-versions-table { width: 100%; table-layout: fixed; }
.symbol-versions-table th, .symbol-versions-table td { white-space: normal; overflow-wrap: anywhere; padding: var(--space-14) var(--space-20); vertical-align: middle; }
.symbol-versions-table th { background: var(--symbol-bg); font-size: var(--font-size-11); font-weight: 600; }
.col-version { width: 22%; }
.col-mapping { width: 20%; }
.col-so { width: 32%; }
.col-updated { width: 14%; }
.col-actions { width: 12%; }
.symbol-version-link { font-size: var(--font-size-14); font-weight: 700; text-align: left; }
.symbol-so-coverage { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-6); }
.symbol-so-count { font-size: var(--font-size-13); margin-right: var(--space-4); }
.symbol-badge { display: inline-block; padding: var(--space-2) var(--space-8); border-radius: var(--radius-4); background: var(--symbol-tag-bg); color: var(--symbol-tag); font-size: var(--font-size-11); line-height: var(--leading-1-6); }
.symbol-badge-default { color: var(--symbol-link); background: var(--symbol-info); }
.symbol-badge-muted { color: var(--muted); background: var(--symbol-muted); }
.symbol-date { white-space: nowrap; font-size: var(--font-size-12); display: block; }
.symbol-secondary { color: var(--muted); font-size: var(--font-size-11); display: block; margin-top: var(--space-2); }
.symbol-list-footer { padding: var(--space-16) var(--space-24); display: flex; justify-content: space-between; align-items: center; gap: var(--space-12); border-top: 1px solid var(--line); color: var(--muted); font-size: var(--font-size-12); }
.symbol-empty { padding: var(--space-48) var(--space-24); }
.symbol-empty svg { margin: 0 auto var(--space-14); color: var(--symbol-placeholder); }
.symbol-empty h3 { color: var(--muted-strong); font-size: var(--font-size-14); margin: 0 0 var(--space-8); }
.symbol-empty-help { font-size: var(--font-size-12); margin-top: var(--space-6); }
</style>
