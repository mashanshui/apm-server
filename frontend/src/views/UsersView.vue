<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import AppLayout from '../components/AppLayout.vue'
import CopyableValue from '../components/CopyableValue.vue'
import ManagementList from '../components/ManagementList.vue'
import { platformUserApi as api } from '../api/platformUserApi'
import { errorMessage } from '../api/http'
import { useSessionStore } from '../stores/session'
import { randomPassword } from '../utils/randomPassword'
import { formatCalendarDate } from '../utils/format'
import type { PlatformUser } from '../types/platformUser'

/** 当前网页身份。 */
const session = useSessionStore()
/** 列表刷新入口。 */
const list = ref<{ reload: (page?: number) => void }>()
/** 弹窗标题。 */
const titles = { create: '创建用户', rename: '编辑显示名称', reset: '重置密码', disable: '停用账号', enable: '启用账号' }
/** 当前操作。 */
const action = ref<keyof typeof titles>()
/** 选中行。 */
const target = ref<PlatformUser>()
/** 新账号邮箱。 */
const email = ref('')
/** 显示名称草稿。 */
const name = ref('')
/** 明文仅存于当前弹窗。 */
const password = ref('')
/** 密码录入操作。 */
const needsPassword = computed(() => action.value === 'create' || action.value === 'reset')
/** 操作错误。 */
const error = ref('')
/** 提交状态。 */
const saving = ref(false)
/** 一次性结果。 */
const success = ref(false)
/** 当前写入请求。 */
let pending: AbortController | undefined

/** 关闭即清空，迟到响应不能恢复弹窗。 */
function close() {
  pending?.abort()
  password.value = email.value = name.value = error.value = ''
  action.value = target.value = undefined
  saving.value = success.value = false
}

/** 自己重置密码时，复制结束后立即触发标准会话过期处理。 */
function dismiss() {
  if (saving.value) return
  /** 关闭后不再保留目标信息。 */
  const expired = success.value && action.value === 'reset' && target.value?.id === session.user?.id
  close()
  if (expired) window.dispatchEvent(new CustomEvent('apm:auth-expired'))
}

/** 初始化独立草稿。 */
function open(mode: keyof typeof titles, row?: PlatformUser) {
  close()
  action.value = mode
  target.value = row
  name.value = row?.displayName ?? ''
}

/**
 * 密码复制成功时清理旧的复制错误提示。
 */
function handlePasswordCopied(): void {
  error.value = ''
}

/**
 * 密码剪贴板写入失败时提示手动复制上方明文。
 */
function handlePasswordCopyFailed(): void {
  error.value = '复制失败，请手动复制上方密码'
}

/** 校验后提交，失败允许原地重试。 */
async function submit() {
  if (!action.value || saving.value || success.value || !session.user?.platformAdmin) return
  error.value = ''
  if (action.value === 'create' && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.value.trim())) {
    error.value = '请输入有效的邮箱地址'
    return
  }
  if (['create', 'rename'].includes(action.value) && (!name.value.trim() || name.value.trim().length > 120)) {
    error.value = '显示名称须为 1 至 120 个字符'
    return
  }
  if (needsPassword.value && (password.value.length < 8 || password.value.length > 128 || password.value.trim() !== password.value)) {
    error.value = '密码须为 8 至 128 个字符且首尾无空白'
    return
  }
  saving.value = true
  pending = new AbortController()
  /** 本次提交信号。 */
  const signal = pending.signal
  try {
    switch (action.value) {
      case 'create': await api.create(email.value.trim(), name.value.trim(), password.value, signal); break
      case 'rename': {
        /** 当前管理员改名时同步顶栏，避免展示旧名。 */
        const updated = await api.rename(target.value!.id, name.value.trim(), signal)
        if (!signal.aborted && session.user && target.value?.id === session.user.id) {
          session.user.displayName = updated.displayName
        }
        break
      }
      case 'reset': await api.reset(target.value!.id, password.value, signal); break
      default: await api.status(target.value!.id, action.value === 'disable' ? 'DISABLED' : 'ACTIVE', signal)
    }
    if (signal.aborted) return
    console.info('[用户管理] 操作成功', action.value)
    saving.value = false
    // 自己重置后先允许复制，再由下一次请求进入失效流程。
    if (action.value !== 'reset' || target.value?.id !== session.user?.id) list.value?.reload(action.value === 'create' ? 1 : undefined)
    if (needsPassword.value) success.value = true
    else close()
  } catch (cause) {
    if (signal.aborted) return
    console.warn('[用户管理] 操作失败', action.value)
    saving.value = false
    error.value = errorMessage(cause)
  }
}

watch(() => [session.user?.id, session.user?.platformAdmin], close, { flush: 'sync' })
onBeforeUnmount(close)
</script>

<template>
  <AppLayout>
    <section v-if="!session.user?.platformAdmin" class="panel directory-state">
      无权访问用户管理。<RouterLink to="/apps">返回我的应用</RouterLink>
    </section>
    <template v-else>
      <header class="page-header">
        <div><h1>用户管理</h1><p class="subtitle">管理平台登录账号。应用访问权限由各应用的成员角色决定。</p></div>
        <button class="button button-primary" @click="open('create')">创建用户</button>
      </header>
      <ManagementList ref="list" :key="session.user.id" :load="api.list" v-slot="{ items }">
        <table>
          <thead><tr><th>用户 / 登录邮箱</th><th>平台身份</th><th>账号状态</th><th>创建日期</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="row in items" :key="row.id">
              <td><strong>{{ row.displayName }}</strong><small>{{ row.email }}</small></td>
              <td><span v-if="row.platformAdmin" class="directory-role">平台管理员</span><span v-else>普通用户</span></td>
              <td><span class="directory-status" :class="{ off: row.status === 'DISABLED' }">{{ row.status === 'ACTIVE' ? '正常' : '已停用' }}</span></td>
              <td>{{ formatCalendarDate(row.createdAt) }}</td>
              <td><div class="directory-actions">
                <button @click="open('rename', row)">编辑</button>
                <button @click="open('reset', row)">重置密码</button>
                <button v-if="row.status === 'DISABLED'" @click="open('enable', row)">启用</button>
                <button v-else-if="row.id !== session.user.id && !row.platformAdmin" class="danger" @click="open('disable', row)">停用</button>
              </div></td>
            </tr>
          </tbody>
        </table>
      </ManagementList>
      <div v-if="action" class="directory-overlay" @click.self="dismiss()" @keydown.esc="dismiss()">
        <form class="panel directory-dialog" role="dialog" aria-modal="true" :aria-label="titles[action]" novalidate @submit.prevent="submit">
          <h2>{{ titles[action] }}{{ success ? '成功' : '' }}</h2>
          <p v-if="target">{{ target.displayName }} · {{ target.email }}</p>
          <template v-if="success">
            <p>请妥善保存并安全传递密码，关闭后无法再次查看。</p>
            <code>{{ password }}</code>
          </template>
          <template v-else>
            <label v-if="action === 'create'" class="field">登录邮箱<input v-model="email" type="email" maxlength="320" :disabled="saving" /></label>
            <label v-if="action === 'rename' || action === 'create'" class="field">显示名称<input v-model="name" maxlength="120" :disabled="saving" /></label>
            <div v-if="needsPassword" class="field">
              <label for="new-password">新密码</label>
              <div class="directory-actions">
                <input id="new-password" v-model="password" type="password" autocomplete="new-password" placeholder="8 至 128 个字符" :disabled="saving" />
                <button type="button" class="button" :disabled="saving" @click="password = randomPassword()">随机生成</button>
              </div>
              <p v-if="action === 'reset'">重置后该账号将在所有设备上退出登录。</p>
            </div>
            <p v-if="action === 'disable'">停用后，该用户将立即退出登录且无法访问任何应用。若对方是唯一活跃的所有者，应用将失去活跃所有者。</p>
            <p v-if="action === 'enable'">启用后，该用户可重新登录并访问仍有成员关系的应用。</p>
          </template>
          <p v-if="error" class="field-error" role="alert">{{ error }}</p>
          <div class="directory-buttons">
            <button type="button" class="button" :disabled="saving" @click="dismiss">{{ success ? '关闭' : '取消' }}</button>
            <CopyableValue
              v-if="success"
              button-only
              show-label
              variant="primary"
              label="密码"
              button-text="复制密码"
              :value="password"
              :show-fallback="false"
              @copied="handlePasswordCopied"
              @failed="handlePasswordCopyFailed"
            />
            <button v-else class="button" :class="action === 'disable' ? 'button-danger' : 'button-primary'" :disabled="saving">
              {{ saving ? '提交中…' : '确认' }}
            </button>
          </div>
        </form>
      </div>
    </template>
  </AppLayout>
</template>
