<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import FilterBar from '../components/FilterBar.vue'
import CrashIssuePanel from '../components/CrashIssuePanel.vue'
import type { CrashFilterForm } from '../types/crash'
import { filtersToQuery, parseFilters, parseIssuePaging } from '../utils/query'

/** 当前路由。 */
const route = useRoute()
/** 页面导航。 */
const router = useRouter()
/** 选中的应用。 */
const appId = computed(() => String(route.params.appId))
/** 仅保存用户提交的条件。 */
const filters = ref(parseFilters(route.query))
/** 页码和排序与详情的游标相互独立。 */
const paging = computed(() => parseIssuePaging(route.query))
/** 固定时间后再发出请求，避免重复读取。 */
const ready = computed(() => route.name === 'crash-issues' && route.query.from && route.query.to)

watch(() => route.fullPath, () => {
  if (route.name !== 'crash-issues') return
  filters.value = parseFilters(route.query)
  // 直达列表时也固定时间，浏览器后退与页内返回使用相同窗口。
  if (!route.query.from || !route.query.to) {
    void router.replace({ query: { ...filtersToQuery(filters.value), ...paging.value } })
  }
}, { immediate: true })

/** 以地址记录已提交条件。 */
function applyFilters(next: CrashFilterForm) {
  void router.push({ query: { ...filtersToQuery(next), ...paging.value, page: 1 } })
}

</script>

<template>
  <AppLayout :app-id="appId" :crash-filters="filters">
    <header class="page-header">
      <div>
        <h1>崩溃问题列表</h1>
        <p class="subtitle">按问题指纹聚合，选择指纹查看该问题的每次上报。</p>
      </div>
    </header>
    <FilterBar :model-value="filters" hide-interval @submit="applyFilters" />
    <CrashIssuePanel v-if="ready" :app-id="appId" :filters="filters" :paging="paging" />
  </AppLayout>
</template>
