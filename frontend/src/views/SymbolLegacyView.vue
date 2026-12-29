<script setup lang="ts">
import AppButton from '../components/common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import CopyableValue from '../components/CopyableValue.vue'
import StatusMessage from '../components/StatusMessage.vue'
import TruncatedId from '../components/TruncatedId.vue'
import { ApiError, errorMessage } from '../api/http'
import { symbolApi } from '../api/symbolApi'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import type { SymbolFileMetadata } from '../types/symbol'
import { formatSymbolBytes, formatSymbolTime, formatSymbolUploadSource } from '../utils/symbolFormat'

const route = useRoute()
const router = useRouter()
const apps = useAppStore()
/** 会话状态监听，认证失效时立即清空旧记录列表。 */
const session = useSessionStore()
const authInvalidated = ref(false)
const appId = computed(() => String(route.params.appId))
const app = computed(() => apps.apps.find(item => item.appId === appId.value))
const canEdit = computed(() => !authInvalidated.value && (app.value?.role === 'OWNER' || app.value?.role === 'ADMIN'))

/** 旧无版本 mapping 列表与分页状态。 */
const items = ref<SymbolFileMetadata[]>([])
const nextCursor = ref<string | null>(null)
const loading = ref(false)
const loadingMore = ref(false)
const mutating = ref(false)
const error = ref<string | null>(null)
const success = ref<string | null>(null)
const filterBuildId = ref('')
const expandedIds = ref<Set<string>>(new Set())

let requestToken = 0
let listController: AbortController | null = null
let deleteController: AbortController | null = null

/** 加载旧无版本 mapping 分页列表（数据库侧 unversioned=true）。 */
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
    items.value = []
    nextCursor.value = null
    expandedIds.value = new Set()
  }
  error.value = null
  try {
    const page = await symbolApi.list(
      requestedAppId,
      {
        unversioned: true,
        buildId: filterBuildId.value.trim() || undefined,
        cursor,
      },
      listController.signal,
    )
    if (token !== requestToken || appId.value !== requestedAppId) return
    items.value = cursor ? [...items.value, ...page.items] : page.items
    nextCursor.value = page.nextCursor
    console.info('[SymbolLegacyView] 旧无版本记录加载完成', { appId: requestedAppId, loadedCount: items.value.length })
  } catch (requestError) {
    if (token === requestToken && !(requestError instanceof DOMException && requestError.name === 'AbortError')) {
      console.warn('[SymbolLegacyView] 旧无版本记录加载失败', { appId: requestedAppId })
      error.value = errorMessage(requestError)
    }
  } finally {
    if (token === requestToken) {
      loading.value = false
      loadingMore.value = false
    }
  }
}

/** 切换单行详情展开。 */
function toggleDetails(symbolId: string) {
  const next = new Set(expandedIds.value)
  if (next.has(symbolId)) next.delete(symbolId)
  else next.add(symbolId)
  expandedIds.value = next
}

/** 条件删除一条旧无版本 mapping 记录，不唤醒后台任务。 */
async function removeLegacy(symbol: SymbolFileMetadata) {
  if (!canEdit.value || mutating.value) return
  if (!window.confirm(`确认删除旧无版本记录 ${symbol.buildId ?? symbol.originalFilename} 的文件修订号 ${symbol.revision}？历史已成功 Crash 结果与审计保留。`)) return
  const requestedAppId = appId.value
  const operation = new AbortController()
  deleteController = operation
  mutating.value = true
  error.value = null
  success.value = null
  try {
    await symbolApi.remove(requestedAppId, symbol.symbolId, symbol.revision, operation.signal)
    if (operation.signal.aborted || appId.value !== requestedAppId) return
    console.info('[SymbolLegacyView] 旧无版本记录删除成功', { symbolId: symbol.symbolId })
    success.value = '旧记录已删除并保留审计；历史已成功结果保持固定。'
    await load()
  } catch (failure) {
    if (operation.signal.aborted || appId.value !== requestedAppId) return
    const message = failure instanceof ApiError && failure.status === 409
      ? '符号表版本已变化，请刷新列表后重新确认。'
      : errorMessage(failure)
    await load()
    error.value = message
  } finally {
    if (deleteController === operation) {
      deleteController = null
      mutating.value = false
    }
  }
}

/** 认证失效时立即中止请求并清空列表。 */
function invalidateForAuth() {
  if (authInvalidated.value) return
  authInvalidated.value = true
  requestToken += 1
  listController?.abort()
  deleteController?.abort()
  items.value = []
  nextCursor.value = null
  loading.value = false
  loadingMore.value = false
  error.value = null
  success.value = null
}

window.addEventListener('apm:auth-expired', invalidateForAuth)
watch(() => session.isAuthenticated, (authenticated, previouslyAuthenticated) => {
  if (!authenticated && previouslyAuthenticated) invalidateForAuth()
  else if (authenticated && !previouslyAuthenticated && authInvalidated.value) {
    authInvalidated.value = false
    void load()
  }
}, { flush: 'sync' })

watch(appId, () => {
  filterBuildId.value = ''
  error.value = null
  success.value = null
  void load()
}, { immediate: true })

onBeforeUnmount(() => {
  window.removeEventListener('apm:auth-expired', invalidateForAuth)
  requestToken += 1
  listController?.abort()
  deleteController?.abort()
})
</script>

<template>
  <AppLayout :app-id="appId">
    <div class="breadcrumb">
      <RouterLink :to="{ name: 'app-settings', params: { appId } }">应用设置</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <RouterLink :to="{ name: 'app-symbols', params: { appId } }">符号表管理</RouterLink>
      <span class="breadcrumb-separator">/</span>
      <span>旧无版本记录</span>
    </div>

    <header class="page-header symbol-page-heading">
      <div>
        <h1>旧无版本 mapping 记录</h1>
        <p class="subtitle">这些历史登记缺少应用版本，不参与事件匹配、后台还原或进度查询；请按明确版本重新上传后再清理。</p>
      </div>
      <AppButton type="button" @click="router.push({ name: 'app-symbols', params: { appId } })">返回版本列表</AppButton>
    </header>

    <StatusMessage v-if="error" kind="error" :message="error" @retry="load" />
    <div v-if="success" class="notice notice-success symbol-banner-space" role="status">{{ success }}</div>

    <section class="panel symbol-workspace" aria-label="旧无版本记录列表">
      <form class="symbol-filter-bar" @submit.prevent="load()">
        <div class="symbol-filter-row">
          <div class="field">
            <label for="legacy-filter-build-id">原构建标识</label>
            <input id="legacy-filter-build-id" v-model="filterBuildId" maxlength="256" placeholder="输入完整 buildId">
          </div>
          <div class="symbol-filter-actions">
            <AppButton type="button" :disabled="loading" @click="filterBuildId = ''; load()">重置</AppButton>
            <AppButton variant="primary" type="submit" :disabled="loading">{{ loading ? '查询中…' : '查询' }}</AppButton>
          </div>
        </div>
      </form>

      <div v-if="loading" class="loading-state"><p>正在加载旧无版本记录…</p></div>
      <div v-else-if="items.length === 0" class="empty-state symbol-empty">
        <h3>当前没有未登记版本的旧记录</h3>
        <p>所有活动符号文件均已归属明确的应用版本。</p>
      </div>
      <div v-else class="table-wrap">
        <table class="data-table symbol-legacy-table">
          <thead>
            <tr>
              <th class="leg-col-status">登记状态</th>
              <th class="leg-col-build">原构建标识</th>
              <th class="leg-col-file">符号文件</th>
              <th class="leg-col-time">更新时间</th>
              <th class="leg-col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <template v-for="item in items" :key="item.symbolId">
              <tr>
                <td>
                  <span class="symbol-badge symbol-badge-warning">未登记版本</span>
                </td>
                <td>
                  <div v-if="item.buildId" class="id-inline-row">
                    <TruncatedId :value="item.buildId" class="symbol-build" />
                    <CopyableValue button-only label="构建标识" :value="item.buildId" />
                  </div>
                  <span v-else class="symbol-secondary">—</span>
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
                    <button v-if="canEdit" class="link-button symbol-delete" type="button" :disabled="mutating" @click="removeLegacy(item)">删除</button>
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
        <span>{{ nextCursor ? '还有更多旧记录，可继续加载' : `已显示全部 ${items.length} 份旧记录` }}</span>
        <AppButton v-if="nextCursor" class="symbol-pagination" type="button" :disabled="loading || loadingMore" @click="load(nextCursor)">
          {{ loadingMore ? '正在加载…' : '加载更多' }}
        </AppButton>
      </div>
    </section>
  </AppLayout>
</template>

<style scoped>
.symbol-page-heading { margin-bottom: var(--space-20); }
.symbol-banner-space { margin-bottom: var(--space-16); }
.symbol-workspace { overflow: hidden; margin-bottom: var(--space-20); }
.symbol-filter-bar { padding: var(--space-16) var(--space-24); border-bottom: 1px solid var(--line); background: var(--alternate-row); }
.symbol-filter-row { display: flex; align-items: flex-end; gap: var(--space-12); }
.symbol-filter-row .field { width: 320px; max-width: 100%; gap: var(--space-6); }
.symbol-filter-actions { display: flex; gap: var(--space-8); }
.symbol-legacy-table { width: 100%; table-layout: fixed; }
.symbol-legacy-table th, .symbol-legacy-table td { white-space: normal; overflow-wrap: anywhere; padding: var(--space-12) var(--space-18); vertical-align: middle; }
.symbol-legacy-table th { background: var(--symbol-bg); font-size: var(--font-size-11); font-weight: 600; }
.leg-col-status { width: 15%; }
.leg-col-build { width: 25%; }
.leg-col-file { width: 32%; }
.leg-col-time { width: 15%; }
.leg-col-actions { width: 13%; }
.symbol-badge { display: inline-block; padding: var(--space-2) var(--space-8); border-radius: var(--radius-4); font-size: var(--font-size-11); line-height: var(--leading-1-6); }
.symbol-badge-warning { color: var(--legacy-warning); background: var(--legacy-warning-bg); }
.symbol-build { font-size: var(--font-size-12); color: var(--muted-strong); }
.symbol-filename { font-weight: 600; font-size: var(--font-size-13); display: block; }
.symbol-meta-line { display: block; color: var(--muted); font-size: var(--font-size-11); margin-top: var(--space-2); }
.symbol-source-badge { display: inline-block; margin-left: var(--space-6); padding: var(--space-1) var(--space-6); border-radius: var(--radius-4); font-size: var(--font-size-11); color: var(--legacy-info); background: var(--legacy-info-bg); }
.symbol-date { white-space: nowrap; font-size: var(--font-size-12); display: block; }
.symbol-secondary { color: var(--muted); font-size: var(--font-size-11); display: block; margin-top: var(--space-2); }
.symbol-inline-actions { display: flex; align-items: center; gap: var(--space-12); }
.symbol-inline-actions .link-button { font-size: var(--font-size-12); white-space: nowrap; }
.symbol-delete { color: var(--legacy-muted); }
.symbol-delete:hover { color: var(--legacy-error); }
.symbol-detail-drawer-row td { background: var(--legacy-surface); padding: var(--space-12) var(--space-20); }
.symbol-expanded-dl { margin: 0; display: grid; grid-template-columns: repeat(auto-fit, minmax(260px, 1fr)); gap: var(--space-12) var(--space-20); }
.symbol-expanded-dl > div { min-width: 0; }
.symbol-expanded-dl dt { font-size: var(--font-size-11); color: var(--muted); margin-bottom: var(--space-4); }
.symbol-expanded-dl dd { margin: 0; min-width: 0; font-size: var(--font-size-11); overflow-wrap: anywhere; }
.symbol-expanded-dl dd.id-inline-row { overflow-wrap: normal; }
.symbol-list-footer { padding: var(--space-14) var(--space-24); display: flex; justify-content: space-between; align-items: center; gap: var(--space-12); border-top: 1px solid var(--line); color: var(--muted); font-size: var(--font-size-12); }
.symbol-empty { padding: var(--space-44) var(--space-24); }
.symbol-empty h3 { color: var(--muted-strong); font-size: var(--font-size-14); margin: 0 0 var(--space-8); }
</style>
