import { clearMemorySources } from '../utils/memorySource'
import { createRouter, createWebHistory } from 'vue-router'
import { useSessionStore } from '../stores/session'
import { pinia } from '../stores/pinia'
import { safeRedirect } from '../utils/navigation'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('../views/LoginView.vue'),
    },
    {
      path: '/apps',
      name: 'apps',
      meta: { requiresAuth: true },
      component: () => import('../views/AppListView.vue'),
    },
    {
      path: '/users',
      name: 'platform-users',
      meta: { requiresAuth: true },
      component: () => import('../views/UsersView.vue'),
    },
    {
      path: '/apps/:appId/members',
      name: 'app-members',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/AppMembersView.vue'),
    },
    {
      path: '/apps/new',
      name: 'app-create',
      meta: { requiresAuth: true },
      component: () => import('../views/AppCreateView.vue'),
    },
    {
      path: '/apps/:appId/overview',
      name: 'health-overview',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/HealthOverviewView.vue'),
    },
    {
      path: '/apps/:appId/versions',
      name: 'versions',
      meta: { requiresAuth: true, appContext: true },
      beforeEnter: to => import.meta.env.VITE_VERSION_ANALYSIS === 'false'
        ? { name: 'health-overview', params: { appId: to.params.appId } } : true,
      component: () => import('../views/VersionAnalysisView.vue'),
    },
    {
      path: '/apps/:appId/user-analysis',
      name: 'user-analysis',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/UserAnalysisView.vue'),
    },
    {
      path: '/apps/:appId/settings',
      name: 'app-settings',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/AppSettingsView.vue'),
    },
    {
      path: '/apps/:appId/sdk-config',
      name: 'app-sdk-config',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/SdkConfigView.vue'),
    },
    {
      path: '/apps/:appId/symbols',
      name: 'app-symbols',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/SymbolVersionsView.vue'),
    },
    {
      path: '/apps/:appId/symbols/version',
      name: 'app-symbol-version',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/SymbolVersionDetailView.vue'),
    },
    {
      path: '/apps/:appId/symbols/legacy',
      name: 'app-symbols-legacy',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/SymbolLegacyView.vue'),
    },
    {
      path: '/apps/:appId/crashes',
      name: 'crash-overview',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/CrashOverviewView.vue'),
    },
    {
      path: '/apps/:appId/crashes/issues',
      name: 'crash-issues',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/CrashIssuesView.vue'),
    },
    {
      path: '/apps/:appId/crashes/issues/:fingerprint',
      name: 'crash-issue-events',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/CrashEventDetailView.vue'),
    },
    {
      path: '/apps/:appId/crashes/events/:eventId',
      name: 'crash-event-detail',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/CrashEventDetailView.vue'),
    },
    {
      path: '/apps/:appId/anrs',
      name: 'anr-list',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/AnrListView.vue'),
    },
    {
      path: '/apps/:appId/anrs/issues',
      name: 'anr-issues',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/AnrListView.vue'),
    },
    {
      path: '/apps/:appId/anrs/issues/:fingerprint',
      name: 'anr-issue-events',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/AnrEventDetailView.vue'),
    },
    {
      path: '/apps/:appId/anrs/events/:eventId',
      name: 'anr-event-detail',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/AnrEventDetailView.vue'),
    },
    {
      path: '/apps/:appId/jank-metrics',
      name: 'jank-metrics',
      meta: { requiresAuth: true, appContext: true },
      redirect: to => ({ name: to.query.metric === 'suspension_rate' ? 'jank-suspension' : 'jank-fps',
        params: to.params, query: to.query }),
    },
    {
      path: '/apps/:appId/janks/overview', name: 'jank-overview',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/JankIssuesView.vue'),
    },
    {
      path: '/apps/:appId/jank-metrics/fps', name: 'jank-fps',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/JankMetricsView.vue'),
    },
    {
      path: '/apps/:appId/jank-metrics/suspension-rate', name: 'jank-suspension',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/JankMetricsView.vue'),
    },
    {
      path: '/apps/:appId/memory/overview',
      name: 'memory-overview',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/MemoryOverviewView.vue'),
    },
    {
      path: '/apps/:appId/memory-metrics',
      name: 'memory-metrics',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/MemoryMetricsView.vue'),
    },
    {
      path: '/apps/:appId/memory-leaks',
      name: 'memory-leaks',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/MemoryLeakReportsView.vue'),
    },
    {
      path: '/apps/:appId/memory-leaks/issues/:signature',
      name: 'memory-leak-issue-detail',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/MemoryLeakIssueDetailView.vue'),
    },
    {
      path: '/apps/:appId/memory-leaks/reports',
      name: 'memory-leak-reports',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/MemoryLeakReportListView.vue'),
    },
    {
      path: '/apps/:appId/memory-leaks/reports/:eventId',
      name: 'memory-leak-report-detail',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/MemoryLeakReportDetailView.vue'),
    },
    {
      path: '/apps/:appId/janks',
      name: 'jank-issues',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/JankIssuesView.vue'),
    },
    {
      path: '/apps/:appId/janks/issues/:fingerprint',
      name: 'jank-issue-events',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/JankEventDetailView.vue'),
    },
    {
      path: '/apps/:appId/janks/events/:eventId',
      name: 'jank-event-detail',
      meta: { requiresAuth: true, appContext: true },
      component: () => import('../views/JankEventDetailView.vue'),
    },
    {
      path: '/:pathMatch(.*)*',
      name: 'not-found',
      meta: { requiresAuth: true },
      component: () => import('../views/NotFoundView.vue'),
    },
  ],
})

router.beforeEach(async (to) => {
  const session = useSessionStore(pinia)
  await session.initialize()
  if (to.name === 'login') {
    return session.isAuthenticated ? safeRedirect(to.query.redirect) : true
  }
  if (to.meta.requiresAuth && !session.isAuthenticated) {
    return {
      name: 'login',
      query: { redirect: safeRedirect(to.fullPath) },
    }
  }
  return true
})

// 仅在导航成功离开当前应用后清理，取消跳转仍可返回原排行。
router.afterEach((to, from, failure) => {
  if (!failure && from.params.appId !== to.params.appId) clearMemorySources()
})

export default router
