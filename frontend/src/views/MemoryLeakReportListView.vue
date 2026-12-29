<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import AppButton from '../components/common/AppButton.vue'
import CopyableValue from '../components/CopyableValue.vue'
import { memoryReason } from '../utils/memoryLeakReport'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { memoryLeakApi } from '../api/memoryLeakApi'
import AppLayout from '../components/AppLayout.vue'
import MemoryLeakFilterBar from '../components/MemoryLeakFilterBar.vue'
import StatusMessage from '../components/StatusMessage.vue'
import { createJankQueryRegion } from '../composables/useJankQuery'
import type { MemoryLeakFilterForm, MemoryLeakReportsResponse } from '../types/memoryLeak'
import { formatDateTime, formatNumber } from '../utils/format'
import { memoryLeakFiltersToQuery, parseMemoryLeakFilters, toMemoryLeakApiFilters } from '../utils/memoryLeakQuery'

/** 当前路由与筛选来源。 */
const route = useRoute()
/** 页面导航器。 */
const router = useRouter()
/** 当前应用标识。 */
const appId = computed(() => String(route.params.appId))
/** 筛选与页码从 URL 恢复。 */
const filters = ref<MemoryLeakFilterForm>(parseMemoryLeakFilters(route.query))
/** 独立请求区域用于取消旧请求并展示错误。 */
const reports = createJankQueryRegion<MemoryLeakReportsResponse>()
/** 当前筛选下的总页数。 */
const pageCount = computed(() => Math.max(1, Math.ceil((reports.data.value?.total ?? 0) / filters.value.pageSize)))

/** 加载当前应用报告页，不记录报告内容或筛选值。 */
async function load(): Promise<void> {
  await reports.run(async (signal) => {
    try {
      /** 后端返回的报告标量页。 */
      const result = await memoryLeakApi.allReports(appId.value, toMemoryLeakApiFilters(filters.value), signal)
      console.debug('[MemoryLeakReportList] 报告查询完成', { page: result.page, total: result.total })
      return result
    } catch (error) {
      if (!(error instanceof DOMException && error.name === 'AbortError')) console.warn('[MemoryLeakReportList] 报告查询失败', error)
      throw error
    }
  })
}

/** 提交公共筛选并从第一页开始。 */
function applyFilters(next: MemoryLeakFilterForm): void {
  void router.push({ name: 'memory-leak-reports', params: { appId: appId.value },
    query: memoryLeakFiltersToQuery({ ...next, page: 1 }) })
}

/** 改变页码时保留全部公共筛选。 */
function changePage(page: number): void {
  if (page < 1) return
  /** 超过末页时，上一页直接回到实际末页。 */
  const targetPage = Math.min(page, pageCount.value)
  void router.push({ name: 'memory-leak-reports', params: { appId: appId.value },
    query: memoryLeakFiltersToQuery({ ...filters.value, page: targetPage }) })
}

/** 进入报告详情时保存列表筛选、分页和来源。 */
function reportTarget(eventId: string) {
  return { name: 'memory-leak-report-detail', params: { appId: appId.value, eventId },
    query: { ...memoryLeakFiltersToQuery(filters.value), fromReportList: '1' } }
}

/** 支持点击报告行或使用键盘打开详情。 */
function openReport(eventId: string): void {
  void router.push(reportTarget(eventId))
}

watch(() => route.fullPath, () => {
  filters.value = parseMemoryLeakFilters(route.query)
  // 缺少时间边界时固定默认范围，使刷新与返回恢复相同结果。
  if (!route.query.from || !route.query.to) {
    void router.replace({ name: 'memory-leak-reports', params: { appId: appId.value },
      query: memoryLeakFiltersToQuery(filters.value) })
    return
  }
  reports.reset()
  void load()
}, { immediate: true })
onBeforeUnmount(reports.cancel)
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header">
      <div><h1>全部报告</h1><p class="subtitle">按发生时间查看内存报告，包含没有引用链的记录。</p></div>
      <AppBadge v-if="reports.data.value">数据源 · {{ reports.data.value.dataSource }}</AppBadge>
    </header>

    <MemoryLeakFilterBar :model-value="filters" :loading="reports.loading.value"
      description="展示 SDK 上报的内存报告，按本地时间筛选" @submit="applyFilters" />

    <section class="panel report-list-region" aria-label="内存报告">
      <div class="panel-header"><div><h2>内存报告</h2><p>按本地发生时间倒序排列，包含无引用链的报告。</p></div>
        <AppBadge v-if="reports.data.value">{{ formatNumber(reports.data.value.total) }} 份报告</AppBadge>
      </div>
      <StatusMessage v-if="reports.error.value" kind="error" :message="reports.error.value" @retry="load" />
      <StatusMessage v-else-if="reports.loading.value" kind="loading" message="正在加载内存报告…" />
      <template v-else>
        <div v-if="reports.data.value?.items.length" class="table-wrap">
          <table class="data-table analysis-table report-table">
            <thead><tr><th>发生时间</th><th>版本</th><th>设备信息</th><th>页面 / 进程名</th><th>触发原因</th><th>操作</th></tr></thead>
            <tbody><tr v-for="report in reports.data.value.items" :key="report.eventId" class="report-row" tabindex="0"
              @click="openReport(report.eventId)" @keydown.enter.self="openReport(report.eventId)" @keydown.space.self.prevent="openReport(report.eventId)">
              <td><RouterLink :to="reportTarget(report.eventId)" @click.stop>{{ formatDateTime(report.occurredAt) }}</RouterLink></td>
              <td>{{ report.appVersion || '—' }}</td>
              <td><strong>{{ report.deviceModel || '—' }}</strong>
                <small>{{ report.manufacturer || '—' }} · SDK {{ report.sdkInt ?? '—' }}</small>
                <CopyableValue v-if="report.anonymousDeviceId" label="设备 ID" :value="report.anonymousDeviceId" />
                <small v-else>设备 ID 缺失</small>
              </td>
              <td><span v-if="report.scene" :title="report.scene">{{ report.scene.split('.').pop() }}</span><span v-else>—</span><small>{{ report.processName || '—' }}</small></td>
              <td>{{ memoryReason(report.dumpReason) }}<small v-if="report.dumpReason && report.dumpReason !== memoryReason(report.dumpReason)">{{ report.dumpReason }}</small></td>
              <td><RouterLink class="link-button" :to="reportTarget(report.eventId)" @click.stop>查看详情</RouterLink></td>
            </tr></tbody>
          </table>
        </div>
        <StatusMessage v-else kind="empty" message="当前筛选范围没有报告或当前页为空" />
        <div v-if="reports.data.value?.total" class="pagination-bar"><span>第 {{ filters.page }} / {{ pageCount }} 页，共 {{ formatNumber(reports.data.value.total) }} 份报告</span>
          <div class="pagination-actions"><AppButton type="button" :disabled="filters.page <= 1" @click="changePage(filters.page - 1)">上一页</AppButton>
            <AppButton type="button" :disabled="filters.page >= pageCount" @click="changePage(filters.page + 1)">下一页</AppButton></div>
        </div>
      </template>
    </section>
  </AppLayout>
</template>

<style scoped>
.report-list-region { margin-top: var(--space-16); }
.report-row { cursor: pointer; }
.report-table { table-layout:fixed; min-width:0; }
.report-table th:first-child { width:17%; }
.report-table th:nth-child(2) { width:12%; }
.report-table th:nth-child(3) { width:23%; }
.report-table th:nth-child(4) { width:23%; }
.report-table th:last-child { width:94px; }
.report-table td { white-space:normal; overflow-wrap:anywhere; }
.report-table small { display:block; color:var(--muted-strong); margin:var(--space-3) 0; font-size:var(--font-size-12); }
.report-table tr:focus-visible { outline:2px solid var(--primary); outline-offset:-2px; }
</style>
