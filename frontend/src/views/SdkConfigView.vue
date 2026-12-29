<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import AppButton from '../components/common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import HelpPopover from '../components/HelpPopover.vue'
import { errorMessage } from '../api/http'
import { sdkConfigApi } from '../api/sdkConfig'
import {
  createDefaultSdkConfig,
  createTestSdkConfig,
  SDK_CONFIG_SECTIONS,
  validateSdkConfig,
} from '../config/sdkConfigSchema'
import type { SdkConfigSectionKey, SdkRemoteConfigPayload } from '../types/sdkConfig'
import { formatCalendarDateTime, formatDurationHint } from '../utils/format'

/** 当前路由实例。 */
const route = useRoute()
/** 当前应用 ID。 */
const appId = computed(() => String(route.params.appId))

/** 表单正在编辑的 SDK 配置载荷。 */
const form = ref<SdkRemoteConfigPayload>(createDefaultSdkConfig())
/** 最近一次已保存或加载的服务端配置快照，用于计算脏状态与支持一键放弃改动。 */
const savedSnapshot = ref<SdkRemoteConfigPayload | null>(null)
/** 服务端当前配置版本号。 */
const version = ref(0)
/** 是否为已自定义配置。 */
const customized = ref(false)
/** 最后更新时间 ISO 字符串。 */
const updatedAt = ref<string | null>(null)
/** 当前用户是否具备编辑权限。 */
const canEdit = ref(false)

/** 加载中状态。 */
const loading = ref(true)
/** 保存或重置中状态。 */
const submitting = ref(false)
/** 请求错误提示。 */
const loadError = ref<string | null>(null)
/** 填入预设或写入配置时的反馈提示。 */
const feedbackMessage = ref<string | null>(null)
/** 反馈提示类型。 */
const feedbackKind = ref<'info' | 'success' | 'error'>('success')
/** 当前展开的问号悬浮框对应字段路径（保证互斥，同一时间最多展开一个）。 */
const activeHelpPath = ref<string | null>(null)

/** 正在进行的读取请求控制器，用于切换应用时取消旧请求。 */
let loadAbortController: AbortController | null = null
/** 读取请求序号，防止旧响应覆盖新应用状态。 */
let loadSeq = 0

/** 前端实时校验错误映射。 */
const fieldErrors = computed(() => validateSdkConfig(form.value))
/** 当前是否存在前端校验错误。 */
const hasValidationErrors = computed(() => Object.keys(fieldErrors.value).length > 0)
/** 当前是否存在未发布的本地改动。 */
const isDirty = computed(() => {
  if (!canEdit.value || loading.value || !savedSnapshot.value) return false
  return JSON.stringify(form.value) !== JSON.stringify(savedSnapshot.value)
})

/** 深拷贝配置对象，避免响应式引用共享。 */
function cloneConfig(source: SdkRemoteConfigPayload): SdkRemoteConfigPayload {
  return JSON.parse(JSON.stringify(source)) as SdkRemoteConfigPayload
}

/** 格式化更新时间供顶部元信息栏展示。 */
function formatTimestamp(iso: string | null): string {
  if (!iso) return '尚未自定义'
  return formatCalendarDateTime(iso)
}

/** 为毫秒类参数生成轻量人读时间换算提示，不改变输入框原始提交值。 */
function durationHint(section: SdkConfigSectionKey, field: string, unit?: string): string {
  if (unit !== 'ms') return ''
  const value = getFieldValue(section, field)
  if (typeof value !== 'number' || !Number.isFinite(value)) return ''
  return formatDurationHint(value)
}

/** 从后端加载指定应用的 SDK 配置视图。 */
async function loadConfig(targetAppId: string) {
  const seq = ++loadSeq
  loadAbortController?.abort()
  const controller = new AbortController()
  loadAbortController = controller
  loading.value = true
  submitting.value = false
  canEdit.value = false
  savedSnapshot.value = null
  loadError.value = null
  feedbackMessage.value = null
  activeHelpPath.value = null

  try {
    const view = await sdkConfigApi.get(targetAppId, controller.signal)
    if (seq !== loadSeq || targetAppId !== appId.value) return
    const snapshot = cloneConfig(view.config)
    form.value = cloneConfig(snapshot)
    savedSnapshot.value = snapshot
    version.value = view.version
    customized.value = view.customized
    updatedAt.value = view.updatedAt
    canEdit.value = view.canEdit
    console.info('[SdkConfigView] SDK 配置加载完成', { appId: targetAppId, version: view.version })
  } catch (err) {
    if (err instanceof DOMException && err.name === 'AbortError') return
    if (seq !== loadSeq) return
    loadError.value = errorMessage(err)
    console.warn('[SdkConfigView] 加载应用 SDK 配置失败', { appId: targetAppId, err })
  } finally {
    if (seq === loadSeq && targetAppId === appId.value) {
      loading.value = false
    }
  }
}

watch(appId, (nextAppId) => {
  void loadConfig(nextAppId)
}, { immediate: true })

onBeforeUnmount(() => {
  loadSeq += 1
  loadAbortController?.abort()
})

/** 切换指定配置项的问号帮助悬浮框（点击同一项关闭，点击另一项互斥切换）。 */
function toggleHelp(path: string) {
  activeHelpPath.value = activeHelpPath.value === path ? null : path
}

/** 关闭当前展开的问号帮助悬浮框。 */
function closeHelp() {
  activeHelpPath.value = null
}

/** 读取指定模块字段的当前值。 */
function getFieldValue(section: SdkConfigSectionKey, field: string): boolean | number | null | undefined {
  const sectionObj = form.value[section] as unknown as Record<string, boolean | number | null | undefined>
  return sectionObj[field]
}

/** 更新布尔字段值。 */
function updateBooleanField(section: SdkConfigSectionKey, field: string, checked: boolean) {
  const sectionObj = form.value[section] as unknown as Record<string, boolean | number>
  sectionObj[field] = checked
}

/** 更新数值字段值。 */
function updateNumberField(section: SdkConfigSectionKey, field: string, rawValue: string, autoDefault: boolean) {
  const sectionObj = form.value[section] as unknown as Record<string, boolean | number | null>
  const parsed = rawValue.trim() === '' ? (autoDefault ? null : Number.NaN) : Number(rawValue)
  sectionObj[field] = parsed
}

/** 放弃当前未保存改动并恢复至最近一次服务端快照。 */
function discardChanges() {
  if (!savedSnapshot.value || submitting.value) return
  form.value = cloneConfig(savedSnapshot.value)
  feedbackMessage.value = null
  console.info('[SdkConfigView] 已放弃未保存的 SDK 配置改动', { appId: appId.value })
}

/** 只在发起操作的应用视图仍然有效时应用写入响应。 */
async function submitConfig(reset: boolean) {
  const targetAppId = appId.value
  const seq = loadSeq
  submitting.value = true
  feedbackMessage.value = null
  try {
    const saved = reset
      ? await sdkConfigApi.reset(targetAppId)
      : await sdkConfigApi.update(targetAppId, form.value)
    if (seq !== loadSeq || targetAppId !== appId.value) return
    const snapshot = cloneConfig(saved.config)
    form.value = cloneConfig(snapshot)
    savedSnapshot.value = snapshot
    version.value = saved.version
    customized.value = saved.customized
    updatedAt.value = saved.updatedAt
    canEdit.value = saved.canEdit
    feedbackKind.value = 'success'
    feedbackMessage.value = reset
      ? `已恢复默认配置（v${saved.version}）。客户端启动时拉取，拉取成功后的下一次冷启动回落到宿主本地配置；正在运行的客户端通常需要两次冷启动。`
      : `配置已保存并发布（v${saved.version}）。客户端启动时拉取，拉取成功后的下一次冷启动生效；正在运行的客户端通常需要两次冷启动。`
    console.info('[SdkConfigView] SDK 配置写入完成', { appId: targetAppId, version: saved.version, reset })
  } catch (err) {
    console.warn('[SdkConfigView] 写入 SDK 配置失败', { appId: targetAppId, reset, err })
    if (seq !== loadSeq || targetAppId !== appId.value) return
    feedbackKind.value = 'error'
    feedbackMessage.value = errorMessage(err)
  } finally {
    if (seq === loadSeq && targetAppId === appId.value) submitting.value = false
  }
}

/** 将测试预设填入当前应用的表单草稿，发布仍由保存处理。 */
function handleTestConfig() {
  if (!canEdit.value || loading.value || submitting.value) return
  form.value = createTestSdkConfig()
  feedbackKind.value = 'info'
  feedbackMessage.value = '已填入测试配置，尚未发布'
  console.info('[SdkConfigView] 已填入测试配置草稿', { appId: appId.value, version: version.value })
}

/** 校验并发布当前应用的表单。 */
async function handleSave() {
  if (!canEdit.value || loading.value || submitting.value) return
  if (hasValidationErrors.value) {
    feedbackKind.value = 'error'
    feedbackMessage.value = '请先修正标红的配置项错误后再保存发布'
    return
  }
  await submitConfig(false)
}

/** 恢复应用配置为默认态。 */
async function handleReset() {
  if (!canEdit.value || loading.value || submitting.value) return
  if (!window.confirm('确定恢复为默认配置吗？客户端拉取成功后的下一次冷启动将回落到宿主本地配置。')) {
    return
  }
  await submitConfig(true)
}
</script>

<template>
  <AppLayout :app-id="appId">
    <section class="sdk-config-page" :class="{ 'has-dirty-bar': isDirty }">
      <header class="page-header">
        <div>
          <h1>SDK 远程配置</h1>
          <p class="subtitle">
            应用级全局配置；客户端启动时后台拉取，拉取成功后的下一次冷启动生效。
            发布时正在运行的客户端通常需要两次冷启动。点击参数旁的
            <strong>?</strong> 可查看作用与建议取值范围。
          </p>
        </div>
        <div class="header-actions">
          <AppButton
            v-if="canEdit"
            type="button"
            class="btn-secondary"
            :disabled="loading || submitting"
            @click="handleReset"
          >
            恢复默认
          </AppButton>
          <AppButton
            v-if="canEdit"
            type="button"
            class="btn-secondary"
            :disabled="loading || submitting"
            @click="handleTestConfig"
          >
            测试配置
          </AppButton>
          <AppButton
            v-if="canEdit"
            type="button"
            variant="primary" class="btn-primary"
            :disabled="loading || submitting"
            @click="handleSave"
          >
            {{ submitting ? '保存中...' : '保存并发布' }}
          </AppButton>
        </div>
      </header>

      <div class="meta-bar">
        <AppBadge>当前版本：v{{ version }}</AppBadge>
        <AppBadge :tone="customized ? 'primary' : undefined">
          {{ customized ? '已自定义' : '默认态' }}
        </AppBadge>
        <AppBadge>最后更新：{{ formatTimestamp(updatedAt) }}</AppBadge>
        <AppBadge v-if="!loading && !canEdit" tone="warning">
          只读模式（仅所有者 / 管理员可编辑）
        </AppBadge>
      </div>

      <div v-if="feedbackMessage" class="feedback-banner" :class="`feedback-${feedbackKind}`" role="status">
        {{ feedbackMessage }}
      </div>

      <div v-if="loading" class="panel state-card">正在加载 SDK 配置...</div>
      <div v-else-if="loadError" class="panel state-card state-error">
        {{ loadError }}
      </div>

      <form v-else class="sections-grid" @submit.prevent="handleSave">
        <article
          v-for="section in SDK_CONFIG_SECTIONS"
          :key="section.key"
          class="panel config-card"
          :class="{ 'config-card-wide': section.key === 'jank' }"
        >
          <header class="card-header">
            <h2>{{ section.title }}</h2>
            <p>{{ section.subtitle }}</p>
          </header>

          <div class="field-list" :class="{ 'field-list-two-col': section.key === 'jank' }">
            <div v-for="meta in section.fields" :key="meta.path" class="field-row">
              <div class="field-label-wrap">
                <label :for="`field-${meta.path}`" class="field-label">
                  {{ meta.label }}
                </label>
                <HelpPopover
                  :field-id="meta.path"
                  :label="meta.label"
                  :description="meta.description"
                  :recommended-range="meta.recommendedRange"
                  :allowed-range-text="meta.allowedRangeText"
                  :default-value-text="meta.defaultValueText"
                  :open="activeHelpPath === meta.path"
                  @toggle="toggleHelp(meta.path)"
                  @close="closeHelp"
                />
              </div>

              <div class="field-control-wrap">
                <label v-if="meta.type === 'boolean'" class="switch-control" :class="{ 'is-disabled': !canEdit || submitting }">
                  <input
                    :id="`field-${meta.path}`"
                    type="checkbox"
                    role="switch"
                    class="switch-input"
                    :aria-checked="Boolean(getFieldValue(section.key, meta.field)) ? 'true' : 'false'"
                    :checked="Boolean(getFieldValue(section.key, meta.field))"
                    :disabled="!canEdit || submitting"
                    @change="updateBooleanField(section.key, meta.field, ($event.target as HTMLInputElement).checked)"
                  />
                  <span class="switch-track" aria-hidden="true"><span class="switch-thumb" /></span>
                  <span class="switch-state">{{ getFieldValue(section.key, meta.field) ? '开启' : '关闭' }}</span>
                </label>

                <div v-else class="number-input-stack">
                  <div class="number-input-group">
                    <input
                      :id="`field-${meta.path}`"
                      type="number"
                      class="number-input"
                      :class="{ 'is-invalid': Boolean(fieldErrors[meta.path]) }"
                      :value="Number.isNaN(getFieldValue(section.key, meta.field)) ? '' : (getFieldValue(section.key, meta.field) ?? '')"
                      :placeholder="meta.autoDefault ? '跟随客户端' : undefined"
                      :min="meta.min"
                      :max="meta.max"
                      :step="meta.step"
                      :disabled="!canEdit || submitting"
                      @input="updateNumberField(section.key, meta.field, ($event.target as HTMLInputElement).value, Boolean(meta.autoDefault))"
                    />
                    <span v-if="meta.unit" class="field-unit">{{ meta.unit }}</span>
                  </div>
                  <small v-if="durationHint(section.key, meta.field, meta.unit)" class="duration-hint">
                    {{ durationHint(section.key, meta.field, meta.unit) }}
                  </small>
                </div>

                <p v-if="fieldErrors[meta.path]" class="field-error" role="alert">
                  {{ fieldErrors[meta.path] }}
                </p>
              </div>
            </div>
          </div>
        </article>
      </form>

      <div v-if="isDirty" class="dirty-bar" role="region" aria-label="未保存的配置改动">
        <div class="dirty-bar-copy">
          <strong>存在未保存的配置改动</strong>
          <span>发布后客户端将在下一次冷启动生效</span>
        </div>
        <div class="dirty-bar-actions">
          <AppButton type="button" :disabled="submitting" @click="discardChanges">放弃改动</AppButton>
          <AppButton type="button" variant="primary" :disabled="submitting" @click="handleSave">
            {{ submitting ? '保存中...' : '保存并发布' }}
          </AppButton>
        </div>
      </div>
    </section>
  </AppLayout>
</template>

<style scoped>
.sdk-config-page {
  display: flex;
  flex-direction: column;
  gap: var(--space-16);
}

.sdk-config-page.has-dirty-bar {
  padding-bottom: var(--space-64);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: var(--space-10);
  margin-left: auto;
  flex-shrink: 0;
}

.meta-bar {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-8);
}


.feedback-banner {
  padding: var(--space-11) var(--space-14);
  border-radius: var(--radius-md);
  font-size: var(--font-size-13);
}

.feedback-info {
  background: var(--primary-soft);
  border: 1px solid var(--primary-border);
  color: var(--primary-dark);
}

.feedback-success {
  background: var(--success-soft);
  border: 1px solid var(--success-border);
  color: var(--success);
}

.feedback-error {
  background: var(--danger-soft);
  border: 1px solid var(--danger-border);
  color: var(--danger);
}

.state-card {
  padding: var(--space-28);
  color: var(--muted-strong);
}

.state-error {
  color: var(--danger);
  border-color: var(--danger-border);
  background: var(--danger-soft);
}

.sections-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-16);
  align-items: start;
}

.config-card {
  padding: var(--space-18) var(--space-20);
}

.config-card-wide {
  grid-column: 1 / -1;
}

.card-header {
  margin-bottom: var(--space-14);
  padding-bottom: var(--space-10);
  border-bottom: 1px solid var(--line);
}

.card-header h2 {
  margin: 0 0 var(--space-4);
  font-size: var(--font-size-15);
  color: var(--text-strong);
}

.card-header p {
  margin: 0;
  font-size: var(--font-size-12);
  color: var(--muted);
}

.field-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-12);
}

.field-list-two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-12) var(--space-28);
}

.field-row {
  --help-popover-width: 176px;
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-12);
}

.field-label-wrap {
  display: flex;
  flex: 1;
  align-items: center;
  justify-content: space-between;
  min-width: 0;
  min-height: var(--control-xs);
}

.field-label {
  font-size: var(--font-size-13);
  font-weight: 500;
  color: var(--text);
}

.field-control-wrap {
  display: flex;
  flex: 0 0 var(--help-popover-width);
  flex-direction: column;
  align-items: flex-end;
  min-width: 0;
}

.switch-control {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: var(--space-8);
  min-height: var(--control-xs);
  font-size: var(--font-size-12-5);
  color: var(--muted-strong);
  cursor: pointer;
  user-select: none;
}

.switch-control.is-disabled {
  cursor: not-allowed;
  opacity: 0.65;
}

.switch-input {
  position: absolute;
  opacity: 0;
  width: 36px;
  height: 20px;
  margin: 0;
  cursor: inherit;
}

.switch-track {
  position: relative;
  display: inline-flex;
  align-items: center;
  width: 36px;
  height: 20px;
  padding: var(--space-2);
  border-radius: var(--radius-999);
  background: var(--line-strong);
  transition: background-color 140ms ease;
}

.switch-thumb {
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  transition: transform 140ms ease;
}

.switch-input:checked + .switch-track {
  background: var(--primary);
}

.switch-input:checked + .switch-track .switch-thumb {
  transform: translateX(16px);
}

.switch-input:focus-visible + .switch-track {
  outline: 2px solid var(--primary);
  outline-offset: 2px;
}

.switch-state {
  min-width: 26px;
  font-weight: 600;
  color: var(--text);
}

.number-input-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--space-3);
}

.number-input-group {
  display: inline-flex;
  align-items: center;
  gap: var(--space-6);
}

.number-input {
  width: 128px;
  height: var(--control-xs);
  padding: 0 var(--space-8);
  font-size: var(--font-size-13);
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.number-input:disabled {
  background: var(--surface-muted);
  color: var(--muted);
}

.number-input.is-invalid {
  border-color: var(--danger);
}

.field-unit {
  font-size: var(--font-size-12);
  color: var(--muted);
  min-width: 24px;
}

.duration-hint {
  color: var(--muted);
  font-size: var(--font-size-11);
  line-height: var(--leading-1-3);
}

.field-error {
  margin: var(--space-4) 0 0;
  font-size: var(--font-size-12);
  color: var(--danger);
  text-align: right;
}

.dirty-bar {
  position: sticky;
  bottom: 16px;
  z-index: 15;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-16);
  padding: var(--space-12) var(--space-18);
  border: 1px solid var(--primary-border);
  border-radius: var(--radius-lg);
  background: var(--dirty-bar-bg);
  backdrop-filter: blur(8px);
  box-shadow: var(--shadow-md);
}

.dirty-bar-copy {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: var(--space-6) var(--space-12);
}

.dirty-bar-copy strong {
  color: var(--text-strong);
  font-size: var(--font-size-13);
}

.dirty-bar-copy span {
  color: var(--muted);
  font-size: var(--font-size-12);
}

.dirty-bar-actions {
  display: flex;
  align-items: center;
  gap: var(--space-10);
  flex-shrink: 0;
}

@media (max-width: 1040px) {
  .sections-grid,
  .field-list-two-col {
    grid-template-columns: 1fr;
  }
}
</style>
