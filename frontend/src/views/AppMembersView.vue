<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import AppSelect from '../components/AppSelect.vue'
import ManagementList from '../components/ManagementList.vue'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import { ApiError, errorMessage } from '../api/http'
import { appMemberApi as api } from '../api/appMemberApi'
import { APP_ROLE_LABELS, formatCalendarDateTime } from '../utils/format'
import type { AppMember, MemberQuery } from '../types/appMember'
import type { AppRole } from '../types/app'

/** 当前页面路由。 */
const route = useRoute()
/** 应用身份来源。 */
const apps = useAppStore()
/** 当前用户。 */
const session = useSessionStore()
/** 仅使用当前路由标识。 */
const id = computed(() => String(route.params.appId))
/** 应用切换后重新取得角色。 */
const role = ref<AppRole>()
/** 角色说明，复用全站统一中文映射。 */
const roles = APP_ROLE_LABELS
/** 可分配角色。 */
const allowed = computed<AppRole[]>(() => role.value === 'OWNER' ? ['OWNER', 'ADMIN', 'DEVELOPER', 'VIEWER']
  : role.value === 'ADMIN' ? ['DEVELOPER', 'VIEWER'] : [])
/** 可分配角色下拉选项。 */
const roleOptions = computed(() => allowed.value.map((key) => ({ value: key, label: roles[key] })))
/** 精确邮箱草稿。 */
const email = ref('')
/** 新成员默认最小权限。 */
const assigned = ref<AppRole>('VIEWER')
/** 待确认移除的目标。 */
const removing = ref<AppMember>()
/** 当前写入状态。 */
const saving = ref(false)
/** 页面初始化与失权反馈。 */
const failed = ref('')
/** 写入错误。 */
const error = ref('')
/** 当前列表实例。 */
const list = ref<{ reload: (page?: number) => void }>()
/** 每个应用独立取消详情与写入。 */
let scope: AbortController | undefined

/** 失权后卸载旧列表。 */
function denied(cause: unknown) {
  if (cause instanceof ApiError && (cause.code === 'APP_NOT_FOUND' || cause.status === 403)) {
    role.value = undefined
    removing.value = undefined
    failed.value = '应用不存在或当前账号已无管理权限，请重新加载。'
    apps.clearCurrent()
    scope?.abort()
  }
}

/** 在应用标识改变的同一轮清空草稿、数据和权限。 */
async function initialize() {
  scope?.abort()
  scope = new AbortController()
  /** 当前应用作用域。 */
  const signal = scope.signal
  role.value = removing.value = undefined
  assigned.value = 'VIEWER'
  email.value = error.value = failed.value = ''
  saving.value = false
  apps.clearCurrent()
  if (!session.user) return
  try {
    /** 重新校验应用身份。 */
    const app = await apps.loadOne(id.value, signal)
    if (!signal.aborted) role.value = app.role
  } catch (cause) {
    if (signal.aborted) return
    failed.value = errorMessage(cause)
    console.warn('[成员管理] 获取角色失败')
  }
}

/** 绑定当前应用。 */
function load(query: MemberQuery, signal: AbortSignal) {
  return api.list(id.value, query, signal)
}

/** 当前行允许编辑且不是自己。 */
function editable(row: AppMember) {
  return row.userId !== session.user?.id && allowed.value.includes(row.role)
}

/** 写入后刷新当前应用；旧响应不能关闭新弹窗。 */
async function save(row?: AppMember, next?: AppRole) {
  if (!scope || saving.value || !allowed.value.length || (row && !editable(row))) return
  /** 绑定当前操作。 */
  const signal = scope.signal
  saving.value = true
  error.value = ''
  try {
    if (!row) await api.add(id.value, email.value.trim(), assigned.value, signal)
    else if (next) await api.change(id.value, row.userId, next, signal)
    else if (removing.value?.userId === row.userId) await api.remove(id.value, row.userId, signal)
    else return
    if (signal.aborted) return
    if (!row) {
      email.value = ''
      assigned.value = 'VIEWER'
    }
    removing.value = undefined
    console.info('[成员管理] 成员关系已更新')
    list.value?.reload(row ? undefined : 1)
  } catch (cause) {
    if (signal.aborted) return
    console.warn('[成员管理] 更新失败')
    error.value = errorMessage(cause)
    denied(cause)
  } finally {
    if (!signal.aborted) saving.value = false
  }
}

/** 切换成员角色并提交更新。 */
function change(row: AppMember, next: string | number) {
  /** 待提交角色。 */
  const targetRole = String(next) as AppRole
  if (allowed.value.includes(targetRole)) void save(row, targetRole)
}

watch([id, () => session.user?.id], initialize, { immediate: true, flush: 'sync' })
onBeforeUnmount(() => scope?.abort())
</script>

<template>
  <AppLayout :app-id="id">
    <header class="page-header">
      <div>
        <h1>成员管理</h1>
        <p class="subtitle" v-if="role">{{ allowed.length ? '通过完整邮箱添加已有平台账号，管理本应用的访问权限。' : '当前角色仅可查看成员列表，无法添加、修改或移除成员。' }}</p>
      </div>
      <span class="directory-role" v-if="role">我的角色 · {{ roles[role] }}</span>
    </header>
    <div v-if="failed" class="panel directory-state" role="alert">
      {{ failed }} <button class="button" @click="initialize">重试</button> <RouterLink to="/apps">返回我的应用</RouterLink>
    </div>
    <template v-else-if="role">
      <form class="panel directory-add" v-if="allowed.length" @submit.prevent="save()">
        <div class="field"><input v-model="email" aria-label="成员邮箱" type="text" inputmode="email" pattern="\s*[^\s@]+@[^\s@]+\s*" required maxlength="320" placeholder="输入完整的登录邮箱" :disabled="saving" /></div>
        <div class="field directory-select-field"><AppSelect v-model="assigned" :options="roleOptions" aria-label="分配角色" :disabled="saving" /></div>
        <button class="button button-primary" :disabled="saving">添加成员</button>
        <span v-if="error && !removing" class="directory-error" role="alert">{{ error }}</span>
      </form>
      <ManagementList ref="list" :key="id" :load="load" :roles="roles" @failed="denied" v-slot="{ items }">
        <table>
          <thead><tr><th>成员 / 登录邮箱</th><th>应用角色</th><th>账号状态</th><th>加入时间</th><th v-if="allowed.length">操作</th></tr></thead>
          <tbody>
            <tr v-for="row in items" :key="row.userId">
              <td><strong>{{ row.displayName }}{{ row.userId === session.user?.id ? '（我）' : '' }}</strong><small>{{ row.email }}</small></td>
              <td><span class="directory-role">{{ roles[row.role] }}</span></td>
              <td><span class="directory-status" :class="{ off: row.status === 'DISABLED' }">{{ row.status === 'ACTIVE' ? '正常' : '已停用' }}</span></td>
              <td>{{ formatCalendarDateTime(row.joinedAt) }}</td>
              <td v-if="allowed.length">
                <div v-if="editable(row)" class="directory-actions">
                  <div class="field">
                    <AppSelect
                      :model-value="row.role"
                      :options="roleOptions"
                      :aria-label="'修改角色 ' + row.displayName"
                      size="xs"
                      :disabled="saving"
                      @change="change(row, $event)"
                    />
                  </div>
                  <button class="danger" :disabled="saving" @click="error = ''; removing = row">移除</button>
                </div>
                <span v-else>—</span>
              </td>
            </tr>
          </tbody>
        </table>
      </ManagementList>
      <div v-if="removing" class="directory-overlay" @keydown.esc="!saving && (removing = undefined)">
        <section class="panel directory-dialog" role="dialog" aria-modal="true" aria-label="移除成员">
          <h2>移除成员</h2>
          <p>确认移除 {{ removing.displayName }}（{{ removing.email }}）？该成员将立即失去本应用的访问权限。</p>
          <p class="field-error" v-if="error" role="alert">{{ error }}</p>
          <div class="directory-buttons">
            <button class="button" :disabled="saving" @click="removing = undefined; error = ''">取消</button>
            <button class="button button-danger" :disabled="saving" @click="save(removing)">确认移除</button>
          </div>
        </section>
      </div>
    </template>
    <div class="panel directory-state" v-else>正在加载应用…</div>
  </AppLayout>
</template>
