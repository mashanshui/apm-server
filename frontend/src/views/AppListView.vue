<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import { errorMessage } from '../api/http'
import { useAppStore } from '../stores/apps'
import type { App } from '../types/app'

/** 路由器实例，用于进入应用工作区。 */
const router = useRouter()
/** 应用状态仓库。 */
const apps = useAppStore()
/** 列表关键词搜索草稿。 */
const query = ref('')
/** 标记当前列表是否处于搜索过滤态。 */
const searched = ref(false)
/** 页面级请求错误文案。 */
const localError = ref<string | null>(null)

/** 尚无任何可访问应用时的空态判断。 */
const noApps = computed(() => !apps.loading && !localError.value && apps.apps.length === 0 && !searched.value)
/** 搜索无匹配应用时的空态判断。 */
const noResults = computed(() => !apps.loading && !localError.value && apps.apps.length === 0 && searched.value)

onMounted(() => {
  void loadApps()
})

/** 按当前关键词拉取可访问应用列表。 */
async function loadApps() {
  localError.value = null
  try {
    await apps.load(query.value)
    console.info('[AppListView] 应用列表加载完成', { count: apps.apps.length, searched: searched.value })
  } catch (error) {
    localError.value = errorMessage(error)
    console.warn('[AppListView] 应用列表加载失败')
  }
}

/** 提交应用名称或标识筛选。 */
async function search() {
  searched.value = Boolean(query.value.trim())
  await loadApps()
}

/** 将后端角色枚举格式化为展示标签。 */
function roleLabel(role: App['role']) {
  return { OWNER: 'Owner', ADMIN: 'Admin', DEVELOPER: 'Developer', VIEWER: 'Viewer' }[role]
}

/** 进入应用总览，发布回退时可切回原 Crash 工作区。 */
function openApp(appId: string) {
  console.debug('[AppListView] 进入应用分析工作区', { appId })
  // 回退仅改变默认入口，保留已有专项深链。
  const name = import.meta.env.VITE_HEALTH_HOME === 'false' ? 'crash-overview' : 'health-overview'
  void router.push({ name, params: { appId } })
}
</script>

<template>
  <AppLayout>
    <header class="page-header page-header-roomy">
      <div>
        <h1>我的应用</h1>
        <p class="subtitle">管理应用基础信息，进入对应工作区查看移动应用健康状况。</p>
      </div>
      <RouterLink class="button button-primary" :to="{ name: 'app-create' }">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" aria-hidden="true">
          <path d="M12 5v14M5 12h14" />
        </svg>
        创建应用
      </RouterLink>
    </header>

    <section class="panel app-toolbar-panel">
      <form class="app-search" @submit.prevent="search">
        <div class="field search-field">
          <label for="app-search">搜索应用</label>
          <div class="search-input-wrap">
            <span class="search-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                <circle cx="11" cy="11" r="7" />
                <path d="m20 20-3.5-3.5" />
              </svg>
            </span>
            <input id="app-search" v-model="query" type="search" placeholder="按应用名称或标识搜索">
          </div>
        </div>
        <button class="button" type="submit" :disabled="apps.loading">搜索</button>
        <button v-if="searched" class="button button-quiet" type="button" @click="query = ''; searched = false; void loadApps()">清除</button>
      </form>
      <span class="toolbar-count">{{ apps.apps.length }} 个应用</span>
    </section>

    <div v-if="localError" class="panel error-state page-state">
      <div class="status-inner">
        <span class="status-glyph" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <circle cx="12" cy="12" r="9" />
            <path d="M12 8v5M12 16.5h.01" />
          </svg>
        </span>
        <p>{{ localError }}</p>
        <button class="button" type="button" @click="loadApps">重试</button>
      </div>
    </div>

    <section v-else-if="apps.loading" class="panel loading-state page-state">
      <div class="status-inner">
        <span class="status-spinner" aria-hidden="true" />
        <p>正在加载应用…</p>
      </div>
    </section>

    <section v-else-if="noApps" class="panel empty-app-state">
      <div class="empty-app-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <rect x="3" y="3" width="7" height="7" rx="1.5" />
          <rect x="14" y="3" width="7" height="7" rx="1.5" />
          <rect x="3" y="14" width="7" height="7" rx="1.5" />
          <path d="M17.5 14v7M14 17.5h7" />
        </svg>
      </div>
      <h2>创建你的第一个应用</h2>
      <p>应用是 Crash 数据、成员权限和分析工作区的边界。</p>
      <RouterLink class="button button-primary" :to="{ name: 'app-create' }">开始创建应用</RouterLink>
    </section>

    <section v-else-if="noResults" class="panel empty-app-state compact-empty">
      <div class="empty-app-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <circle cx="11" cy="11" r="7" />
          <path d="m20 20-3.5-3.5" />
        </svg>
      </div>
      <h2>没有匹配的应用</h2>
      <p>换一个名称或应用标识试试。</p>
    </section>

    <section v-else class="panel app-table-panel">
      <table class="data-table app-table">
        <thead>
          <tr><th>应用</th><th>包名</th><th>我的角色</th><th>最近更新</th><th><span class="sr-only">操作</span></th></tr>
        </thead>
        <tbody>
          <tr v-for="app in apps.apps" :key="app.appId">
            <td>
              <button class="app-name-button" type="button" @click="openApp(app.appId)">
                <span class="app-avatar">{{ app.name.slice(0, 1) }}</span>
                <span><strong>{{ app.name }}</strong><small>{{ app.description || '暂无描述' }}</small></span>
              </button>
            </td>
            <td><code class="app-id">{{ app.packageName }}</code></td>
            <td><span class="role-badge" :class="`role-${app.role.toLowerCase()}`">{{ roleLabel(app.role) }}</span></td>
            <td class="muted-cell">{{ new Date(app.updatedAt).toLocaleDateString('zh-CN') }}</td>
            <td class="row-actions">
              <button class="link-button" type="button" @click="openApp(app.appId)">进入分析</button>
              <RouterLink class="link-button" :to="{ name: 'app-settings', params: { appId: app.appId } }">设置</RouterLink>
            </td>
          </tr>
        </tbody>
      </table>
    </section>
  </AppLayout>
</template>
