<script setup lang="ts" generic="T">
import AppButton from './common/AppButton.vue'
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { errorMessage } from '../api/http'
import AppSelect from './AppSelect.vue'
import type { ManagementPage, UserStatus } from '../types/platformUser'
import type { MemberQuery } from '../types/appMember'
import type { AppRole } from '../types/app'

/** 读操作由页面绑定当前授权范围。 */
const props = defineProps<{
  load: (filters: MemberQuery, signal: AbortSignal) => Promise<ManagementPage<T>>
  roles?: Record<AppRole, string>
}>()
/** 仅在应用失权时通知父页面。 */
const emit = defineEmits<{ failed: [error: unknown] }>()
/** 搜索草稿。 */
const query = ref('')
/** 已提交搜索。 */
let applied = ''
/** 状态筛选。 */
const status = ref<UserStatus | ''>('')
/** 角色筛选。 */
const role = ref<AppRole | ''>('')
/** 当前页。 */
const page = ref(1)
/** 服务端当前页数据。 */
const result = shallowRef<ManagementPage<T>>()
/** 可重试错误。 */
const error = ref('')
/** 在途请求。 */
let pending: AbortController | undefined
/** 请求顺序。 */
let sequence = 0

/** 只接收最新页，删除末页最后一项时回退。 */
async function reload(next = page.value) {
  pending?.abort()
  pending = new AbortController()
  /** 当前读取序号。 */
  const ticket = ++sequence
  page.value = next
  result.value = undefined
  error.value = ''
  try {
    /** 分页结果。 */
    const data = await props.load({ query: applied, status: status.value, role: role.value, page: next }, pending.signal)
    if (ticket !== sequence) return
    if (next > Math.max(data.totalPages, 1)) return void reload(Math.max(data.totalPages, 1))
    result.value = data
  } catch (cause) {
    if (ticket !== sequence) return
    console.warn('[管理列表] 加载失败')
    error.value = errorMessage(cause)
    emit('failed', cause)
  }
}

/** 角色筛选选项列表。 */
const roleOptions = computed(() => [
  { value: '', label: '全部角色' },
  ...Object.entries(props.roles ?? {}).map(([key, label]) => ({ value: key, label })),
])
/** 账号状态筛选选项列表。 */
const statusOptions = [
  { value: '', label: '全部状态' },
  { value: 'ACTIVE', label: '正常' },
  { value: 'DISABLED', label: '已停用' },
]

/** 更新条件时从第一页查询。 */
function search() {
  applied = query.value.trim()
  void reload(1)
}

onMounted(() => void reload())
onBeforeUnmount(() => {
  sequence++
  pending?.abort()
})
defineExpose({ reload })
</script>

<template>
  <section class="panel directory">
    <form class="directory-tools" @submit.prevent="search">
      <div class="field"><input v-model="query" aria-label="搜索" type="search" placeholder="搜索邮箱或显示名称" maxlength="320" /></div>
      <div v-if="roles" class="field directory-select-field">
        <AppSelect v-model="role" :options="roleOptions" aria-label="角色筛选" @change="search" />
      </div>
      <div class="field directory-select-field">
        <AppSelect v-model="status" :options="statusOptions" aria-label="状态筛选" @change="search" />
      </div>
      <AppButton size="lg" type="submit">搜索</AppButton>
      <span v-if="result" class="directory-count">共 {{ result.totalItems }} 人</span>
    </form>
    <div v-if="error" class="directory-state" role="alert">{{ error }} <AppButton @click="reload()">重试</AppButton></div>
    <div v-else-if="!result" class="directory-state">正在加载…</div>
    <div v-else-if="!result.items.length" class="directory-state">暂无匹配记录</div>
    <template v-else>
      <slot :items="result.items" />
      <footer class="directory-tools">
        <span>第 {{ page }} / {{ result.totalPages }} 页</span>
        <AppButton size="lg" :disabled="page === 1" @click="reload(page - 1)">上一页</AppButton>
        <AppButton size="lg" :disabled="page >= result.totalPages" @click="reload(page + 1)">下一页</AppButton>
      </footer>
    </template>
  </section>
</template>

<style>
.directory-tools, .directory-actions, .directory-add {
  display:flex; align-items:center; gap:var(--space-12); flex-wrap:wrap;
}
.directory-tools, .directory-add { padding:var(--space-16) var(--space-20); color:var(--muted); font-size:var(--font-size-13) }
.directory-tools .field:first-child, .directory-add .field:first-child { width:min(33%, 350px) }
.directory-select-field { min-width: 118px }
.directory-add { margin-bottom:var(--space-16) }
.directory-count { margin-left:auto }
footer.directory-tools { justify-content:flex-end }
.directory-state { text-align:center; padding:var(--space-54) var(--space-20); color:var(--muted) }
.directory table { width:100%; border-collapse:collapse; font-size:var(--font-size-13) }
.directory th, .directory td { text-align:left; white-space:normal; overflow-wrap:anywhere; padding:var(--space-15) var(--space-12); border-block:1px solid var(--line) }
.directory th { color:var(--text-secondary); font-size:var(--font-size-12); background:var(--surface-soft); font-weight:600; white-space:nowrap }
.directory tr:hover td { background:var(--directory-hover) }
.directory tr > :first-child { min-width:180px; padding-left:var(--space-20) }
.directory tr > :nth-child(4) { white-space:nowrap; font-variant-numeric:tabular-nums }
.directory tr > :last-child { white-space:nowrap; padding-right:var(--space-20) }
.directory small { display:block; margin-top:var(--space-5); color:var(--muted); font-size:var(--font-size-12) }
.directory-role, .directory-status { display:inline-flex; align-items:center; gap:var(--space-6); color:var(--directory-active); font-size:var(--font-size-12); font-weight:500 }
.directory-status::before { content:""; width:6px; height:6px; background:currentColor; border-radius:50% }
.directory-status.off { color:var(--directory-inactive) }
.directory-role { color:var(--directory-admin); padding:var(--space-3) var(--space-7); background:var(--directory-admin-bg); border-radius:var(--radius-4) }
.directory-actions .field { width:auto; min-width:104px }
.directory-actions .field select { height:var(--control-xs); min-height:var(--control-xs); padding:var(--space-5) var(--space-10); line-height:var(--leading-20px); font-size:var(--font-size-12-5) }
.directory-actions > button { border:none; background:none; padding:var(--space-4) 0; font-size:var(--font-size-13); color:var(--primary); cursor:pointer }
.directory-actions > button:hover { text-decoration:underline }
.directory-actions > button:disabled { opacity:.55; cursor:default }
.directory-actions .danger { color:var(--danger) }
.directory-error { color:var(--danger); font-size:var(--font-size-13) }
</style>
