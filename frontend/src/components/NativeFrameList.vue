<script setup lang="ts">
import UnifiedStackViewer from './UnifiedStackViewer.vue'
import { nativeLines } from '../utils/stackCollapse'
import { computed } from 'vue'
import type { NativeCurrentFrame, NativeModule } from '../types/crash'

/** 原始 Native 帧及事件内模块字典。 */
const props = defineProps<{ frames: NativeCurrentFrame[]; modules: NativeModule[] }>()

/** 当前列表是否包含已固定的还原结果。 */
const hasSymbolicatedFrames = computed(() => props.frames.some(frame => frame.resolution.status === 'symbolicated'))

/** 行索引与物理帧一一对应。 */
const lines = computed(() => nativeLines(props.frames, props.modules))

/** 将逐帧处理状态解释为用户可读文本。 */
function stateText(status: string): string {
  return ({ pending: '等待还原', failed: '还原失败', symbolicated: '已还原', not_applicable: '无法还原' } as Record<string, string>)[status] ?? '状态未知'
}

/** 解释已知的安全原因；未知原因保留原始标识，便于排查。 */
function reasonText(reason: string): string {
  const labels: Record<string, string> = {
    native_symbolication_deferred: '等待后台处理',
    missing_so: '缺少匹配的 SO 符号文件',
    missing_module_identity: '缺少模块身份或相对地址',
    native_no_function: '符号文件未提供该地址的函数名',
    native_store_unavailable: '符号文件暂时不可读取',
    native_tool_timeout: '符号还原超时，等待重试',
    native_tool_busy: '符号还原资源繁忙，等待重试',
    native_tool_unavailable: '符号还原工具不可用',
    native_tool_failed: '符号还原工具执行失败',
    native_tool_interrupted: '符号还原被中断，等待重试',
    native_tool_output_limit: '符号还原工具输出超限',
    native_output_limit: '本轮还原结果超限',
    native_input_limit: '还原输入超限',
    native_invalid_output_or_request: '还原输入或输出无效',
    native_sandbox_unavailable: '符号还原隔离环境不可用',
    native_tool_version_unsupported: '符号还原工具版本不支持',
  }
  return labels[reason] ?? `处理原因：${reason}`
}
</script>

<template>
  <p v-if="!frames.length" class="native-empty">没有可展示的 Native 回溯帧。</p>
  <div v-else class="native-stack">
    <p v-if="hasSymbolicatedFrames" class="native-fixed-note">已还原的帧会保留首次成功结果，后续替换符号文件不会升级这些结果。</p>
    <UnifiedStackViewer :raw="lines" :restored="hasSymbolicatedFrames ? lines : undefined">
      <template #default="{ index, line, restored }">
        <code v-if="!restored || !frames[index].resolution.inline?.length" class="frame-raw">{{ line.text }}</code>
        <template v-if="restored || !hasSymbolicatedFrames">
          <ol v-if="frames[index].resolution.inline?.length" class="frame-inline" aria-label="还原的函数调用">
            <li v-for="(item, inlineIndex) in frames[index].resolution.inline" :key="inlineIndex" class="frame-inline-item">
              <code class="frame-function">{{ item.function ?? '函数未知' }}</code>{{ ' ' }}<code class="frame-file">{{ item.file ?? '源码未知' }}<template v-if="item.line != null">:{{ item.line }}</template><template v-else> · 行号未知</template><template v-if="item.column != null">:{{ item.column }}</template></code>
            </li>
          </ol>
          <span class="frame-status" :class="`frame-status--${frames[index].resolution.status}`">{{ stateText(frames[index].resolution.status) }}</span>
          <span v-if="frames[index].resolution.reason" class="frame-reason"> {{ reasonText(frames[index].resolution.reason) }}</span>
          <details v-if="frames[index].resolution.source || frames[index].resolution.attemptedSource" class="frame-source">
            <summary>{{ frames[index].resolution.source ? '查看符号来源' : '查看尝试的符号来源' }}</summary>
            <dl>
              <dt>修订号</dt>
              <dd>{{ (frames[index].resolution.source ?? frames[index].resolution.attemptedSource)?.revision }}</dd>
            </dl>
          </details>
        </template>
      </template>
    </UnifiedStackViewer>
  </div>
</template>

<style scoped>
.native-empty, .native-fixed-note { color: var(--text-secondary); }
.native-fixed-note { margin: 0 0 var(--space-12); font-size: var(--font-size-12); line-height: var(--leading-1-5); }
.frame-raw, .frame-function, .frame-file { font: inherit; white-space: inherit; }
.frame-status, .frame-reason, .frame-source { user-select: none; -webkit-user-select: none; }
.frame-status { flex: none; border-radius: var(--radius-999); padding: var(--space-3) var(--space-9); color: var(--native-muted); background: var(--native-status-bg); font-size: var(--font-size-12); line-height: var(--leading-1-4); }
.frame-status--symbolicated { color: var(--native-success); background: var(--native-success-bg); }
.frame-status--pending { color: var(--native-pending); background: var(--native-pending-bg); }
.frame-status--failed { color: var(--native-failed); background: var(--native-failed-bg); }
.frame-reason { margin: var(--space-7) 0 0; color: var(--native-muted); font-size: var(--font-size-12); overflow-wrap: anywhere; }
.frame-inline { list-style: none; margin: 0; padding: 0; }
.frame-inline-item { display: block; padding: var(--space-3) 0; overflow-wrap: anywhere; }
.frame-function { color: var(--native-function); font-weight: 600; }
.frame-file { margin-left: var(--space-4); color: var(--native-muted); font-size: var(--font-size-12); }
.frame-source { margin-top: var(--space-8); color: var(--native-muted); font-size: var(--font-size-12); }
.frame-source summary { width: fit-content; cursor: pointer; color: var(--native-source); }
.frame-source dl { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: var(--space-4) var(--space-12); margin: var(--space-8) 0 0; }
.frame-source dt { color: var(--native-label); }
.frame-source dd { margin: 0; overflow-wrap: anywhere; }
</style>
