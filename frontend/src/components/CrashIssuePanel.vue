<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import { nextTick, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { crashApi, errorMessage, isAbortError } from '../api/crashApi'
import type { CrashFilterForm, CrashIssuePage, CrashIssueSummary, IssuePaging } from '../types/crash'
import { filtersToQuery, issueOrigin, toApiFilters } from '../utils/query'
import IssueTable from './IssueTable.vue'

/** 仅完整列表传入页码，概述固定查询高频问题。 */
const props = defineProps<{ appId: string; filters: CrashFilterForm; paging?: IssuePaging }>()
/** 通过路由提交排序、页码和下钻事件。 */
const router = useRouter()
/** 当前页和分母始终一起替换。 */
const result = shallowRef<CrashIssuePage>()
/** 查询失败仅影响本面板。 */
const error = ref('')
/** 重试沿用相同参数。 */
const retry = ref(0)
/** 恢复键盘用户操作后的焦点。 */
const panel = ref<HTMLElement>()

watch(() => [props.appId, props.filters, props.paging, retry.value], async (_, __, cleanup) => {
  /** 请求身份，同时覆盖组件卸载及应用切换。 */
  const controller = new AbortController()
  cleanup(() => controller.abort())
  /** 只恢复来自当前面板的键盘操作，避免抢占筛选框焦点。 */
  const restoreFocus = panel.value?.contains(document.activeElement) && document.activeElement?.matches(':focus-visible')
  result.value = undefined
  error.value = ''
  /** 排行榜不读取列表的排序。 */
  const paging: IssuePaging = props.paging ?? { page: 1, sortBy: 'eventCount', order: 'desc' }
  try {
    /** 原子提交本轮数据。 */
    const page = await crashApi.issuePage(props.appId, toApiFilters(props.filters), paging, controller.signal)
    if (controller.signal.aborted) return
    result.value = page
    if (restoreFocus) {
      await nextTick()
      if (!controller.signal.aborted && document.activeElement === document.body) {
        panel.value?.querySelector<HTMLElement>('th[aria-sort] button, .notice button, tbody button')?.focus()
      }
    }
    console.debug('[CrashIssuePanel] 问题加载完成', { page: paging.page, count: page.issues.length })
  } catch (cause) {
    if (controller.signal.aborted || isAbortError(cause)) return
    error.value = errorMessage(cause)
    console.warn('[CrashIssuePanel] 问题加载失败', { page: paging.page })
  }
}, { immediate: true })

/** 使用已提交筛选，避免把表单草稿带入查询。 */
function changePage(paging: IssuePaging) {
  void router.push({ query: { ...filtersToQuery(props.filters), ...paging } })
}

/** 保留进入详情之前的查询位置。 */
function openIssue(issue: CrashIssueSummary) {
  void router.push({ name: 'crash-issue-events', params: { appId: props.appId, fingerprint: issue.fingerprint },
    query: { ...filtersToQuery(props.filters), ...issueOrigin(props.filters, props.paging) } })
}
</script>

<template>
  <section ref="panel" class="panel issue-panel">
    <div class="panel-header">
      <div>
        <h2>{{ paging ? '聚合问题' : '崩溃排行榜' }}</h2>
        <p>{{ paging ? '最近上报按崩溃发生时间排序。新增上报或重新归组可能改变分页结果。' : '按发生次数从高到低展示当前筛选下的前 20 个问题。' }}</p>
      </div>
      <AppBadge v-if="result">共 {{ result.totalIssues }} 个问题</AppBadge>
    </div>
    <div v-if="error" class="notice" role="alert">
      {{ error }} <button class="link-button" type="button" @click="retry++">重试</button>
    </div>
    <div v-else-if="!result" class="loading-state" role="status">正在加载崩溃问题…</div>
    <IssueTable v-else :result="result" :paging="paging" @open="openIssue" @change="changePage" />
  </section>
</template>
