/** 仅精确匹配后端计入泄漏问题的两种 KOOM 原因。 */
export function isTrackedMemoryLeakReason(reason: unknown): boolean {
  return reason === 'Activity Leak' || reason === 'Fragment Leak'
}

/** 一个线程名称前缀及属于它的完整线程名。 */
export interface MemoryLeakThreadGroup {
  /** 去掉尾部编号后的名称。 */ name: string
  /** 原始线程名，保持报告顺序。 */ threads: string[]
}

/** 宽松解析 SDK 数值或 MB 字符串；无法解析时保留原文。 */
export function parseMemoryLeakNumber(value: unknown): number | string | null {
  if (value === null || value === undefined || value === '') return null
  if (typeof value === 'number') return Number.isFinite(value) ? value : String(value)
  if (typeof value !== 'string') return JSON.stringify(value) ?? String(value)
  /** 只接受完整数字与可选 MB 后缀，避免把异常文本误当成零。 */
  const match = value.match(/^\s*([+-]?(?:\d+(?:\.\d*)?|\.\d+))(?:\s*mb)?\s*$/i)
  if (!match) return value
  /** 超出有限范围时仍展示原文。 */
  const parsed = Number(match[1])
  return Number.isFinite(parsed) ? parsed : value
}

/** 拆解字符串或字符串数组中的逗号分隔线程名。 */
export function splitMemoryLeakThreads(value: unknown): string[] {
  /** KOOM 常用单元素数组包裹逗号分隔文本。 */
  const entries = typeof value === 'string' ? [value] : Array.isArray(value) ? value : []
  return entries.flatMap((entry: unknown) => typeof entry === 'string' ? entry.split(',') : [])
    .map((name: string) => name.trim()).filter(Boolean)
}

/** 按去除末尾编号后的名称分组，并按数量降序排列。 */
export function groupMemoryLeakThreads(value: unknown): MemoryLeakThreadGroup[] {
  /** 使用 Map 保留各组内的原始顺序。 */
  const groups = new Map<string, string[]>()
  for (const thread of splitMemoryLeakThreads(value)) {
    /** 移除名称结尾的编号，空前缀保留原始名称。 */
    const name = thread.replace(/[-_:]?\d+$/, '') || thread
    /** 当前分组的原始线程名。 */
    const threads = groups.get(name) ?? []
    threads.push(thread)
    groups.set(name, threads)
  }
  return Array.from(groups, ([name, threads]) => ({ name, threads }))
    .sort((left, right) => right.threads.length - left.threads.length || left.name.localeCompare(right.name))
}

/** 根据 KOOM 触发原因返回需要突出的运行时字段。 */
export function highlightedMemoryLeakMetrics(reason: unknown): string[] {
  switch (reason) {
    case 'reason_thread_oom': return ['threadCount']
    case 'reason_fd_oom': return ['fdCount']
    case 'reason_heap_oom':
    case 'reason_fast_huge_high_watermark':
    case 'reason_fast_huge_delta': return ['jvmUsed', 'jvmMax']
    case 'reason_lmk_oom': return ['deviceMemAvaliable', 'deviceMemTotal']
    default: return []
  }
}

/** 已知的 KOOM 触发原因。未识别值沿用报告原文。 */
const reasonLabels = new Map([
  ['activity_retained', 'Activity 滞留'], ['reanalysis', '历史堆重分析'],
  ['reason_thread_oom', '线程数过高'], ['reason_fd_oom', '文件描述符过多'],
  ['reason_heap_oom', '堆内存压力'], ['reason_fast_huge_delta', '内存快速增长'],
  ['reason_lmk_oom', '系统内存不足'], ['reason_fast_huge_high_watermark', '内存达到高水位'],
  ['manual', '手动触发'],
])

/** 页面显示中文说明，原始枚举供悬停核对。 */
export function memoryReason(reason?: string | null) {
  return reason ? reasonLabels.get(reason) ?? reason : '—'
}
