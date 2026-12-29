<script setup lang="ts">
import AppButton from './common/AppButton.vue'
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import StatusMessage from './StatusMessage.vue'
import { ApiError, errorMessage } from '../api/http'
import { symbolApi } from '../api/symbolApi'
import type { NativeExpected, NativeSnapshot, SymbolFileMetadata } from '../types/symbol'
import { formatSymbolBytes } from '../utils/symbolFormat'

/** 上传成功后通知父级刷新列表与进度的数据载荷。 */
export interface SymbolUploadCompleted {
  /** 本次上传的符号类型。 */
  type: 'MAPPING' | 'NATIVE_SO'
  /** 上传归属的应用版本。 */
  appVersion: string
  /** 面向用户的安全结果提示。 */
  message: string
}

const props = withDefaults(defineProps<{
  /** 是否打开模态弹窗。 */
  open: boolean
  /** 当前应用标识。 */
  appId: string
  /** 当前用户是否具备上传与替换权限。 */
  canEdit: boolean
  /** 打开弹窗时的初始符号类型。 */
  initialType?: 'MAPPING' | 'NATIVE_SO'
  /** 打开弹窗时的预填应用版本。 */
  initialAppVersion?: string
  /** 是否锁定应用版本（单版本详情页使用）。 */
  lockAppVersion?: boolean
  /** 打开弹窗时的预填构建标识（仅 mapping）。 */
  initialBuildId?: string
  /** 来自崩溃详情的目标 ABI。 */
  targetAbi?: string
  /** 来自崩溃详情的目标 ELF Build ID。 */
  targetElfBuildId?: string
}>(), {
  initialType: 'MAPPING',
  initialAppVersion: '',
  lockAppVersion: false,
  initialBuildId: '',
  targetAbi: undefined,
  targetElfBuildId: undefined,
})

const emit = defineEmits<{
  /** 用户关闭或取消弹窗。 */
  close: []
  /** 上传或冲突替换提交成功。 */
  uploaded: [payload: SymbolUploadCompleted]
}>()

/** 原生 dialog 引用，提供焦点约束与 Escape 关闭。 */
const dialogRef = ref<HTMLDialogElement | null>(null)
/** 文件输入框引用，关闭或重置时同步清空。 */
const fileInputRef = ref<HTMLInputElement | null>(null)
/** 当前上传类型。 */
const symbolType = ref<'MAPPING' | 'NATIVE_SO'>('MAPPING')
/** 目标应用版本。 */
const appVersion = ref('')
/** mapping 可选构建标识。 */
const buildId = ref('')
/** 待上传文件。 */
const selectedFile = ref<File | null>(null)
/** 是否正在上传或校验。 */
const uploading = ref(false)
/** 弹窗内安全错误提示。 */
const error = ref<string | null>(null)
/** mapping 冲突时服务端返回的当前活动记录。 */
const conflict = ref<SymbolFileMetadata | null>(null)
/** mapping 冲突待替换文件。 */
const conflictFile = ref<File | null>(null)
/** 浏览器计算的新 mapping 文件 SHA-256。 */
const conflictFileSha256 = ref<string | null>(null)
/** SO 批次冲突时服务端返回的完整候选快照。 */
const nativeConflict = ref<NativeSnapshot[] | null>(null)
/** SO 批次冲突待重传 ZIP。 */
const nativeConflictFile = ref<File | null>(null)
/** 当前在途上传请求控制器。 */
let uploadController: AbortController | null = null

/** 清理表单文件、冲突快照与错误提示。 */
function clearFormState() {
  uploadController?.abort()
  uploadController = null
  uploading.value = false
  error.value = null
  conflict.value = null
  conflictFile.value = null
  conflictFileSha256.value = null
  nativeConflict.value = null
  nativeConflictFile.value = null
  selectedFile.value = null
  if (fileInputRef.value) fileInputRef.value.value = ''
}

/** 按外部预填参数初始化弹窗表单。 */
function initializeForm() {
  clearFormState()
  symbolType.value = props.initialType
  appVersion.value = props.initialAppVersion
  buildId.value = props.initialType === 'MAPPING' ? props.initialBuildId : ''
}

/** 切换上传类型时清空前一种类型的文件、构建与冲突快照。 */
function switchType(nextType: 'MAPPING' | 'NATIVE_SO') {
  if (uploading.value || conflict.value || nativeConflict.value || symbolType.value === nextType) return
  symbolType.value = nextType
  selectedFile.value = null
  buildId.value = nextType === 'MAPPING' ? props.initialBuildId : ''
  error.value = null
  if (fileInputRef.value) fileInputRef.value.value = ''
}

/** 记录用户选择的符号文件。 */
function selectFile(event: Event) {
  const input = event.target as HTMLInputElement
  selectedFile.value = input.files?.[0] ?? null
  error.value = null
}

/** 从 mapping 冲突错误载荷提取服务端当前活动元数据。 */
function currentMetadataFromError(requestError: unknown): SymbolFileMetadata | null {
  if (!(requestError instanceof ApiError) || !Array.isArray(requestError.details)) return null
  const value = requestError.details[0] as Partial<SymbolFileMetadata> | undefined
  if (!value || typeof value.symbolId !== 'string' || (value.buildId !== null && typeof value.buildId !== 'string')
    || typeof value.revision !== 'number' || typeof value.sha256 !== 'string') return null
  return value as SymbolFileMetadata
}

/** 在浏览器内计算新文件 SHA-256，以便替换前核对摘要。 */
async function sha256(file: File): Promise<string> {
  const digest = await window.crypto.subtle.digest('SHA-256', await file.arrayBuffer())
  return Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('')
}

/** 请求关闭弹窗；上传进行中禁止中途关闭。 */
function requestClose() {
  if (uploading.value) return
  clearFormState()
  emit('close')
}

/** 提交 mapping 首次上传或委托 SO 批次上传。 */
async function submitUpload() {
  if (symbolType.value === 'NATIVE_SO') {
    await submitNative()
    return
  }
  const uploadFile = selectedFile.value
  if (!props.canEdit || uploading.value || !appVersion.value || !uploadFile) return
  const requestedAppId = props.appId
  const targetVersion = appVersion.value
  const operation = new AbortController()
  uploadController = operation
  uploading.value = true
  error.value = null
  try {
    await symbolApi.upload(requestedAppId, targetVersion, buildId.value || null, uploadFile, operation.signal)
    if (operation.signal.aborted || requestedAppId !== props.appId) return
    console.info('[SymbolUploadDialog] mapping 上传成功', { appId: requestedAppId, appVersion: targetVersion })
    clearFormState()
    emit('uploaded', {
      type: 'MAPPING',
      appVersion: targetVersion,
      message: 'mapping 上传成功，后台任务已登记；还原完成情况请查看版本进度。已有成功结果保持固定。',
    })
  } catch (requestError) {
    if (operation.signal.aborted || requestedAppId !== props.appId) return
    if (requestError instanceof ApiError && requestError.code === 'SYMBOL_CONFLICT') {
      conflict.value = currentMetadataFromError(requestError)
      conflictFile.value = uploadFile
      conflictFileSha256.value = null
      if (!conflict.value) {
        error.value = '该构建已有不同 mapping，请刷新列表后重试。'
      } else {
        try {
          const incomingSha256 = await sha256(uploadFile)
          if (!operation.signal.aborted && requestedAppId === props.appId) {
            conflictFileSha256.value = incomingSha256
          }
        } catch {
          if (!operation.signal.aborted && requestedAppId === props.appId) {
            console.warn('[SymbolUploadDialog] 新文件 SHA-256 计算失败，已阻止替换')
          }
        }
      }
    } else {
      console.warn('[SymbolUploadDialog] mapping 上传失败', { appId: requestedAppId })
      error.value = errorMessage(requestError)
    }
  } finally {
    if (uploadController === operation) {
      uploadController = null
      uploading.value = false
    }
  }
}

/** 管理员核对新旧摘要后执行条件替换。 */
async function confirmReplace() {
  const currentConflict = conflict.value
  const replacementFile = conflictFile.value
  if (!props.canEdit || !currentConflict || !replacementFile || !conflictFileSha256.value || uploading.value) return
  if (!window.confirm(`确认替换 ${currentConflict.appVersion} / ${currentConflict.buildId ?? '版本默认'} 的 mapping？待处理与失败 Crash 将在后台选择适用文件；已有成功结果保持固定，卡顿只影响后续上传。`)) return
  const requestedAppId = props.appId
  const targetVersion = currentConflict.appVersion ?? appVersion.value
  const operation = new AbortController()
  uploadController = operation
  uploading.value = true
  error.value = null
  try {
    await symbolApi.replace(requestedAppId, currentConflict.symbolId, currentConflict.revision, replacementFile, operation.signal)
    if (operation.signal.aborted || requestedAppId !== props.appId) return
    console.info('[SymbolUploadDialog] mapping 替换成功', { appId: requestedAppId, appVersion: targetVersion })
    clearFormState()
    emit('uploaded', {
      type: 'MAPPING',
      appVersion: targetVersion,
      message: 'mapping 已替换并登记后台任务；已有成功结果保持固定。',
    })
  } catch (requestError) {
    if (operation.signal.aborted || requestedAppId !== props.appId) return
    console.warn('[SymbolUploadDialog] mapping 替换失败', { appId: requestedAppId })
    error.value = requestError instanceof ApiError && requestError.code === 'SYMBOL_VERSION_CONFLICT'
      ? '符号表版本已变化，请刷新列表后重新确认。'
      : errorMessage(requestError)
  } finally {
    if (uploadController === operation) {
      uploadController = null
      uploading.value = false
    }
  }
}

/** 提交 SO ZIP 批次上传或完整快照确认。 */
async function submitNative(expected?: NativeExpected[]) {
  const file = expected ? nativeConflictFile.value : selectedFile.value
  if (!props.canEdit || uploading.value || !appVersion.value || !file) return
  if (expected && !window.confirm('确认整批模块及各项新旧 SHA-256？任一身份变化都会使整批失败。')) return
  const requestedAppId = props.appId
  const targetVersion = appVersion.value
  const operation = new AbortController()
  uploadController = operation
  uploading.value = true
  error.value = null
  try {
    const result = await symbolApi.uploadNative(
      requestedAppId,
      targetVersion,
      file,
      { abi: props.targetAbi, elfBuildId: props.targetElfBuildId },
      expected,
      operation.signal,
    )
    if (operation.signal.aborted || requestedAppId !== props.appId) return
    console.info('[SymbolUploadDialog] SO 批次上传成功', {
      appId: requestedAppId,
      appVersion: targetVersion,
      createdCount: result.createdCount,
      replacedCount: result.replacedCount,
      unchangedCount: result.unchangedCount,
    })
    clearFormState()
    emit('uploaded', {
      type: 'NATIVE_SO',
      appVersion: targetVersion,
      message: `SO 文件已保存：新建 ${result.createdCount}，替换 ${result.replacedCount}，相同 ${result.unchangedCount}。后台工作已登记。`,
    })
  } catch (failure) {
    if (operation.signal.aborted || requestedAppId !== props.appId) return
    if (failure instanceof ApiError && failure.code === 'SYMBOL_BATCH_CONFLICT' && Array.isArray(failure.details)) {
      nativeConflict.value = failure.details as NativeSnapshot[]
      nativeConflictFile.value = file
    } else {
      console.warn('[SymbolUploadDialog] SO 批次上传失败', { appId: requestedAppId })
      error.value = errorMessage(failure)
    }
  } finally {
    if (uploadController === operation) {
      uploadController = null
      uploading.value = false
    }
  }
}

/** 确认服务端返回的整批 SO 快照（包含预期不存在项）。 */
function confirmNative() {
  if (!nativeConflict.value) return
  void submitNative(nativeConflict.value.map(item => ({
    abi: item.abi,
    elfBuildId: item.elfBuildId,
    symbolId: item.current?.symbolId ?? null,
    revision: item.current?.revision ?? null,
  })))
}

/** 同步原生模态框打开与关闭状态。 */
watch(() => props.open, async open => {
  if (open) initializeForm()
  else clearFormState()
  await nextTick()
  if (open !== props.open || !dialogRef.value) return
  if (open && !dialogRef.value.open) dialogRef.value.showModal()
  else if (!open && dialogRef.value.open) dialogRef.value.close()
}, { immediate: true })

/** 权限失效或应用切换时立即中止上传并关闭弹窗。 */
watch([() => props.canEdit, () => props.appId], ([allowed]) => {
  if (!allowed) {
    clearFormState()
    if (dialogRef.value?.open) dialogRef.value.close()
  }
})

/** 认证过期广播时立即中止上传与清理冲突快照。 */
function handleAuthExpired() {
  clearFormState()
  if (dialogRef.value?.open) dialogRef.value.close()
  emit('close')
}

window.addEventListener('apm:auth-expired', handleAuthExpired)

onBeforeUnmount(() => {
  window.removeEventListener('apm:auth-expired', handleAuthExpired)
  clearFormState()
})
</script>

<template>
  <dialog v-if="canEdit" ref="dialogRef" class="symbol-upload-dialog" aria-labelledby="symbol-upload-title" @cancel.prevent="requestClose">
    <header class="symbol-dialog-header">
      <div>
        <span class="symbol-dialog-kind">{{ symbolType === 'MAPPING' ? 'JVM MAPPING' : 'NATIVE SO' }}</span>
        <h2 id="symbol-upload-title">{{ symbolType === 'MAPPING' ? '上传 mapping 符号表' : '上传 SO 符号表' }}</h2>
      </div>
      <button class="symbol-dialog-close" type="button" aria-label="关闭上传弹窗" :disabled="uploading" @click="requestClose">×</button>
    </header>
    <div class="symbol-dialog-body">
      <div class="symbol-upload-type-switch" role="tablist" aria-label="选择上传符号类型">
        <button
          id="symbol-upload-type-MAPPING"
          type="button"
          role="tab"
          :aria-selected="symbolType === 'MAPPING'"
          :disabled="uploading || !!conflict || !!nativeConflict"
          @click="switchType('MAPPING')"
        >mapping 符号表</button>
        <button
          id="symbol-upload-type-NATIVE_SO"
          type="button"
          role="tab"
          :aria-selected="symbolType === 'NATIVE_SO'"
          :disabled="uploading || !!conflict || !!nativeConflict"
          @click="switchType('NATIVE_SO')"
        >SO 符号表</button>
      </div>
      <StatusMessage v-if="error" kind="error" :message="error" />
      <section class="symbol-upload-panel">
        <p class="symbol-dialog-description">
          {{ symbolType === 'MAPPING'
            ? '填写应用版本并上传文本 mapping。构建标识留空时，登记为此版本默认文件。'
            : '可直接上传 native-debug-symbols.zip，或包含 .so、.so.sym、.so.dbg 的 ZIP；服务端按文件内容识别架构和完整 ELF Build ID。' }}
        </p>
        <form class="symbol-upload-form" @submit.prevent="submitUpload">
          <div class="symbol-upload-fields">
            <div class="field">
              <label for="symbol-app-version">应用版本 <span class="symbol-required">*</span></label>
              <input
                id="symbol-app-version"
                v-model="appVersion"
                maxlength="128"
                required
                :readonly="lockAppVersion"
                :disabled="uploading || !!conflict || !!nativeConflict"
                placeholder="与事件 appVersion 完全一致"
              >
            </div>
            <div v-if="symbolType === 'MAPPING'" class="field">
              <label for="symbol-build-id">buildId <span class="symbol-optional">选填</span></label>
              <input
                id="symbol-build-id"
                v-model="buildId"
                maxlength="256"
                :disabled="uploading || !!conflict"
                placeholder="留空使用版本默认"
              >
              <small>{{ buildId ? '构建专用 mapping，仅用于此构建。' : '此版本默认 mapping；专用登记不存在时使用。' }}</small>
            </div>
          </div>
          <p v-if="symbolType === 'NATIVE_SO' && targetAbi && targetElfBuildId" class="symbol-target">
            目标模块：<strong>{{ targetAbi }}</strong>
            <code>{{ targetElfBuildId }}</code>
          </p>
          <div class="field symbol-file-field">
            <label for="symbol-file">{{ symbolType === 'MAPPING' ? 'mapping 文件' : 'SO ZIP' }} <span class="symbol-required">*</span></label>
            <div class="symbol-file-picker">
              <svg width="28" height="28" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <path d="M12 15V3m-4 4 4-4 4 4M4 14v6h16v-6" />
              </svg>
              <strong>{{ selectedFile ? selectedFile.name : '点击选择符号文件' }}</strong>
              <span>{{ selectedFile ? formatSymbolBytes(selectedFile.size) : symbolType === 'MAPPING' ? '支持 .txt，最大 32 MiB' : '支持 .zip，最大 256 MiB' }}</span>
              <input
                id="symbol-file"
                ref="fileInputRef"
                :key="symbolType"
                type="file"
                :accept="symbolType === 'MAPPING' ? '.txt,text/plain' : '.zip,application/zip'"
                required
                :disabled="uploading || !!conflict || !!nativeConflict"
                @change="selectFile"
              >
            </div>
          </div>
          <div v-if="uploading" class="symbol-upload-progress" role="progressbar" aria-label="符号文件校验与上传进度" aria-valuetext="正在校验并上传">
            <span>正在校验并上传，请稍候。校验完成前无法报告准确百分比。</span>
          </div>
          <p class="symbol-upload-hint">
            {{ symbolType === 'MAPPING'
              ? '已有不同内容时，会展示新旧摘要并请你确认。保存成功后会登记版本工作。'
              : '请上传与崩溃版本对应的符号文件。仅有函数符号时无法显示源码行号，建议优先上传包含调试信息的文件。首次还原成功后，替换符号文件不会补充该帧行号。冲突时需确认整批；上传成功仅表示文件和工作已登记。' }}
          </p>
          <div v-if="!conflict && !nativeConflict" class="symbol-dialog-actions">
            <AppButton type="button" :disabled="uploading" @click="requestClose">取消</AppButton>
            <AppButton variant="primary" type="submit" :disabled="uploading || !appVersion || !selectedFile">
              {{ uploading ? '校验并上传中…' : symbolType === 'MAPPING' ? '上传 mapping' : '上传 SO ZIP' }}
            </AppButton>
          </div>
        </form>
      </section>

      <section v-if="nativeConflict" class="panel detail-card symbol-native-conflict" role="alert">
        <h2>确认整批 SO</h2>
        <p>以下全部身份将一起提交；任一预期变化都会拒绝整批。</p>
        <div v-for="entry in nativeConflict" :key="entry.abi + entry.elfBuildId" class="meta-item">
          <strong>{{ entry.abi }} · {{ entry.elfBuildId }}</strong>
          <p>{{ entry.current ? `替换或保持文件修订号 ${entry.current.revision}` : '新建（预期不存在）' }}</p>
          <p>当前 SHA-256：{{ entry.current?.sha256 ?? '无' }}</p>
          <p>传入 SHA-256：{{ entry.incomingSha256 }}</p>
        </div>
        <div class="symbol-dialog-actions">
          <AppButton type="button" :disabled="uploading" @click="nativeConflict = null; nativeConflictFile = null">取消</AppButton>
          <AppButton variant="primary" type="button" :disabled="uploading" @click="confirmNative">确认整批</AppButton>
        </div>
      </section>

      <section v-if="conflict" class="panel symbol-conflict-panel" role="alert">
        <div class="panel-header">
          <div>
            <h2>检测到不同 mapping</h2>
            <p>请确认是否替换当前版本。确认前不会覆盖服务器文件。</p>
          </div>
        </div>
        <dl class="meta-grid">
          <div class="meta-item"><dt>应用版本 / 范围</dt><dd>{{ conflict.appVersion }} / {{ conflict.buildId ?? '版本默认' }}</dd></div>
          <div class="meta-item"><dt>当前版本</dt><dd>revision {{ conflict.revision }}</dd></div>
          <div class="meta-item"><dt>当前 SHA-256</dt><dd><code>{{ conflict.sha256 }}</code></dd></div>
          <div class="meta-item"><dt>新文件</dt><dd>{{ conflictFile?.name }} · {{ formatSymbolBytes(conflictFile?.size ?? 0) }}</dd></div>
          <div class="meta-item"><dt>新 SHA-256</dt><dd><code v-if="conflictFileSha256">{{ conflictFileSha256 }}</code><span v-else-if="uploading">正在计算…</span><span v-else class="field-error">计算失败，已阻止替换。请取消后在支持 SHA-256 的安全页面重试。</span></dd></div>
        </dl>
        <div class="symbol-dialog-actions">
          <AppButton type="button" :disabled="uploading" @click="conflict = null; conflictFile = null">取消</AppButton>
          <AppButton variant="primary" type="button" :disabled="uploading || !conflictFileSha256" @click="confirmReplace">确认替换</AppButton>
        </div>
      </section>
    </div>
  </dialog>
</template>

<style scoped>
.symbol-upload-dialog { width: min(640px, calc(100vw - 48px)); max-height: calc(100vh - 64px); padding: 0; border: 1px solid var(--line); border-radius: var(--radius-14); box-shadow: var(--shadow-upload); color: var(--text); background: var(--surface); }
.symbol-upload-dialog::backdrop { background: var(--upload-mask); backdrop-filter: blur(3px); }
.symbol-dialog-header { position: sticky; top: 0; z-index: 1; display: flex; justify-content: space-between; align-items: center; padding: var(--space-22) var(--space-26); background: var(--surface); border-bottom: 1px solid var(--line); }
.symbol-dialog-kind { color: var(--muted); font-size: var(--font-size-10); font-weight: 700; letter-spacing: .1em; }
.symbol-dialog-header h2 { margin: var(--space-6) 0 0; font-size: var(--font-size-19); }
.symbol-dialog-close { border: 0; background: var(--upload-close); width: 30px; height: 30px; border-radius: var(--radius-sm); font-size: var(--font-size-22); color: var(--muted); cursor: pointer; }
.symbol-dialog-close:disabled { cursor: wait; opacity: .5; }
.symbol-dialog-body { padding: var(--space-20) var(--space-26) 0; }
.symbol-upload-type-switch { display: inline-flex; gap: var(--space-4); padding: var(--space-4); margin-bottom: var(--space-18); border-radius: var(--radius-md); background: var(--upload-switch); }
.symbol-upload-type-switch button { border: 0; background: transparent; padding: var(--space-7) var(--space-14); border-radius: var(--radius-sm); font: inherit; font-size: var(--font-size-13); font-weight: 600; color: var(--muted-strong); cursor: pointer; }
.symbol-upload-type-switch button[aria-selected="true"] { background: var(--surface); color: var(--primary); box-shadow: var(--shadow-upload-switch); }
.symbol-upload-type-switch button:disabled { opacity: .6; cursor: not-allowed; }
.symbol-dialog-description { margin: 0 0 var(--space-18); color: var(--muted-strong); font-size: var(--font-size-12); line-height: var(--leading-1-7); }
.symbol-upload-panel { margin: 0; overflow: visible; }
.symbol-upload-form { padding-top: 0; }
.symbol-upload-fields { display: grid; grid-template-columns: 1fr 1fr; gap: var(--space-16); margin-bottom: var(--space-18); }
.symbol-upload-fields:has(> :only-child) { grid-template-columns: 1fr; }
.symbol-upload-form > .field { margin: 0 0 var(--space-18); }
.symbol-upload-form label { font-size: var(--font-size-12); }
.symbol-upload-form input[readonly] { background: var(--symbol-muted); color: var(--muted-strong); }
.symbol-required { color: var(--upload-error); }
.symbol-optional { margin-left: var(--space-4); font-size: var(--font-size-10); font-weight: 400; color: var(--muted); }
.symbol-file-picker { position: relative; border: 1px dashed var(--upload-border); background: var(--upload-picker-bg); border-radius: var(--radius-md); padding: var(--space-22) var(--space-18); display: flex; flex-direction: column; align-items: center; gap: var(--space-8); text-align: center; }
.symbol-file-picker:hover, .symbol-file-picker:focus-within { border-color: var(--primary); background: var(--upload-focus); }
.symbol-file-picker svg { color: var(--upload-accent); }
.symbol-file-picker strong { font-size: var(--font-size-13); font-weight: 500; overflow-wrap: anywhere; max-width: 100%; }
.symbol-file-picker span { font-size: var(--font-size-11); color: var(--muted); }
.symbol-file-picker input { position: absolute; inset: 0; width: 100%; height: 100%; opacity: 0; cursor: pointer; }
.symbol-upload-progress { margin: 0 0 var(--space-14); padding: var(--space-10) var(--space-12); border-radius: var(--radius-sm); background: var(--symbol-info); color: var(--upload-info); font-size: var(--font-size-12); }
.symbol-upload-hint { font-size: var(--font-size-11); color: var(--muted); background: var(--surface-code); border-radius: var(--radius-sm); padding: var(--space-11) var(--space-13); line-height: var(--leading-1-7); margin: 0 0 var(--space-18); }
.symbol-dialog-actions { display: flex; justify-content: flex-end; gap: var(--space-10); padding: var(--space-16) 0; border-top: 1px solid var(--line); }
.symbol-dialog-actions .button { min-width: 80px; }
.symbol-target { margin: 0 0 var(--space-16); padding: var(--space-11) var(--space-12); border-left: 3px solid var(--upload-selected); font-size: var(--font-size-12); background: var(--upload-selected-bg); overflow-wrap: anywhere; }
.symbol-target code { display: block; margin-top: var(--space-6); font-size: var(--font-size-11); }
.symbol-native-conflict { border: 1px solid var(--upload-warning-line); background: var(--upload-warning-bg); padding: var(--space-16); margin-bottom: var(--space-18); }
.symbol-native-conflict .meta-item { min-width: 0; overflow-wrap: anywhere; font-size: var(--font-size-12); padding: var(--space-10) 0; border-bottom: 1px solid var(--upload-divider); }
.symbol-conflict-panel { border: 1px solid var(--upload-warning-line); margin-bottom: var(--space-18); }
.symbol-conflict-panel .meta-grid { grid-template-columns: 1fr; padding: 0 var(--space-16); }
.symbol-conflict-panel .panel-header { padding: var(--space-16); }
.symbol-conflict-panel .symbol-dialog-actions { padding: var(--space-14) var(--space-16); }
</style>
