<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import AppButton from './common/AppButton.vue'
import CopyableValue from './CopyableValue.vue'
import TruncatedId from './TruncatedId.vue'
import { computed, ref } from 'vue'
import type { CrashIssuePage, CrashIssueSummary, IssuePaging, IssueSort } from '../types/crash'
import { formatDateTime, formatNumber } from '../utils/format'

/** 排行榜省略分页参数。 */
const props = defineProps<{ result: CrashIssuePage; paging?: IssuePaging }>()
/** 排序、跳页与详情入口。 */
const emit = defineEmits<{ open: [issue: CrashIssueSummary]; change: [paging: IssuePaging] }>()
/** 列顺序与对应的服务端字段。 */
const columns: { key: IssueSort; label: string }[] = [
  { key: 'lastSeenAt', label: '最近上报' },
  { key: 'eventCount', label: '发生次数（占比）' },
  { key: 'affectedDeviceCount', label: '影响设备数（占比）' },
]
/** 固定每页 20 个问题。 */
const pages = computed(() => Math.ceil(props.result.totalIssues / 20))
/** 输入值不直接写入路由。 */
const jump = ref('')
/** 非整数或越界时显示提示。 */
const invalid = ref(false)
/** 最多展示相邻五页，避免为大结果集生成大量按钮。 */
const visiblePages = computed(() => {
  /** 靠近末页时向前补齐。 */
  const first = Math.max(1, Math.min((props.paging?.page ?? 1) - 2, pages.value - 4))
  return Array.from({ length: Math.min(5, pages.value) }, (_, index) => first + index)
})
/** 占比最多保留两位小数。 */
const percent = new Intl.NumberFormat('zh-CN', { style: 'percent', maximumFractionDigits: 2 })

/** 零分母与零占比分开呈现。 */
function share(value: number, total: number) {
  return total ? percent.format(value / total) : '—'
}

/** 切列降序，同列反向，始终从第一页开始。 */
function sort(sortBy: IssueSort) {
  if (!props.paging) return
  emit('change', { page: 1, sortBy, order: props.paging.sortBy === sortBy && props.paging.order === 'desc' ? 'asc' : 'desc' })
}

/** 跳转只接受范围内整数。 */
function go(page: number) {
  if (!props.paging) return
  invalid.value = !Number.isInteger(page) || page < 1 || page > pages.value
  if (!invalid.value && page !== props.paging.page) emit('change', { ...props.paging, page })
}
</script>

<template>
  <div v-if="!result.totalIssues" class="empty-state"><p>当前范围没有崩溃问题</p></div>
  <div v-else-if="paging && paging.page > pages" class="notice" role="status">
    结果已变化，当前页超出范围。<button type="button" class="link-button" @click="go(pages)">返回第 {{ pages }} 页</button>
  </div>
  <div v-else class="table-wrap">
    <table class="data-table analysis-table">
      <thead>
        <tr>
          <th v-if="!paging">排名</th>
          <th>问题 / 异常类型</th>
          <th>崩溃会话</th>
          <th v-for="column in columns" :key="column.key"
            :aria-sort="paging?.sortBy === column.key ? (paging.order === 'desc' ? 'descending' : 'ascending') : undefined">
            <button v-if="paging" class="sort" type="button" @click="sort(column.key)">
              {{ column.label }}
              <span aria-hidden="true" class="arrows"><i class="up"></i><i class="down"></i></span>
            </button>
            <template v-else>{{ column.label }}</template>
          </th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="(issue, index) in result.issues" :key="issue.fingerprint">
          <td v-if="!paging" class="rank">{{ index + 1 }}</td>
          <td class="issue-exception-cell">
            <div class="fingerprint-row">
              <TruncatedId
                as="button"
                :mono="true"
                class="link-button fingerprint"
                :value="issue.fingerprint"
                @click="emit('open', issue)"
              />
              <CopyableValue button-only label="指纹" :value="issue.fingerprint" />
              <AppBadge v-if="issue.groupingKind === 'temporary'" tone="warning" single-line>
                <TruncatedId as="span" :mono="false" :value="`临时 · ${issue.buildId ?? ''}`" />
              </AppBadge>
              <AppBadge v-else>正式</AppBadge>
            </div>
            <div>{{ issue.exceptionType || '未知异常' }}</div>
          </td>
          <td>{{ formatNumber(issue.crashedSessionCount) }}</td>
          <td>{{ formatDateTime(issue.lastSeenAt) }}</td>
          <td>{{ formatNumber(issue.eventCount) }}<span>（{{ share(issue.eventCount, result.totalEvents) }}）</span></td>
          <td>{{ formatNumber(issue.affectedDeviceCount) }}<span>（{{ share(issue.affectedDeviceCount, result.totalAffectedDevices) }}）</span></td>
        </tr>
      </tbody>
    </table>
  </div>
  <nav v-if="paging" aria-label="问题分页" class="pagination-bar">
    <span>共 {{ result.totalIssues }} 个问题 · 每页 20 个 · 共 {{ pages }} 页</span>
    <div class="pagination-actions">
      <AppButton type="button" :disabled="paging.page <= 1 || !pages" @click="go(paging.page - 1)">上一页</AppButton>
      <AppButton v-for="page in visiblePages" :key="page" type="button"
        :aria-current="paging.page === page ? 'page' : undefined" @click="go(page)">{{ page }}</AppButton>
      <AppButton type="button" :disabled="paging.page >= pages" @click="go(paging.page + 1)">下一页</AppButton>
      <form @submit.prevent="go(/^\d+$/.test(jump) ? Number(jump) : 0)">
        <input v-model="jump" aria-label="跳转页码" inputmode="numeric" :disabled="!pages" :aria-invalid="invalid" @input="invalid = false" />
        <AppButton type="submit" :disabled="!pages">跳转</AppButton>
      </form>
    </div>
    <span v-if="invalid" role="alert">请输入 1 至 {{ pages }} 之间的整数页码</span>
  </nav>
</template>

<style scoped>
.sort { display: inline-flex; align-items: center; gap: var(--space-6); padding: var(--space-4) 0; background: none; border: 0; font: inherit; color: inherit; }
.arrows { display: grid; gap: var(--space-2); color: var(--line-strong); }
.arrows i { border: 4px solid transparent; }
.arrows .up { border-bottom-color: currentColor; }
.arrows .down { border-top-color: currentColor; }
[aria-sort="ascending"] .up, [aria-sort="descending"] .down, .sort:hover, tbody tr:nth-child(-n+3) .rank { color: var(--primary); }
.rank { font-weight: 700; }
.fingerprint-row .badge { max-width: 45%; min-width: 0; white-space: nowrap; line-height: var(--leading-1-4); }
.fingerprint-row .badge-single-line { display: inline-flex; align-items: center; overflow: hidden; }
.issue-exception-cell div + div { margin-top: var(--space-4); }
td span:not(.badge) { color: var(--muted); }
.pagination-bar, .pagination-actions { flex-wrap: wrap; }
form { display: flex; gap: var(--space-6); }
input { width: 64px; border: 1px solid var(--line-strong); border-radius: var(--radius-5); text-align: center; }
.button[aria-current] { color: var(--on-accent); background: var(--primary); border-color: var(--primary); }
.pagination-bar [role="alert"] { color: var(--danger); width: 100%; text-align: right; }
</style>
