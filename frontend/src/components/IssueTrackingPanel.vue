<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import AppButton from './common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ApiError, errorMessage } from '../api/http'
import { issueTrackingApi } from '../api/issueTrackingApi'
import type { IssueKey, IssueMember, IssueSnapshot, IssueStatus, IssueTracking, IssueUpdate } from '../types/issueTracking'
import { fixReasons } from '../types/issueTracking'
import FixVerificationBadge from './FixVerificationBadge.vue'
import AppSelect from './AppSelect.vue'
import { formatAppRole, formatDateTime } from '../utils/format'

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
/** 状态下拉选项列表。 */
const statusOptions = (Object.entries(labels) as [IssueStatus, string][]).map(([value, label]) => ({ value, label }))
/** 负责人下拉选项列表（空字符串代表未指派）。 */
const assigneeOptions = computed(() => {
  const list: { value: string; label: string; disabled?: boolean }[] = [{ value: '', label: '未指派' }]
  if (current.value?.assignee && !candidates.value.some((m) => m.userId === current.value?.assignee?.userId)) {
    list.push({
      value: current.value.assignee.userId,
      label: `${current.value.assignee.displayName ?? '已退出应用'}（不在候选中）`,
      disabled: true,
    })
  }
  for (const m of candidates.value) {
    list.push({ value: m.userId, label: `${m.displayName} · ${formatAppRole(m.role)}` })
  }
  return list
})
/** 角色未知时只读。 */
const writable = computed(() => ['OWNER', 'ADMIN', 'DEVELOPER'].includes(props.role ?? ''))
/** 服务端最新快照。 */
const current = ref<IssueTracking>()
/** 当前快照对应的核验结果。 */
const verification = computed(() => current.value?.status === 'RESOLVED' ? current.value.fixVerification : undefined)
/** 无样本的缺失版本码也允许人工重开。 */
const canReopen = computed(() => writable.value && (verification.value?.status === 'REOCCURRED'
  || verification.value?.status === 'NEEDS_VERIFICATION'))
/** 核验是否属于需要优先关注的再现或待核实状态。 */
const verificationNeedsAttention = computed(() => verification.value?.status === 'REOCCURRED'
  || verification.value?.status === 'NEEDS_VERIFICATION')
/** 独立编辑副本。 */
const draft = ref<IssueUpdate>()
/** 行内编辑表单展开状态，默认收起为紧凑摘要条以释放首屏堆栈空间。 */
const editing = ref(false)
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

/** 切换身份时销毁旧草稿和请求，并收起行内编辑表单。 */
function reset() {
  controller?.abort()
  controller = undefined
  current.value = undefined
  members.value = []
  draft.value = undefined
  editing.value = false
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

/** 展开行内编辑表单。 */
function openEdit() {
  if (!writable.value || !current.value) return
  editing.value = true
  saved.value = false
  console.debug('[问题处理] 展开行内编辑表单', { version: current.value.version })
}

/** 取消编辑并按服务端已保存快照重置草稿，收拢回紧凑摘要条。 */
function cancelEdit() {
  if (saving.value) return
  if (current.value) {
    draft.value = formOf(current.value)
  }
  error.value = ''
  editing.value = false
  console.debug('[问题处理] 取消编辑并收起表单')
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
    editing.value = false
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
  <section v-else class="panel tracking" :class="{ 'is-editing': editing }" aria-label="问题处理">
    <header class="tracking-summary-bar">
      <div class="tracking-summary-main">
        <strong class="tracking-title">问题处理</strong>
        <template v-if="current">
          <AppBadge :class="`status-${current.status.toLowerCase()}`">{{ labels[current.status] }}</AppBadge>
          <FixVerificationBadge :result="verification" />
          <span class="tracking-meta-chip">
            <span class="tracking-meta-label">负责人</span>
            <strong>{{ current.assignee?.displayName ?? (current.assignee ? '已退出应用' : '未指派') }}</strong>
          </span>
          <span v-if="current.fixedAppVersion" class="tracking-meta-chip">
            <span class="tracking-meta-label">修复版本</span>
            <strong>{{ current.fixedAppVersion }}</strong>
          </span>
          <span v-if="current.resolvedAt" class="tracking-meta-chip">
            <span class="tracking-meta-label">解决时间</span>
            <span>{{ formatDateTime(current.resolvedAt) }}</span>
          </span>
        </template>
        <span v-else class="tracking-loading">{{ error ? '读取失败' : '正在加载…' }}</span>
      </div>

      <div v-if="current" class="tracking-summary-actions">
        <span v-if="saved" class="tracking-saved-pill" role="status">已保存</span>
        <span class="tracking-meta-count">{{ writable ? '可编辑' : '只读' }} · {{ current.historyTotal }} 条变更</span>
        <AppButton
          v-if="writable"
          type="button"
          class="tracking-toggle-btn"
          :class="{ 'button-quiet': editing }"
          :aria-expanded="editing ? 'true' : 'false'"
          @click="editing ? cancelEdit() : openEdit()"
        >
          {{ editing ? '收起编辑' : '编辑处理' }}
        </AppButton>
      </div>
    </header>

    <div v-if="error" class="notice notice-warning tracking-alert" role="alert">
      <span>{{ error }}</span>
      <AppButton type="button" @click="load">重新加载最新状态</AppButton>
    </div>

    <template v-if="current && draft">
      <section
        v-if="verification && verification.status !== 'NOT_APPLICABLE'"
        class="evidence"
        :class="{ 'evidence-attention': verificationNeedsAttention }"
        aria-label="修复核验"
      >
        <div class="evidence-body">
          <div class="evidence-headline">
            <strong>修复核验</strong>
            <FixVerificationBadge :result="verification" />
            <span v-if="verification.reasons.length" class="evidence-reason">
              {{ verification.reasons.map(code => fixReasons[code]).join('、') }}
            </span>
          </div>
          <p class="evidence-metrics">
            全应用近 30 天（{{ formatDateTime(verification.windowFrom) }} 至 {{ formatDateTime(verification.windowTo) }}）
            <template v-if="verification.status !== 'UNAVAILABLE'">
              · 命中 {{ verification.matchedEvents }} 次 · 影响 {{ verification.affectedDevices }} 台设备
              <span v-if="verification.ignoredOlderEvents"> · 已忽略旧构建 {{ verification.ignoredOlderEvents }} 次</span>
            </template>
          </p>
          <p v-if="canReopen && invalidAssignee" class="notice notice-warning evidence-assignee-notice" role="status">
            原负责人已无法指派。请点击「编辑处理」选择新负责人或“未指派”，再确认重开。其他字段沿用已保存的内容。
          </p>
        </div>
        <div class="evidence-actions">
          <RouterLink
            v-if="verification.sample"
            class="link-button"
            :to="{ name: issue.module === 'anr' ? 'anr-event-detail' : 'crash-event-detail',
              params: { appId: issue.appId, eventId: verification.sample.eventId }, query: versionSource }"
          >
            打开命中样本
          </RouterLink>
          <AppButton
            v-if="canReopen"
            class="reopen"
            type="button"
            :disabled="saving || needsReplacement"
            @click="save(true)"
          >
            确认重开（转为待处理）
          </AppButton>
        </div>
      </section>

      <form v-if="writable && editing" class="tracking-form" @submit.prevent="save()" @input="saved = false">
        <fieldset :disabled="saving">
          <p v-if="needsReplacement && !canReopen" class="wide notice notice-warning">原负责人已无法指派，请选择新负责人或“未指派”后保存。</p>
          <label>处理状态<AppSelect v-model="draft.status" :options="statusOptions" aria-label="处理状态" size="md" :disabled="saving" @change="saved = false" /></label>
          <label>负责人<AppSelect :model-value="draft.assigneeUserId ?? ''" :options="assigneeOptions" aria-label="负责人" size="md" :disabled="saving" @update:model-value="draft.assigneeUserId = String($event) || null; saved = false" /></label>
          <AppButton type="button" class="tracking-sample-btn" :disabled="!sample" @click="fillSample">带入当前样本版本</AppButton>
          <label>修复版本<input v-model="draft.fixedAppVersion" maxlength="128" placeholder="版本名"></label>
          <label>版本码<input v-model.number="draft.fixedVersionCode" type="number" min="1" step="1" placeholder="正整数"></label>
          <label>构建标识<input v-model="draft.fixedBuildId" maxlength="256" placeholder="Build ID"></label>
          <p v-if="draft.status === 'RESOLVED' && !draft.fixedVersionCode" class="wide notice notice-warning">未填写版本码，后续修复核验将保持待核实，仍可保存。</p>
          <label class="wide">备注<textarea v-model="draft.note" maxlength="2000" rows="2" placeholder="记录排查进展或修复说明"></textarea></label>
          <div class="wide actions">
            <AppButton type="button" :disabled="saving" @click="cancelEdit">取消</AppButton>
            <AppButton variant="primary" type="submit" :disabled="needsReplacement">{{ saving ? '保存中…' : '保存处理状态' }}</AppButton>
          </div>
        </fieldset>
      </form>

      <div v-else-if="!writable && (current.fixedAppVersion || current.fixedVersionCode || current.fixedBuildId || current.note)" class="readonly-summary">
        <span>版本码 {{ current.fixedVersionCode ?? '—' }} · 构建标识 {{ current.fixedBuildId || '—' }}</span>
        <span v-if="current.note">备注：{{ current.note }}</span>
      </div>

      <details v-if="current.history.length" class="history">
        <summary>变更历史 · 最近 {{ current.history.length }} / 共 {{ current.historyTotal }} 条</summary>
        <article v-for="item in current.history" :key="item.id">
          <strong>{{ item.actor.displayName ?? item.actor.userId }}</strong> · {{ formatDateTime(item.createdAt) }}
          <p v-if="item.before">变更前　{{ summary(item.before) }}</p>
          <p>{{ item.before ? '变更后' : '创建时' }}　{{ summary(item.after) }}</p>
        </article>
      </details>
      <p v-else-if="editing" class="history-empty">暂无变更记录</p>
    </template>
  </section>
</template>

<style scoped>
.tracking {
  container-type: inline-size;
  margin-bottom: var(--space-12);
  padding: var(--space-12) var(--space-16);
  overflow-wrap: anywhere;
  font-size: var(--font-size-13);
}

.tracking-summary-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-10) var(--space-14);
  min-height: var(--control-xs);
}

.tracking-summary-main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-8) var(--space-10);
  min-width: 0;
}

.tracking-title {
  color: var(--text-strong);
  font-size: var(--font-size-14);
  font-weight: 650;
}

.tracking-meta-chip {
  display: inline-flex;
  align-items: center;
  gap: var(--space-5);
  color: var(--text);
  font-size: var(--font-size-12-5);
}

.tracking-meta-label {
  color: var(--muted);
  font-size: var(--font-size-12);
}

.tracking-meta-chip strong {
  color: var(--text-strong);
  font-weight: 600;
}

.tracking-loading {
  color: var(--muted);
  font-size: var(--font-size-12-5);
}

.tracking-summary-actions {
  display: flex;
  align-items: center;
  gap: var(--space-10);
  flex-shrink: 0;
}

.tracking-meta-count {
  color: var(--muted);
  font-size: var(--font-size-12);
  font-variant-numeric: tabular-nums;
}

.tracking-saved-pill {
  display: inline-flex;
  align-items: center;
  padding: var(--space-2) var(--space-8);
  border-radius: var(--radius-999);
  border: 1px solid var(--success-border);
  background: var(--success-soft);
  color: var(--success);
  font-size: var(--font-size-11-5);
  font-weight: 600;
}

.tracking-toggle-btn {
  min-height: 30px;
  padding: 0 var(--space-11);
  font-size: var(--font-size-12);
}

.tracking-alert {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-10);
  margin: var(--space-10) 0 0;
}

.badge.status-resolved {
  border-color: var(--success-border);
  background: var(--success-soft);
  color: var(--success);
}

.badge.status-in_progress {
  border-color: var(--primary-border);
  background: var(--primary-soft);
  color: var(--primary);
}

.badge.status-open {
  border-color: var(--warning-border);
  background: var(--warning-soft);
  color: var(--warning);
}

.evidence {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-10) var(--space-16);
  margin-top: var(--space-10);
  padding: var(--space-10) var(--space-12);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-soft);
}

.evidence-attention {
  border-color: var(--warning-border);
  border-left: 3px solid var(--warning);
  background: var(--warning-soft);
}

.evidence-body {
  min-width: 0;
  flex: 1 1 360px;
}

.evidence-headline {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-8);
  color: var(--text-strong);
  font-size: var(--font-size-12-5);
}

.evidence-reason {
  color: var(--text);
  font-weight: 500;
}

.evidence-metrics {
  margin: var(--space-4) 0 0;
  color: var(--muted-strong);
  font-size: var(--font-size-12);
  line-height: var(--leading-1-5);
}

.evidence-assignee-notice {
  margin: var(--space-8) 0 0;
}

.evidence-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-10);
  flex-shrink: 0;
}

.tracking-form {
  margin-top: var(--space-12);
  padding-top: var(--space-12);
  border-top: 1px solid var(--line);
}

fieldset {
  padding: 0;
  margin: 0;
  border: 0;
  min-width: 0;
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  align-items: end;
  gap: var(--space-12);
}

label {
  min-width: 0;
  display: grid;
  gap: var(--space-5);
  color: var(--muted-strong);
  font-size: var(--font-size-12);
  font-weight: 600;
}

input, select, textarea {
  width: 100%;
  min-width: 0;
  padding: var(--space-7) var(--space-10);
  font-size: var(--font-size-12-5);
  line-height: var(--leading-20px);
}

input, select {
  height: var(--control-md);
}

textarea {
  resize: vertical;
}

.tracking-sample-btn {
  height: var(--control-md);
}

.wide {
  grid-column: 1 / -1;
}

.actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: var(--space-10);
}

.readonly-summary {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-8) var(--space-16);
  margin-top: var(--space-8);
  padding-top: var(--space-8);
  border-top: 1px solid var(--line);
  color: var(--muted-strong);
  font-size: var(--font-size-12);
}

.history {
  border-top: 1px solid var(--line);
  margin-top: var(--space-10);
  padding-top: var(--space-8);
  max-height: 320px;
  overflow: auto;
}

.history summary {
  cursor: pointer;
  color: var(--muted-strong);
  font-size: var(--font-size-12);
  font-weight: 600;
}

.history article {
  border-top: 1px solid var(--line);
  margin-top: var(--space-10);
  padding-top: var(--space-10);
  font-size: var(--font-size-12);
}

.history-empty {
  margin: var(--space-10) 0 0;
  padding-top: var(--space-8);
  border-top: 1px solid var(--line);
  color: var(--muted);
  font-size: var(--font-size-12);
}

p {
  margin: var(--space-4) 0;
  white-space: pre-wrap;
}

@container (max-width: 560px) {
  fieldset {
    grid-template-columns: 1fr;
  }
}
</style>
