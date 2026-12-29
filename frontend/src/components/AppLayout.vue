<script setup lang="ts">
import { prepareTarget } from '../api/userAnalysis'
/** 可独立关闭版本分析入口。 */
const versionsEnabled = import.meta.env.VITE_VERSION_ANALYSIS !== 'false'
import { parseAnrFilters, anrFiltersToQuery } from '../utils/anrQuery'
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import type { CrashFilterForm } from '../types/crash'
import { filtersToQuery } from '../utils/query'
import { jankAppSwitchTarget } from '../utils/jankNavigation'
import AppSelect from './AppSelect.vue'

/** 应用壳层入参：进入具体应用工作区时由路由页面提供 appId。 */
const props = defineProps<{ appId?: string; crashFilters?: CrashFilterForm }>()
/** 当前路由实例，用于导航高亮与查询参数透传。 */
const route = useRoute()
/** 路由器实例，用于切换应用和注销跳转。 */
const router = useRouter()
/** 应用列表与当前应用状态仓库。 */
const apps = useAppStore()
/** 登录会话状态仓库。 */
const session = useSessionStore()

/** 当前路由对应的应用元数据。 */
const currentApp = computed(() => apps.apps.find((app) => app.appId === props.appId))
/** 顶栏应用切换下拉选项列表。 */
const appSwitchOptions = computed(() => {
  const list = apps.apps.map((app) => ({ value: app.appId, label: app.name }))
  if (props.appId && !currentApp.value) {
    return [{ value: props.appId, label: props.appId }, ...list]
  }
  return list
})
/** Crash 模块及其深层页面激活态。 */
const crashActive = computed(() => String(route.name ?? '').startsWith('crash-'))
/** 同一应用内仅传递已提交的筛选。 */
const crashQuery = computed(() => props.crashFilters && filtersToQuery(props.crashFilters))
/** 独立控制崩溃子菜单。 */
const crashExpanded = ref(false)
/** 详情页也保持 ANR 导航高亮。 */
const anrExpanded = ref(false)
/** 仅传递已提交的维度与时间，不带详情身份或分页。 */
const anrQuery = computed(() => anrActive.value && route.query.from && route.query.to
  ? anrFiltersToQuery(parseAnrFilters(route.query)) : undefined)
/** 当前 ANR 页面。 */
const anrActive = computed(() => String(route.name ?? '').startsWith('anr-'))
/** 卡顿指标分析页面激活态。 */
const jankSectionActive = computed(() => ['jank-metrics','jank-fps','jank-suspension','jank-overview'].includes(String(route.name)))
/** 运行峰值页面激活态。 */
const memoryMetricsActive = computed(() => route.name === 'memory-metrics')
/** 报告详情是否从指定问题进入。 */
const reportFromIssue = computed(() => {
  /** 来源签名可能被路由解析为数组。 */
  const signature = route.query.issueSignature
  return Boolean(Array.isArray(signature) ? signature[0] : signature)
})
/** 泄漏问题与其报告详情的激活态。 */
const memoryLeaksActive = computed(() => ['memory-leaks', 'memory-leak-issue-detail'].includes(String(route.name))
  || (route.name === 'memory-leak-report-detail' && reportFromIssue.value))
/** 应用报告列表与其报告详情的激活态。 */
const memoryReportsActive = computed(() => route.name === 'memory-leak-reports'
  || (route.name === 'memory-leak-report-detail' && !reportFromIssue.value))
/** 卡顿问题及其深层页面激活态。 */
const jankIssuesActive = computed(() => ['jank-issues', 'jank-issue-events', 'jank-event-detail'].includes(String(route.name ?? '')))
/** 应用设置页面激活态。 */
const settingsActive = computed(() => route.name === 'app-settings')
/** SDK 远程配置页面激活态。 */
const sdkConfigActive = computed(() => route.name === 'app-sdk-config')
/** 符号表管理页面（总览、单版本详情与旧记录页）激活态。 */
const symbolsActive = computed(() => ['app-symbols', 'app-symbol-version', 'app-symbols-legacy'].includes(String(route.name ?? '')))

/** 卡顿分析分组的展开状态，允许在当前页面手动收起。 */
const jankExpanded = ref(false)
/** 内存分析分组的展开状态，两个分组可以独立展开。 */
const memoryExpanded = ref(false)

/** 进入子页面或详情时展开所属分组，不干扰另一分组的手动状态。 */
function expandActiveGroup() {
  if (anrActive.value) anrExpanded.value = true
  if (crashActive.value) crashExpanded.value = true
  if (jankSectionActive.value || jankIssuesActive.value) jankExpanded.value = true
  if (route.name === 'memory-overview' || memoryMetricsActive.value || memoryLeaksActive.value || memoryReportsActive.value) memoryExpanded.value = true
}

/** 旧事件链接和问题详情共用导航位置，切换上报时保留手动折叠状态。 */
const navigationRoute = computed(() => route.name === 'anr-event-detail' ? 'anr-issue-events' : route.name)

watch([navigationRoute, () => route.query.issueSignature, () => props.appId], expandActiveGroup, { immediate: true })

/** 切换分析分组的展开状态，保留当前页面及查询上下文。 */
function toggleAnalysisGroup(group: 'anr' | 'crash' | 'jank' | 'memory') {
  /** 当前操作的分组状态。 */
  const expanded = { anr: anrExpanded, crash: crashExpanded, jank: jankExpanded, memory: memoryExpanded }[group]
  expanded.value = !expanded.value
  console.debug('[AppLayout] 分析导航分组切换', { group, expanded: expanded.value })
}

onMounted(() => {
  if (session.isAuthenticated && apps.apps.length === 0) {
    console.debug('[AppLayout] 初始化加载可访问应用列表')
    void apps.load()
  }
})

/** 切换应用时清除符号预填身份，卡顿保留可兼容查询上下文。 */
function switchApp(value: string | number) {
  /** 下拉框选中的目标应用 ID。 */
  const nextAppId = String(value)
  if (!nextAppId || nextAppId === props.appId) return
  prepareTarget()
  apps.clearCurrent()
  /** 卡顿页面切换应用时的兼容跳转目标。 */
  const jankTarget = jankAppSwitchTarget(route.name, nextAppId, route.query)
  /** 最终路由跳转目标。 */
  const target = String(route.name).startsWith('memory-')
    ? { name: memoryLeaksActive.value ? 'memory-leaks' : memoryReportsActive.value ? 'memory-leak-reports'
        : memoryMetricsActive.value ? 'memory-metrics' : 'memory-overview', params: { appId: nextAppId } }
    : anrActive.value
    ? { name: 'anr-list', params: { appId: nextAppId } }
    : route.name === 'versions'
    ? { name: 'versions', params: { appId: nextAppId } }
    : route.name === 'health-overview'
    ? { name: 'health-overview', params: { appId: nextAppId } }
    : route.name === 'user-analysis'
    ? { name: 'user-analysis', params: { appId: nextAppId } }
    : route.name === 'app-members'
    ? { name: 'app-members', params: { appId: nextAppId } }
    : route.name === 'app-sdk-config'
    ? { name: 'app-sdk-config', params: { appId: nextAppId } }
    : symbolsActive.value
    ? { name: 'app-symbols', params: { appId: nextAppId } }
    : (jankTarget ?? { name: 'crash-overview', params: { appId: nextAppId } })
  console.info('[AppLayout] 切换当前应用上下文', { from: props.appId, to: nextAppId, target })
  void router.push(target)
}

/** 注销当前 Session 并清理应用上下文。 */
async function logout() {
  try {
    prepareTarget()
    await session.logout()
    console.info('[AppLayout] 用户已注销并准备跳转登录页')
  } finally {
    apps.clear()
    await router.push({ name: 'login' })
  }
}
</script>

<template>
  <div class="app-shell">
    <a class="skip-link" href="#main-content">跳到主内容</a>
    <aside class="app-sidebar">
      <RouterLink class="brand" :to="{ name: 'apps' }">
        <div class="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M3 13h4l2.5-6 4 11 2.5-5H21" />
          </svg>
        </div>
        <div class="brand-copy">
          <strong>Android APM</strong>
          <span>可观测性控制台</span>
        </div>
      </RouterLink>

      <nav aria-label="主导航" class="sidebar-nav">
        <p class="nav-group-label">工作区</p>
        <RouterLink class="nav-link" :to="{ name: 'apps' }">
          <span class="nav-icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <rect x="3" y="3" width="7" height="7" rx="1.5" />
              <rect x="14" y="3" width="7" height="7" rx="1.5" />
              <rect x="3" y="14" width="7" height="7" rx="1.5" />
              <rect x="14" y="14" width="7" height="7" rx="1.5" />
            </svg>
          </span>
          <span>我的应用</span>
        </RouterLink>
        <RouterLink class="nav-link" :to="{ name: 'app-create' }">
          <span class="nav-icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <rect x="3" y="3" width="18" height="18" rx="3" />
              <path d="M12 8v8M8 12h8" />
            </svg>
          </span>
          <span>创建应用</span>
        </RouterLink>
        <RouterLink v-if="session.user?.platformAdmin" class="nav-link" :class="{ 'router-link-active': route.name === 'platform-users' }"
          :to="{ name: 'platform-users' }">
          <span class="nav-icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="12" cy="7" r="4"/><path d="M4 21v-2a8 6 0 0 1 16 0v2"/></svg>
          </span>
          <span>用户管理</span>
        </RouterLink>

        <template v-if="props.appId">
          <p class="nav-group-label nav-group-spaced">应用分析</p>
          <RouterLink class="nav-link" :to="{ name: 'health-overview', params: { appId: props.appId } }">
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
                <path d="M3 3h7v8H3zM14 3h7v5h-7zM3 15h7v6H3zM14 12h7v9h-7z"/>
              </svg>
            </span>应用总览
          </RouterLink>
          <RouterLink v-if="versionsEnabled" class="nav-link" :to="{ name: 'versions', params: { appId: props.appId } }">
            <span class="nav-icon" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M3 4v16h18M7 16V9m5 7V4m5 12v-5"/></svg></span>版本分析
          </RouterLink>
          <button type="button" class="nav-link nav-group-toggle" :class="{ 'nav-group-active': crashActive }"
            :aria-expanded="crashExpanded" aria-controls="crash-navigation" @click="toggleAnalysisGroup('crash')">
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M13 2 4 14h7l-1 8 9-12h-7l1-8Z" />
              </svg>
            </span>
            <span>崩溃</span>
            <span class="nav-group-chevron" :class="{ 'is-expanded': crashExpanded }" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
                <path d="m9 6 6 6-6 6" />
              </svg>
            </span>
          </button>
          <div id="crash-navigation" v-show="crashExpanded" class="nav-submenu">
            <RouterLink class="nav-link" :class="{ 'router-link-active': route.name === 'crash-overview' }"
              :to="{ name: 'crash-overview', params: { appId: props.appId }, query: crashQuery }">概述</RouterLink>
            <RouterLink class="nav-link" :class="{ 'router-link-active': crashActive && route.name !== 'crash-overview' }"
              :to="{ name: 'crash-issues', params: { appId: props.appId }, query: crashQuery }">问题列表</RouterLink>
          </div>
          <button type="button" class="nav-link nav-group-toggle" :class="{ 'nav-group-active': anrActive }"
            :aria-expanded="anrExpanded" aria-controls="anr-navigation" @click="toggleAnalysisGroup('anr')">
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" />
              </svg>
            </span>
            <span>ANR</span>
            <span class="nav-group-chevron" :class="{ 'is-expanded': anrExpanded }" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
                <path d="m9 6 6 6-6 6" />
              </svg>
            </span>
          </button>
          <div id="anr-navigation" v-show="anrExpanded" class="nav-submenu">
            <RouterLink class="nav-link" :class="{ 'router-link-active': route.name === 'anr-list' }"
              :to="{ name: 'anr-list', params: { appId: props.appId }, query: anrQuery }">概述</RouterLink>
            <RouterLink class="nav-link" :class="{ 'router-link-active': anrActive && route.name !== 'anr-list' }"
              :to="{ name: 'anr-issues', params: { appId: props.appId }, query: anrQuery }">问题列表</RouterLink>
          </div>
          <button
            type="button"
            class="nav-link nav-group-toggle"
            :class="{ 'nav-group-active': jankSectionActive || jankIssuesActive }"
            :aria-expanded="jankExpanded"
            aria-controls="jank-navigation"
            @click="toggleAnalysisGroup('jank')"
          >
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M3 12h3l2.5-6 4 12 2.5-6H21" />
              </svg>
            </span>
            <span>卡顿</span>
            <span class="nav-group-chevron" :class="{ 'is-expanded': jankExpanded }" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                <path d="m9 6 6 6-6 6" />
              </svg>
            </span>
          </button>
          <div id="jank-navigation" v-show="jankExpanded" class="nav-submenu">
            <RouterLink v-for="[name,label] in [['jank-overview','概述'],['jank-issues','问题列表'],['jank-fps','FPS 分析'],['jank-suspension','挂起率分析']]"
              :key="name" class="nav-link" :class="{ 'router-link-active': name === 'jank-issues' ? jankIssuesActive : route.name === name }"
              :to="{name, params:{appId:props.appId}}">{{ label }}</RouterLink>
          </div>
          <button
            type="button"
            class="nav-link nav-group-toggle"
            :class="{ 'nav-group-active': route.name === 'memory-overview' || memoryMetricsActive || memoryLeaksActive || memoryReportsActive }"
            :aria-expanded="memoryExpanded"
            aria-controls="memory-navigation"
            @click="toggleAnalysisGroup('memory')"
          >
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <rect x="6" y="6" width="12" height="12" rx="2" />
                <path d="M9 2v4M15 2v4M9 18v4M15 18v4M2 9h4M2 15h4M18 9h4M18 15h4" />
              </svg>
            </span>
            <span>内存</span>
            <span class="nav-group-chevron" :class="{ 'is-expanded': memoryExpanded }" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                <path d="m9 6 6 6-6 6" />
              </svg>
            </span>
          </button>
          <div id="memory-navigation" v-show="memoryExpanded" class="nav-submenu">
            <RouterLink class="nav-link" :class="{ 'router-link-active': route.name === 'memory-overview' }"
              :to="{ name: 'memory-overview', params: { appId: props.appId } }">概述</RouterLink>
            <RouterLink
              class="nav-link"
              :class="{ 'router-link-active': memoryMetricsActive }"
              :to="{ name: 'memory-metrics', params: { appId: props.appId } }"
            >运行峰值</RouterLink>
            <RouterLink
              class="nav-link"
              :class="{ 'router-link-active': memoryLeaksActive }"
              :to="{ name: 'memory-leaks', params: { appId: props.appId } }"
            >泄漏问题</RouterLink>
            <RouterLink
              class="nav-link"
              :class="{ 'router-link-active': memoryReportsActive }"
              :to="{ name: 'memory-leak-reports', params: { appId: props.appId } }"
            >全部报告</RouterLink>
          </div>
          <RouterLink class="nav-link" :to="{ name: 'user-analysis', params: { appId: props.appId } }">
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round">
                <circle cx="9" cy="7" r="4"/><path d="M2 21v-2a7 7 0 0 1 11-6M16 10v10m4-6v6"/>
              </svg>
            </span>
            <span>用户分析</span>
          </RouterLink>
          <RouterLink
            class="nav-link"
            :class="{ 'router-link-active': settingsActive }"
            :to="{ name: 'app-settings', params: { appId: props.appId } }"
          >
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <circle cx="12" cy="12" r="3" />
                <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.08a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.08a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1Z" />
              </svg>
            </span>
            <span>应用设置</span>
          </RouterLink>
          <RouterLink class="nav-link" :class="{ 'router-link-active': route.name === 'app-members' }"
            :to="{ name: 'app-members', params: { appId: props.appId } }">
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="9" cy="8" r="4"/><path d="M2 21v-2a7 5 0 0 1 14 0v2M16 4a4 4 0 0 1 0 8m2 3q4 1 4 6"/></svg>
            </span>
            <span>成员管理</span>
          </RouterLink>
          <RouterLink
            class="nav-link"
            :class="{ 'router-link-active': sdkConfigActive }"
            :to="{ name: 'app-sdk-config', params: { appId: props.appId } }"
          >
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <line x1="4" y1="21" x2="4" y2="14" />
                <line x1="4" y1="10" x2="4" y2="3" />
                <line x1="12" y1="21" x2="12" y2="12" />
                <line x1="12" y1="8" x2="12" y2="3" />
                <line x1="20" y1="21" x2="20" y2="16" />
                <line x1="20" y1="12" x2="20" y2="3" />
                <line x1="1" y1="14" x2="7" y2="14" />
                <line x1="9" y1="8" x2="15" y2="8" />
                <line x1="17" y1="16" x2="23" y2="16" />
              </svg>
            </span>
            <span>SDK 配置</span>
          </RouterLink>
          <RouterLink
            class="nav-link"
            :class="{ 'router-link-active': symbolsActive }"
            :to="{ name: 'app-symbols', params: { appId: props.appId } }"
          >
            <span class="nav-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8Z" />
                <path d="M14 2v6h6M12 18v-6M9 15l3-3 3 3" />
              </svg>
            </span>
            <span>符号表管理</span>
          </RouterLink>
        </template>
      </nav>

      <div class="sidebar-footer">
        <span class="sidebar-meta">Android APM · 桌面控制台</span>
      </div>
    </aside>

    <main class="app-main">
      <header class="app-topbar">
        <div class="topbar-context">
          <span class="topbar-kicker">控制台</span>
          <span class="topbar-separator">/</span>
          <span class="topbar-app-name">{{ props.appId ? (currentApp?.name || props.appId) : '应用工作区' }}</span>
        </div>
        <div class="topbar-actions">
          <div v-if="props.appId" class="app-switcher">
            <AppSelect
              :model-value="props.appId"
              :options="appSwitchOptions"
              aria-label="切换应用"
              size="sm"
              @change="switchApp"
            />
          </div>
          <details class="user-menu">
            <summary>
              <span class="user-avatar">{{ (session.user?.displayName || 'U').slice(0, 1).toUpperCase() }}</span>
              <span class="user-name">{{ session.user?.displayName || '当前用户' }}</span>
              <span class="chevron" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                  <path d="m6 9 6 6 6-6" />
                </svg>
              </span>
            </summary>
            <div class="user-menu-panel">
              <p>{{ session.user?.email }}</p>
              <button class="menu-button" type="button" @click="logout">退出登录</button>
            </div>
          </details>
        </div>
      </header>

      <div id="main-content" class="page-container" tabindex="-1">
        <slot />
      </div>
    </main>
  </div>
</template>
