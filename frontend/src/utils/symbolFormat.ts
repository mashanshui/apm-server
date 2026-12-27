import type { SymbolFileMetadata } from '../types/symbol'

/** 受支持的 Android Native CPU 架构列表（按常用优先级展示）。 */
export const SUPPORTED_ABIS = ['arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86'] as const

/** 后端符号化进度状态中文说明。 */
export const SYMBOL_PROGRESS_LABELS: Record<string, string> = {
  queued: '已排队',
  running: '处理中',
  waiting_mapping: '等待 mapping',
  waiting_symbols: '等待符号文件',
  retry_wait: '退避等待',
  idle: '本轮空闲',
}

/** 需要继续轮询的活跃任务状态。 */
export const ACTIVE_PROGRESS_STATES = new Set(['queued', 'running', 'retry_wait'])

/** 将字节数格式化为用户可读文本。 */
export function formatSymbolBytes(value: number): string {
  if (value < 1024) return `${value} B`
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KiB`
  return `${(value / (1024 * 1024)).toFixed(1)} MiB`
}

/** 将时间戳按浏览器本地时区拆分为日期或时间片段。 */
export function formatSymbolTime(value: string, part: 'date' | 'time'): string {
  const date = new Date(value)
  return part === 'date'
    ? date.toLocaleDateString('zh-CN')
    : date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
}

/** 将长 ELF Build ID 缩略为单行摘要，复制与悬停仍使用完整值。 */
export function truncateElfBuildId(value: string): string {
  if (value.length <= 18) return value
  return `${value.slice(0, 8)}...${value.slice(-6)}`
}

/** 格式化符号表记录的上传来源与操作者展示文本，兼容网页用户与构建自动上传。 */
export function formatSymbolUploadSource(
  symbol: Pick<SymbolFileMetadata, 'uploadSource' | 'uploadedBy'>,
): string {
  if (symbol.uploadSource === 'BUILD_PLUGIN') {
    return '构建自动上传'
  }
  if (symbol.uploadedBy && symbol.uploadedBy.trim().length > 0) {
    return symbol.uploadedBy
  }
  return symbol.uploadSource === 'WEB' ? '网页上传' : '—'
}
