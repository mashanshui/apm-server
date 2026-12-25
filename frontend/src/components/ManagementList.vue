<script setup lang="ts" generic="T">
import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { errorMessage } from '../api/http'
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
      <div v-if="roles" class="field">
        <select v-model="role" aria-label="角色筛选" @change="search">
          <option value="">全部角色</option>
          <option v-for="(label, key) in roles" :key="key" :value="key">{{ label }}</option>
        </select>
      </div>
      <div class="field">
        <select v-model="status" aria-label="状态筛选" @change="search">
          <option value="">全部状态</option><option value="ACTIVE">正常</option><option value="DISABLED">已停用</option>
        </select>
      </div>
      <button class="button">搜索</button>
      <span v-if="result" class="directory-count">共 {{ result.totalItems }} 人</span>
    </form>
    <div v-if="error" class="directory-state" role="alert">{{ error }} <button class="button" @click="reload()">重试</button></div>
    <div v-else-if="!result" class="directory-state">正在加载…</div>
    <div v-else-if="!result.items.length" class="directory-state">暂无匹配记录</div>
    <template v-else>
      <slot :items="result.items" />
      <footer class="directory-tools">
        <span>第 {{ page }} / {{ result.totalPages }} 页</span>
        <button class="button" :disabled="page === 1" @click="reload(page - 1)">上一页</button>
        <button class="button" :disabled="page >= result.totalPages" @click="reload(page + 1)">下一页</button>
      </footer>
    </template>
  </section>
</template>

<style>
.directory-tools, .directory-actions, .directory-add, .directory-buttons {
  display:flex; align-items:center; gap:12px; flex-wrap:wrap;
}
.directory-tools, .directory-add { padding:16px 20px; color:var(--muted); font-size:13px }
.directory-tools .field:first-child, .directory-add .field:first-child { width:min(33%, 350px) }
.directory-add { margin-bottom:16px }
.directory-count { margin-left:auto }
footer.directory-tools, .directory-buttons { justify-content:flex-end }
.directory-state { text-align:center; padding:54px 20px; color:var(--muted) }
.directory table { width:100%; table-layout:fixed; border-collapse:collapse; font-size:13px }
.directory th, .directory td { text-align:left; white-space:normal; overflow-wrap:anywhere; padding:15px 12px; border-block:1px solid var(--line) }
.directory th { color:var(--text-secondary); font-size:12px; background:var(--surface-soft); font-weight:600 }
.directory tr:hover td { background:#f8fbff }
.directory tr > :first-child { width:32%; padding-left:20px }
.directory tr > :last-child { width:25%; padding-right:20px }
.directory small { display:block; margin-top:5px; color:var(--muted); font-size:12px }
.directory-role, .directory-status { display:inline-flex; align-items:center; gap:6px; color:#147052; font-size:12px; font-weight:500 }
.directory-status::before { content:""; width:6px; height:6px; background:currentColor; border-radius:50% }
.directory-status.off { color:#9e461a }
.directory-role { color:#22549d; padding:3px 7px; background:#edf4ff; border-radius:4px }
.directory-actions button { border:none; background:none; padding:4px 0; font-size:13px; color:var(--primary); cursor:pointer }
.directory-actions button:hover { text-decoration:underline }
.directory-actions button:disabled { opacity:.55; cursor:default }
.directory-actions .danger { color:var(--danger) }
.directory-overlay { position:fixed; inset:0; z-index:100; display:grid; place-items:center; background:#0f172a66 }
.directory-dialog { padding:24px; width:min(440px,95vw); display:grid; gap:18px; max-height:95vh; overflow:auto; overflow-wrap:anywhere }
.directory-dialog h2 { margin:0; font-size:19px }
.directory-dialog p { margin:0; color:var(--text-secondary); line-height:1.7; font-size:14px }
.directory-dialog .directory-actions { flex-wrap:nowrap }
.directory-dialog .button { flex-shrink:0 }
.directory-dialog code { user-select:all; overflow-wrap:anywhere; padding:12px; background:var(--surface-soft) }
.directory-dialog .field-error, .directory-error { color:var(--danger); font-size:13px }
.directory-dialog .button-danger { color:white; background:var(--danger); border-color:transparent }
</style>
