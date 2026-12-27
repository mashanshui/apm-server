<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ApiError, errorMessage } from '../api/http'
import { issueTrackingApi } from '../api/issueTrackingApi'
import type { IssueKey, IssueMember, IssueSnapshot, IssueStatus, IssueTracking, IssueUpdate } from '../types/issueTracking'
import { fixReasons } from '../types/issueTracking'
import FixVerificationBadge from './FixVerificationBadge.vue'
import { formatDateTime } from '../utils/format'

/** 当前问题与所选样本分开传递，换样本不影响草稿。 */
const props = defineProps<{
  issue: IssueKey | null
  role: string | null
  /** 详情页已按白名单校验的返回上下文。 */
  versionSource?: Record<string, string>
  sample?: { appVersion: string; versionCode: number | null; buildId: string | null }
}>()
/** 状态文案。 */
const labels: Record<IssueStatus, string> = { OPEN: '待处理', IN_PROGRESS: '处理中', RESOLVED: '已解决', IGNORED: '已忽略' }
/** 角色未知时只读。 */
const writable = computed(() => ['OWNER', 'ADMIN', 'DEVELOPER'].includes(props.role ?? ''))
/** 服务端最新快照。 */
const current = ref<IssueTracking>()
/** 当前快照对应的核验结果。 */
const verification = computed(() => current.value?.status === 'RESOLVED' ? current.value.fixVerification : undefined)
/** 无样本的缺失版本码也允许人工重开。 */
const canReopen = computed(() => writable.value && (verification.value?.status === 'REOCCURRED'
  || verification.value?.status === 'NEEDS_VERIFICATION'))
/** 独立编辑副本。 */
const draft = ref<IssueUpdate>()
/** 当前应用的成员。 */
const members = ref<IssueMember[]>([])
/** 仅显示可指派的成员。 */
const candidates = computed(() => members.value.filter(member => member.assignable))
/** 原负责人可能不在前 200 个候选中，是否失效以详情快照为准。 */
const invalidAssignee = computed(() => current.value?.assignee?.assignable === false)
/** 失效时必须主动清空或改选，不能静默丢失原负责人。 */
const needsReplacement = computed(() => invalidAssignee.value && draft.value?.assigneeUserId === current.value?.assignee?.userId)
/** 写请求期间冻结表单。 */
const saving = ref(false)
/** 请求错误不覆盖用户输入。 */
const error = ref('')
/** 保存完成提示。 */
const saved = ref(false)
/** 当前归组的所有在途请求。 */
let controller: AbortController | undefined

/** 切换身份时销毁旧草稿和请求。 */
function reset() {
  controller?.abort()
  controller = undefined
  current.value = undefined
  members.value = []
  draft.value = undefined
  error.value = ''
  saving.value = false
  saved.value = false
}

/** 只从服务器确认过的数据创建下一版草稿。 */
function accept(value: IssueTracking) {
  current.value = value
  draft.value = formOf(value)
}

/** 快捷重开从已保存值生成请求，避免提交未保存的编辑。 */
function formOf(value: IssueTracking): IssueUpdate {
  return { expectedVersion: value.version, status: value.status, assigneeUserId: value.assignee?.userId ?? null,
    fixedAppVersion: value.fixedAppVersion, fixedVersionCode: value.fixedVersionCode,
    fixedBuildId: value.fixedBuildId, note: value.note }
}

/** 处理权限变化及版本冲突，保留草稿等待显式重载。 */
function fail(reason: unknown) {
  error.value = reason instanceof ApiError && reason.status === 409 ? '状态已被其他成员更新。重新加载将丢弃当前草稿。'
    : reason instanceof ApiError && reason.status === 403 ? '权限不足，请重新加载确认当前权限。' : errorMessage(reason)
  console.warn('[问题处理] 请求失败', reason instanceof ApiError ? reason.status : '未知错误')
}

/** 加载状态与本应用成员，忽略取消之后仍返回的结果。 */
async function load() {
  reset()
  if (!props.issue) return
  controller = new AbortController()
  // 令牌同时用于请求取消和迟到响应判断。
  const { signal } = controller
  try {
    // 名称也用于只读历史。
    const [record, list] = await Promise.all([
      issueTrackingApi.get(props.issue, signal), issueTrackingApi.members(props.issue.appId, signal),
    ])
    if (signal.aborted) return
    members.value = list
    accept(record)
    console.debug('[问题处理] 加载完成', record.version)
  } catch (reason) {
    if (!signal.aborted) fail(reason)
  }
}

/** 使用当前样本覆盖三个版本字段。 */
function fillSample() {
  if (!props.sample || !draft.value) return
  draft.value.fixedAppVersion = props.sample.appVersion
  draft.value.fixedVersionCode = props.sample.versionCode
  draft.value.fixedBuildId = props.sample.buildId
  saved.value = false
}

/** 保存完整表单；空值明确序列化为 null。 */
async function save(reopen = false) {
  if (!controller || !props.issue || !draft.value || saving.value || !writable.value) return
  // 隔离切换问题之后的写入结果。
  const { signal } = controller
  if (needsReplacement.value || (reopen && (!canReopen.value || !current.value))) return
  // 失败时保留独立草稿。
  const payload: IssueUpdate = reopen ? { ...formOf(current.value!), status: 'OPEN' } : draft.value
  // 重开只允许替换已失效的负责人，其他字段仍来自已保存快照。
  if (reopen && invalidAssignee.value) payload.assigneeUserId = draft.value.assigneeUserId
  // 原生数字输入框清空时可能产生空字符串。
  const code = payload.fixedVersionCode
  saved.value = false
  if (code != null && String(code) !== '' && (!Number.isSafeInteger(code) || code < 1)) {
    error.value = '版本码必须是正整数。'
    return
  }
  if (payload.fixedBuildId && !code) {
    error.value = '填写构建标识时请同时填写版本码。'
    return
  }
  saving.value = true
  error.value = ''
  try {
    // 不发送展示字段或服务端解决时间。
    const record = await issueTrackingApi.put(props.issue, { ...payload, fixedVersionCode: code || null,
      fixedAppVersion: payload.fixedAppVersion || null, fixedBuildId: payload.fixedBuildId || null,
      note: payload.note || null }, signal)
    if (signal.aborted) return
    accept(record)
    saved.value = true
    console.info('[问题处理] 保存完成', record.version)
  } catch (reason) {
    if (!signal.aborted) fail(reason)
  } finally {
    if (!signal.aborted) saving.value = false
  }
}

/** 历史快照保留已离开应用的成员标识。 */
function summary(state: IssueSnapshot) {
  // 找不到当前姓名时仍可区分历史负责人。
  const name = members.value.find(m => m.userId === state.assigneeUserId)?.displayName ?? state.assigneeUserId
  return [labels[state.status], name || '未指派', state.fixedAppVersion, state.fixedVersionCode == null ? null : '版本码 ' + state.fixedVersionCode,
    state.fixedBuildId, state.resolvedAt && formatDateTime(state.resolvedAt), state.note].filter(Boolean).join(' · ')
}

watch(() => [props.issue?.appId, props.issue?.module, props.issue?.fingerprintVersion,
  props.issue?.fingerprint, props.role].join('|'), load, { immediate: true })
window.addEventListener('apm:auth-expired', reset)
onBeforeUnmount(() => {
  window.removeEventListener('apm:auth-expired', reset)
  reset()
})
</script>

<template>
  <div v-if="!issue" class="notice tracking">当前归组暂不支持跨版本问题跟踪，仅支持已还原的 JVM 崩溃和正式主线程 ANR。</div>
  <section v-else class="panel detail-card tracking">
    <header>
      <strong>问题处理</strong>
      <template v-if="current">
        <span class="badge" :class="{ resolved: current.status === 'RESOLVED' }">{{ labels[current.status] }}</span>
        <FixVerificationBadge :result="verification" />
        {{ current.assignee?.displayName ?? (current.assignee ? '已退出应用' : '未指派') }}
        <span v-if="current.fixedAppVersion">修复版本 {{ current.fixedAppVersion }}</span>
        <span class="hint">{{ writable ? '编辑' : '只读' }} · {{ current.historyTotal }} 条变更</span>
      </template>
      <span v-else>{{ error ? '读取失败' : '正在加载…' }}</span>
    </header>
    <div v-if="error" class="notice notice-warning" role="alert">
      {{ error }} <button type="button" class="button" @click="load">重新加载最新状态</button>
    </div>
    <template v-if="current && draft">
      <section v-if="verification && verification.status !== 'NOT_APPLICABLE'" class="evidence" aria-label="修复核验">
        <strong>修复核验</strong> <FixVerificationBadge :result="verification" />
        <p v-if="verification.reasons.length">{{ verification.reasons.map(code => fixReasons[code]).join('、') }}</p>
        <p>全应用近 30 天 · {{ formatDateTime(verification.windowFrom) }} 至 {{ formatDateTime(verification.windowTo) }}</p>
        <p v-if="verification.status !== 'UNAVAILABLE'">命中 {{ verification.matchedEvents }} 次 · 影响 {{ verification.affectedDevices }} 台设备
          <span v-if="verification.ignoredOlderEvents"> · 已忽略旧构建 {{ verification.ignoredOlderEvents }} 次</span>
        </p>
        <p v-if="canReopen && invalidAssignee" class="notice notice-warning" role="status">
          原负责人已无法指派。请在下方选择新负责人或“未指派”，再确认重开。其他字段沿用已保存的内容。
        </p>
        <div class="evidence-actions">
          <RouterLink v-if="verification.sample" :to="{ name: issue.module === 'anr' ? 'anr-event-detail' : 'crash-event-detail',
            params: { appId: issue.appId, eventId: verification.sample.eventId }, query: versionSource }">打开命中样本</RouterLink>
          <button v-if="canReopen" class="button reopen" type="button" :disabled="saving || needsReplacement" @click="save(true)">确认重开（转为待处理）</button>
        </div>
      </section>
      <form v-if="writable" @submit.prevent="save()" @input="saved = false">
        <fieldset :disabled="saving">
          <p v-if="needsReplacement && !canReopen" class="wide notice notice-warning">原负责人已无法指派，请选择新负责人或“未指派”后保存。</p>
          <label>处理状态<select v-model="draft.status">
            <option v-for="(label, status) in labels" :key="status" :value="status">{{ label }}</option>
          </select></label>
          <label>负责人<select v-model="draft.assigneeUserId">
            <option :value="null">未指派</option>
            <option v-if="current.assignee && !candidates.some(m => m.userId === current?.assignee?.userId)"
              :value="current.assignee.userId" disabled>{{ current.assignee.displayName ?? '已退出应用' }}（不在候选中）</option>
            <option v-for="m in candidates" :key="m.userId" :value="m.userId">{{ m.displayName }} · {{ m.role }}</option>
          </select></label>
          <button type="button" class="button" :disabled="!sample" @click="fillSample">带入当前样本版本</button>
          <label>修复版本<input v-model="draft.fixedAppVersion" maxlength="128" placeholder="版本名"></label>
          <label>版本码<input v-model.number="draft.fixedVersionCode" type="number" min="1" step="1" placeholder="正整数"></label>
          <label>构建标识<input v-model="draft.fixedBuildId" maxlength="256" placeholder="Build ID"></label>
          <p v-if="draft.status === 'RESOLVED' && !draft.fixedVersionCode" class="wide notice notice-warning">未填写版本码，后续修复核验将保持待核实，仍可保存。</p>
          <label class="wide">备注<textarea v-model="draft.note" maxlength="2000" rows="2" placeholder="记录排查进展或修复说明"></textarea></label>
          <div class="wide actions">
            <span role="status">{{ saved ? '已保存' : '' }}</span>
            <button class="button button-primary" type="submit" :disabled="needsReplacement">{{ saving ? '保存中…' : '保存处理状态' }}</button>
          </div>
        </fieldset>
      </form>
      <div v-else class="readonly">
        <p>修复版本 {{ current.fixedAppVersion || '—' }} · 版本码 {{ current.fixedVersionCode ?? '—' }} · 构建标识 {{ current.fixedBuildId || '—' }}</p>
        <p>备注 {{ current.note || '—' }}</p>
      </div>
      <p v-if="current.resolvedAt">解决时间 {{ formatDateTime(current.resolvedAt) }}</p>
      <details v-if="current.history.length" class="history">
        <summary>变更历史 · 最近 {{ current.history.length }} / 共 {{ current.historyTotal }} 条</summary>
        <article v-for="item in current.history" :key="item.id">
          <strong>{{ item.actor.displayName ?? item.actor.userId }}</strong> · {{ formatDateTime(item.createdAt) }}
          <p v-if="item.before">变更前　{{ summary(item.before) }}</p>
          <p>{{ item.before ? '变更后' : '创建时' }}　{{ summary(item.after) }}</p>
        </article>
      </details>
      <p v-else class="history hint">暂无变更记录</p>
    </template>
  </section>
</template>

<style scoped>
.tracking { container-type: inline-size; margin-bottom: 12px; overflow-wrap: anywhere; font-size: 13px; }
summary { cursor: pointer; }
header, summary { color: var(--text-secondary); }
header strong { color: var(--text-strong); font-size: 15px; }
header span { margin-inline: 8px; }
.hint { float: right; color: var(--muted); }
.evidence { margin-top: 12px; padding: 12px; border: 1px solid var(--line); border-radius: 8px; background: #f8fafc; }
.evidence-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; }
.evidence-actions a { color: var(--primary); font-weight: 600; }
.evidence-actions a:hover { text-decoration: underline; }
.evidence-actions:not(:empty) { margin-top: 10px; }
.resolved { background: #dcfce7; color: #166534; }
fieldset { padding: 0; margin: 16px 0; border: 0; min-width: 0; display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); align-items: end; gap: 12px; }
label { min-width: 0; display: grid; gap: 5px; color: var(--text-secondary); }
input, select, textarea { width: 100%; min-width: 0; padding: 8px 10px; border-radius: 6px; border: 1px solid var(--line-strong); color: var(--text); background: white; }
textarea { resize: vertical; }
.wide { grid-column: 1 / -1; }
.actions { display: flex; align-items: center; justify-content: flex-end; gap: 12px; color: #166534; }
.history, article { border-top: 1px solid var(--line); margin-top: 12px; padding-top: 12px; }
.history { max-height: 360px; overflow: auto; }
p { margin: 6px 0; white-space: pre-wrap; }
@container (max-width: 560px) { fieldset { grid-template-columns: 1fr; } .hint { float: none; } }
</style>
