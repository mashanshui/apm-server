<script setup lang="ts">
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

/** 当前路由实例。 */
const route = useRoute()
/** 当前应用 ID。 */
const appId = computed(() => String(route.params.appId))

/** 表单正在编辑的 SDK 配置载荷。 */
const form = ref<SdkRemoteConfigPayload>(createDefaultSdkConfig())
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

/** 深拷贝配置对象，避免响应式引用共享。 */
function cloneConfig(source: SdkRemoteConfigPayload): SdkRemoteConfigPayload {
  return JSON.parse(JSON.stringify(source)) as SdkRemoteConfigPayload
}

/** 格式化更新时间供顶部元信息栏展示。 */
function formatTimestamp(iso: string | null): string {
  if (!iso) return '尚未自定义'
  const date = new Date(iso)
  return Number.isNaN(date.getTime()) ? iso : date.toLocaleString('zh-CN', { hour12: false })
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
  loadError.value = null
  feedbackMessage.value = null
  activeHelpPath.value = null

  try {
    const view = await sdkConfigApi.get(targetAppId, controller.signal)
    if (seq !== loadSeq || targetAppId !== appId.value) return
    form.value = cloneConfig(view.config)
    version.value = view.version
    customized.value = view.customized
    updatedAt.value = view.updatedAt
    canEdit.value = view.canEdit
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

/** 只在发起操作的应用视图仍然有效时应用写入响应。 */
async function submitConfig(reset: boolean) {
  /** 保存目标和读取代次，用于识别切换应用、切回及页面卸载。 */
  const targetAppId = appId.value
  /** 发起写入时所属的加载代次。 */
  const seq = loadSeq
  submitting.value = true
  feedbackMessage.value = null
  try {
    /** 由服务端返回的已发布版本或重置后的快照。 */
    const saved = reset
      ? await sdkConfigApi.reset(targetAppId)
      : await sdkConfigApi.update(targetAppId, form.value)
    if (seq !== loadSeq || targetAppId !== appId.value) return
    form.value = cloneConfig(saved.config)
    version.value = saved.version
    customized.value = saved.customized
    updatedAt.value = saved.updatedAt
    canEdit.value = saved.canEdit
    feedbackKind.value = 'success'
    feedbackMessage.value = reset
      ? `已恢复默认配置（v${saved.version}）。客户端启动时拉取，拉取成功后的下一次冷启动回落到宿主本地配置；正在运行的客户端通常需要两次冷启动。`
      : `配置已保存并发布（v${saved.version}）。客户端启动时拉取，拉取成功后的下一次冷启动生效；正在运行的客户端通常需要两次冷启动。`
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
    <section class="sdk-config-page">
      <header class="page-header">
        <div>
          <h1>SDK 远程配置</h1>
          <p class="page-subtitle">
            应用级全局配置；客户端启动时后台拉取，拉取成功后的下一次冷启动生效。
            发布时正在运行的客户端通常需要两次冷启动。点击参数旁的
            <strong>?</strong> 可查看作用与建议取值范围。
          </p>
        </div>
        <div class="header-actions">
          <button
            v-if="canEdit"
            type="button"
            class="btn-secondary"
            :disabled="loading || submitting"
            @click="handleReset"
          >
            恢复默认
          </button>
          <button
            v-if="canEdit"
            type="button"
            class="btn-secondary"
            :disabled="loading || submitting"
            @click="handleTestConfig"
          >
            测试配置
          </button>
          <button
            v-if="canEdit"
            type="button"
            class="btn-primary"
            :disabled="loading || submitting"
            @click="handleSave"
          >
            {{ submitting ? '保存中...' : '保存并发布' }}
          </button>
        </div>
      </header>

      <div class="meta-bar">
        <span class="meta-chip">当前版本：v{{ version }}</span>
        <span class="meta-chip" :class="customized ? 'meta-chip-custom' : 'meta-chip-default'">
          {{ customized ? '已自定义' : '默认态' }}
        </span>
        <span class="meta-chip">最后更新：{{ formatTimestamp(updatedAt) }}</span>
        <span v-if="!loading && !canEdit" class="meta-chip meta-chip-readonly">
          只读模式（仅 Owner / Admin 可编辑）
        </span>
      </div>

      <div v-if="feedbackMessage" class="feedback-banner" :class="`feedback-${feedbackKind}`" role="status">
        {{ feedbackMessage }}
      </div>

      <div v-if="loading" class="state-card">正在加载 SDK 配置...</div>
      <div v-else-if="loadError" class="state-card state-error">
        {{ loadError }}
      </div>

      <form v-else class="sections-grid" @submit.prevent="handleSave">
        <article v-for="section in SDK_CONFIG_SECTIONS" :key="section.key" class="config-card">
          <header class="card-header">
            <h2>{{ section.title }}</h2>
            <p>{{ section.subtitle }}</p>
          </header>

          <div class="field-list">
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
                <label v-if="meta.type === 'boolean'" class="switch-control">
                  <input
                    :id="`field-${meta.path}`"
                    type="checkbox"
                    :checked="Boolean(getFieldValue(section.key, meta.field))"
                    :disabled="!canEdit || submitting"
                    @change="updateBooleanField(section.key, meta.field, ($event.target as HTMLInputElement).checked)"
                  />
                  <span>{{ getFieldValue(section.key, meta.field) ? '开启' : '关闭' }}</span>
                </label>

                <div v-else class="number-input-group">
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

                <p v-if="fieldErrors[meta.path]" class="field-error" role="alert">
                  {{ fieldErrors[meta.path] }}
                </p>
              </div>
            </div>
          </div>
        </article>
      </form>
    </section>
  </AppLayout>
</template>

<style scoped>
.sdk-config-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
}

.page-header h1 {
  margin: 0 0 6px;
  font-size: 24px;
  color: #0f172a;
}

.page-subtitle {
  margin: 0;
  color: #475569;
  font-size: 14px;
}

.header-actions {
  display: flex;
  gap: 10px;
}

.btn-primary,
.btn-secondary {
  padding: 9px 16px;
  border-radius: 8px;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
}

.btn-primary {
  border: 1px solid #0f172a;
  background: #0f172a;
  color: #ffffff;
}

.btn-primary:disabled,
.btn-secondary:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.btn-secondary {
  border: 1px solid #cbd5e1;
  background: #ffffff;
  color: #1e293b;
}

.meta-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.meta-chip {
  padding: 5px 10px;
  border-radius: 999px;
  background: #f1f5f9;
  color: #334155;
  font-size: 12px;
  font-weight: 500;
}

.meta-chip-custom {
  background: #dbeafe;
  color: #1d4ed8;
}

.meta-chip-default {
  background: #e2e8f0;
  color: #475569;
}

.meta-chip-readonly {
  background: #fef3c7;
  color: #92400e;
}

.feedback-banner {
  padding: 12px 14px;
  border-radius: 8px;
  font-size: 14px;
}

.feedback-info {
  background: #eff6ff;
  border: 1px solid #bfdbfe;
  color: #1e40af;
}

.feedback-success {
  background: #ecfdf5;
  border: 1px solid #a7f3d0;
  color: #065f46;
}

.feedback-error {
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #991b1b;
}

.state-card {
  padding: 28px;
  border-radius: 12px;
  background: #ffffff;
  border: 1px solid #e2e8f0;
  color: #475569;
}

.state-error {
  color: #b91c1c;
  border-color: #fecaca;
  background: #fef2f2;
}

.sections-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(420px, 1fr));
  gap: 16px;
}

.config-card {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 12px;
  padding: 18px 20px;
}

.card-header {
  margin-bottom: 14px;
  padding-bottom: 10px;
  border-bottom: 1px solid #f1f5f9;
}

.card-header h2 {
  margin: 0 0 4px;
  font-size: 16px;
  color: #0f172a;
}

.card-header p {
  margin: 0;
  font-size: 12px;
  color: #64748b;
}

.field-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.field-row {
  /* 固定控件列宽，长校验消息也不会移动相邻的问号。 */
  --help-popover-width: 170px;
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
}

.field-label-wrap {
  display: flex;
  flex: 1;
  align-items: center;
  justify-content: space-between;
  min-width: 0;
  min-height: 32px;
}

.field-label {
  font-size: 13px;
  font-weight: 500;
  color: #1e293b;
}

.field-control-wrap {
  display: flex;
  flex: 0 0 var(--help-popover-width);
  flex-direction: column;
  align-items: flex-end;
  min-width: 0;
}

.switch-control {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-height: 32px;
  font-size: 13px;
  color: #334155;
  cursor: pointer;
}

.number-input-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.number-input {
  width: 128px;
  padding: 6px 8px;
  border: 1px solid #cbd5e1;
  border-radius: 6px;
  font-size: 13px;
  text-align: right;
  color: #0f172a;
  background: #ffffff;
}

.number-input:disabled {
  background: #f8fafc;
  color: #64748b;
}

.number-input.is-invalid {
  border-color: #dc2626;
}

.field-unit {
  font-size: 12px;
  color: #64748b;
  min-width: 22px;
}

.field-error {
  margin: 4px 0 0;
  font-size: 12px;
  color: #dc2626;
  text-align: right;
}

</style>
