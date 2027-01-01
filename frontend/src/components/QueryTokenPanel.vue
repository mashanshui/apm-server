<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import AppButton from './common/AppButton.vue'
import { onBeforeUnmount, ref, watch } from 'vue'
import AppSelect from './AppSelect.vue'
import CopyableValue from './CopyableValue.vue'
import { analysisApi } from '../api/analysisApi'
import { queryTokenApi } from '../api/queryTokenApi'
import { ApiError, errorMessage, isAbortError } from '../api/http'
import type { QueryTokenCreated, QueryTokenMetadata } from '../types/queryToken'
import { formatCalendarDateTime, formatTokenStatus } from '../utils/format'

/** 面板只在应用管理员页面挂载，服务端仍独立验证角色。 */
const props = defineProps<{ appId: string; canManage: boolean }>()
/** 列表只存不含完整凭据的管理元数据。 */
const items = ref<QueryTokenMetadata[]>([])
/** 当前零基页码。 */
const page = ref(0)
/** 服务端返回的总页数。 */
const totalPages = ref(0)
/** 列表请求状态。 */
const loading = ref(false)
/** 列表错误。 */
const listError = ref<string | null>(null)
/** 创建表单名称。 */
const name = ref('')
/** 用户选择的合法有效期。 */
const expiresInDays = ref<30 | 90 | 365>(90)
/** Token 有效期选项列表。 */
const expiryOptions = [
  { value: 30, label: '30 天' },
  { value: 90, label: '90 天' },
  { value: 365, label: '365 天' },
]
/** 创建请求状态。 */
const creating = ref(false)
/** 创建错误和结果不确定提示。 */
const createError = ref<string | null>(null)
/** 唯一一次完整凭据仅保留在本组件内。 */
const created = ref<QueryTokenCreated | null>(null)
/** 当前完整值的复制结果。 */
const copied = ref(false)
/** 复制失败提示。 */
const copyError = ref<string | null>(null)
/** 等待管理员确认的凭据 ID。 */
const confirmId = ref<string | null>(null)
/** 正在撤销的凭据 ID。 */
const revokingId = ref<string | null>(null)
/** 撤销错误。 */
const revokeError = ref<string | null>(null)
/** Crash 分析 Skill 下载进行中状态。 */
const downloadingSkill = ref(false)
/** Skill 下载成功后的配置引导提示。 */
const skillDownloadNotice = ref<string | null>(null)
/** Skill 下载失败错误信息。 */
const skillDownloadError = ref<string | null>(null)
/** 应用切换或认证失败时递增，拦截所有迟到响应。 */
let generation = 0
/** 同一应用内最新列表请求序号。 */
let listSequence = 0
/** 当前所有可取消的网络请求。 */
const controllers = new Set<AbortController>()

/** 清除完整值、取消旧请求并使之前的 Promise 结果失效。 */
function reset() {
  generation += 1
  listSequence += 1
  for (const controller of controllers) controller.abort()
  controllers.clear()
  items.value = []
  page.value = 0
  totalPages.value = 0
  loading.value = false
  listError.value = null
  name.value = ''
  expiresInDays.value = 90
  creating.value = false
  createError.value = null
  created.value = null
  copied.value = false
  copyError.value = null
  confirmId.value = null
  revokingId.value = null
  revokeError.value = null
  downloadingSkill.value = false
  skillDownloadNotice.value = null
  skillDownloadError.value = null
}

/** 当前应用及角色变化时只读取当前应用的列表。 */
watch(() => [props.appId, props.canManage] as const, () => {
  reset()
  if (props.canManage) void loadList(0)
}, { immediate: true })

/** Session 401 在 HTTP 客户端触发事件时立即清除敏感值。 */
function handleAuthExpired() { reset() }

window.addEventListener('apm:auth-expired', handleAuthExpired)
onBeforeUnmount(() => {
  window.removeEventListener('apm:auth-expired', handleAuthExpired)
  reset()
})

/** 加载指定页，旧页响应不能覆盖新页。 */
async function loadList(targetPage: number) {
  if (!props.canManage) return
  const currentGeneration = generation
  const currentSequence = ++listSequence
  const requestedAppId = props.appId
  const controller = new AbortController()
  controllers.add(controller)
  loading.value = true
  listError.value = null
  try {
    const result = await queryTokenApi.list(requestedAppId, targetPage, 20, controller.signal)
    if (currentGeneration !== generation || currentSequence !== listSequence || requestedAppId !== props.appId) return
    items.value = result.items
    page.value = result.page
    totalPages.value = result.totalPages
  } catch (error) {
    if (currentGeneration !== generation || currentSequence !== listSequence || isAbortError(error)) return
    listError.value = errorMessage(error)
  } finally {
    controllers.delete(controller)
    if (currentGeneration === generation && currentSequence === listSequence) loading.value = false
  }
}

/** 创建操作只发一次；网络断连时提示先刷新列表确认服务端结果。 */
async function create() {
  if (!props.canManage || creating.value) return
  const trimmedName = name.value.trim()
  if (!trimmedName || trimmedName.length > 100) {
    createError.value = '名称长度必须为 1 到 100 字符'
    return
  }
  const currentGeneration = generation
  const requestedAppId = props.appId
  const controller = new AbortController()
  controllers.add(controller)
  creating.value = true
  createError.value = null
  closeCreated()
  try {
    const result = await queryTokenApi.create(requestedAppId,
      { name: trimmedName, expiresInDays: expiresInDays.value }, controller.signal)
    if (currentGeneration !== generation || requestedAppId !== props.appId) return
    created.value = result
    name.value = ''
    void loadList(0)
  } catch (error) {
    if (currentGeneration !== generation || isAbortError(error)) return
    createError.value = error instanceof ApiError && error.status === 0
      ? '创建结果不确定。请先刷新列表，撤销无法找回完整值的 Token，再重新创建。'
      : errorMessage(error)
  } finally {
    controllers.delete(controller)
    if (currentGeneration === generation) creating.value = false
  }
}

/** 主动关闭后无法从列表重新读取完整值。 */
function closeCreated() {
  created.value = null
  copied.value = false
  copyError.value = null
}

/**
 * 复制 Token 成功后展示状态提示。
 */
function handleTokenCopied(): void {
  if (!created.value) return
  copyError.value = null
  copied.value = true
}

/**
 * 复制 Token 失败时保留页面上的纯文本 Token 供手动选择。
 */
function handleTokenCopyFailed(): void {
  copied.value = false
  copyError.value = '复制失败，请手动选择 Token'
}

/** 只在二次确认后撤销指定应用的指定 Token。 */
async function revoke(tokenId: string) {
  if (!props.canManage || revokingId.value) return
  const currentGeneration = generation
  const requestedAppId = props.appId
  const controller = new AbortController()
  controllers.add(controller)
  revokingId.value = tokenId
  revokeError.value = null
  try {
    await queryTokenApi.revoke(requestedAppId, tokenId, controller.signal)
    if (currentGeneration !== generation || requestedAppId !== props.appId) return
    confirmId.value = null
    void loadList(page.value)
  } catch (error) {
    if (currentGeneration !== generation || isAbortError(error)) return
    revokeError.value = errorMessage(error)
  } finally {
    controllers.delete(controller)
    if (currentGeneration === generation) revokingId.value = null
  }
}

/**
 * 计算当前浏览器访问的平台根地址（含部署前缀，去除末尾斜杠），供 Skill 配置预填。
 *
 * @returns 规范化后的平台根地址
 */
function resolveCurrentPlatformUrl(): string {
  /** 去除末尾斜杠的构建部署前缀。 */
  const basePath = (import.meta.env.BASE_URL || '/').replace(/\/+$/, '')
  return `${window.location.origin}${basePath === '/' ? '' : basePath}`
}

/**
 * 触发浏览器保存已拉取的二进制文件并及时释放临时对象地址。
 *
 * @param blob 待保存的二进制内容
 * @param fileName 建议保存文件名
 */
function triggerBrowserDownload(blob: Blob, fileName: string): void {
  /** 临时 Blob 对象地址。 */
  const objectUrl = URL.createObjectURL(blob)
  try {
    /** 临时下载锚点元素。 */
    const anchor = document.createElement('a')
    anchor.href = objectUrl
    anchor.download = fileName
    anchor.style.display = 'none'
    document.body.appendChild(anchor)
    anchor.click()
    document.body.removeChild(anchor)
  } finally {
    URL.revokeObjectURL(objectUrl)
  }
}

/**
 * 从后端受鉴权接口下载自动预填当前平台地址的 Crash 分析 Skill 安装包。
 */
async function downloadSkill(): Promise<void> {
  if (!props.canManage || downloadingSkill.value) return
  /** 绑定当前面板世代与请求取消信号。 */
  const currentGeneration = generation
  const requestedAppId = props.appId
  const controller = new AbortController()
  controllers.add(controller)
  downloadingSkill.value = true
  skillDownloadNotice.value = null
  skillDownloadError.value = null
  /** 当前浏览器访问的平台根地址。 */
  const platformUrl = resolveCurrentPlatformUrl()
  try {
    /** 拉取预填当前站点地址的 Skill 压缩包。 */
    const { blob, fileName } = await analysisApi.downloadCrashAnalyzeSkill(platformUrl, controller.signal)
    if (currentGeneration !== generation || requestedAppId !== props.appId) return
    triggerBrowserDownload(blob, fileName)
    skillDownloadNotice.value = `已开始下载 ${fileName}（已自动预填平台地址 ${platformUrl}）。解压到 AI Agent 技能目录后，请在 config.local.json 填入下方创建的 Agent Token，并将文件权限设为 600。`
    console.info('[QueryTokenPanel] Crash 分析 Skill 下载成功', { appId: requestedAppId, fileName, platformUrl })
  } catch (error) {
    if (currentGeneration !== generation || isAbortError(error)) return
    skillDownloadError.value = errorMessage(error)
    console.warn('[QueryTokenPanel] Crash 分析 Skill 下载失败', { appId: requestedAppId, message: skillDownloadError.value })
  } finally {
    controllers.delete(controller)
    if (currentGeneration === generation) downloadingSkill.value = false
  }
}

/** 展示服务端绝对时间，不改变到期判断。 */
function displayTime(value: string) { return formatCalendarDateTime(value) }
/** 根据 Token 状态返回对应语义徽章样式类。 */
function tokenStatusTone(status: string) {
  if (status === 'ACTIVE') return 'success'
  if (status === 'EXPIRED') return 'warning'
  return undefined
}
</script>

<template>
  <section v-if="canManage" class="panel query-token-panel" aria-label="应用 Agent Token">
    <div class="panel-header form-panel-header">
      <div><h2>应用 Agent Token</h2><p>MCP 查询只读。开启 AI分析后，已有和新建的有效 Token 均可读取本应用的崩溃证据与诊断信息，并提交报告。完整值仅在创建时显示。</p></div>
      <div class="query-token-header-actions">
        <AppButton type="button" class="query-token-skill-button" :disabled="downloadingSkill" @click="downloadSkill">
          <svg class="query-token-skill-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" aria-hidden="true">
            <path d="M8 2.5v7.2m0 0L5.2 6.9M8 9.7l2.8-2.8M2.8 11.8v1.2a.7.7 0 0 0 .7.7h9a.7.7 0 0 0 .7-.7v-1.2" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
          <span>{{ downloadingSkill ? '正在下载…' : '下载 Crash 分析 Skill' }}</span>
        </AppButton>
      </div>
    </div>
    <p v-if="skillDownloadNotice" class="notice notice-success query-token-download-feedback" role="status">{{ skillDownloadNotice }}</p>
    <p v-if="skillDownloadError" class="field-error query-token-download-feedback" role="alert">{{ skillDownloadError }}</p>
    <form class="query-token-create" @submit.prevent="create">
      <div class="field"><label for="query-token-name">名称</label><input id="query-token-name" v-model="name" maxlength="100" autocomplete="off" placeholder="例如：值班分析" :disabled="creating"></div>
      <div class="field"><label for="query-token-expiry">有效期</label><AppSelect id="query-token-expiry" :model-value="expiresInDays" :options="expiryOptions" aria-label="有效期" :disabled="creating" @update:model-value="expiresInDays = Number($event) as 30 | 90 | 365" /></div>
      <AppButton variant="primary" size="lg" type="submit" :disabled="creating">{{ creating ? '创建中…' : '创建 Token' }}</AppButton>
    </form>
    <p v-if="createError" class="field-error query-token-message" role="alert">{{ createError }}</p>
    <div v-if="created" class="query-token-result" role="status">
      <p>请立即复制并妥善保存。关闭后无法再次查看完整 Token。</p>
      <code class="query-token-secret">{{ created.token }}</code>
      <div class="query-token-actions"><CopyableValue button-only show-label variant="primary" label="Token" button-text="复制 Token" :value="created.token" :show-fallback="false" @copied="handleTokenCopied" @failed="handleTokenCopyFailed" /><AppButton type="button" @click="closeCreated">关闭结果</AppButton></div>
      <p v-if="copied" class="notice notice-success">已复制。</p><p v-if="copyError" class="field-error" role="alert">{{ copyError }}</p>
    </div>
    <div class="query-token-list">
      <div class="query-token-list-header"><h3>已创建的 Token</h3><AppButton type="button" :disabled="loading" @click="loadList(page)">刷新列表</AppButton></div>
      <p v-if="loading">正在加载 Token…</p>
      <p v-if="listError" class="field-error" role="alert">{{ listError }}</p>
      <p v-if="!loading && !listError && items.length === 0">暂无 Agent Token。</p>
      <div v-if="items.length" class="table-wrap"><table class="data-table"><thead><tr><th>名称</th><th>前缀</th><th>状态</th><th>到期时间</th><th>操作</th></tr></thead><tbody><tr v-for="item in items" :key="item.id"><td>{{ item.name }}</td><td><code>{{ item.displayPrefix }}…</code></td><td><AppBadge :tone="tokenStatusTone(item.status)">{{ formatTokenStatus(item.status) }}</AppBadge></td><td>{{ displayTime(item.expiresAt) }}</td><td><AppButton v-if="item.status === 'ACTIVE' && confirmId !== item.id" type="button" class="query-token-revoke-button" @click="confirmId = item.id">撤销</AppButton><span v-else-if="confirmId === item.id" class="query-token-actions"><AppButton variant="danger" type="button" :disabled="revokingId === item.id" @click="revoke(item.id)">确认撤销</AppButton><AppButton type="button" :disabled="revokingId === item.id" @click="confirmId = null">取消</AppButton></span></td></tr></tbody></table></div>
      <p v-if="revokeError" class="field-error" role="alert">{{ revokeError }}</p>
      <div v-if="totalPages > 1" class="query-token-pagination"><AppButton type="button" :disabled="loading || page <= 0" @click="loadList(page - 1)">上一页</AppButton><span>第 {{ page + 1 }} / {{ totalPages }} 页</span><AppButton type="button" :disabled="loading || page + 1 >= totalPages" @click="loadList(page + 1)">下一页</AppButton></div>
    </div>
  </section>
</template>
