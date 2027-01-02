import type { CrashEventDetailResponse, NativeCurrent, NativeCurrentFrame, NativeModule } from '../types/crash'
import { partitionText } from './diagnostics'
import { nativeLines } from './stackCollapse'

/** 常见 Linux 信号码到标准宏名称的兜底映射，不覆盖服务端已返回的 codeName。 */
const SIGNAL_CODE_NAMES: Record<string, Record<number, string>> = {
  SIGSEGV: { 1: 'SEGV_MAPERR', 2: 'SEGV_ACCERR' },
  SIGBUS: { 1: 'BUS_ADRALN', 2: 'BUS_ADRERR', 3: 'BUS_OBJERR' },
  SIGILL: {
    1: 'ILL_ILLOPC', 2: 'ILL_ILLOPN', 3: 'ILL_ILLADR', 4: 'ILL_ILLTRP',
    5: 'ILL_PRVOPC', 6: 'ILL_PRVREG', 7: 'ILL_COPROC', 8: 'ILL_BADSTK',
  },
  SIGFPE: {
    1: 'FPE_INTDIV', 2: 'FPE_INTOVF', 3: 'FPE_FLTDIV', 4: 'FPE_FLTOVF',
    5: 'FPE_FLTUND', 6: 'FPE_FLTRES', 7: 'FPE_FLTINV', 8: 'FPE_FLTSUB',
  },
  SIGTRAP: { 1: 'TRAP_BRKPT', 2: 'TRAP_TRACE' },
}

/** 跨信号通用的 si_code 名称。 */
const COMMON_SIGNAL_CODE_NAMES: Record<number, string> = {
  0: 'SI_USER',
  128: 'SI_KERNEL',
  [-1]: 'SI_QUEUE',
  [-6]: 'SI_TKILL',
}

/** 常见 Android 系统基础库名称，用于模块表格排序降噪，不隐藏原始数据。 */
const COMMON_SYSTEM_MODULE_NAMES = new Set([
  'libc.so', 'libm.so', 'libdl.so', 'libart.so', 'libartbase.so', 'libbinder.so',
  'libutils.so', 'libcutils.so', 'libandroid_runtime.so', 'libgui.so', 'libui.so',
  'libhwui.so', 'libskia.so', 'liblog.so', 'libz.so', 'libssl.so', 'libcrypto.so',
  'libnativehelper.so', 'libbase.so', 'libperfetto_hprof.so', 'libopenjdk.so',
  'libjavacore.so', 'libvulkan.so', 'libEGL.so', 'libGLESv2.so', 'libGLESv3.so',
])

/** 模块按主栈还原状态聚合后的展示结构。 */
export interface NativeModuleSummary {
  /** 原始模块对象。 */ module: NativeModule
  /** 主栈引用该模块的帧数。 */ mainFrameCount: number
  /** 主栈中已还原的帧数。 */ symbolicatedCount: number
  /** 主栈中等待或缺失 SO 的帧数。 */ pendingCount: number
  /** 主栈中还原失败的帧数。 */ failedCount: number
  /** 主栈中存在 missing_so 原因的帧数。 */ missingSoCount: number
  /** 是否属于明显系统库或 ART 编译产物。 */ systemLike: boolean
  /** 是否为非 SO 产物（如 .oat / .odex / .vdex）。 */ nonSoArtifact: boolean
  /** 是否需要重点提醒上传符号文件。 */ needsUploadAttention: boolean
  /** 中文状态文案。 */ statusLabel: string
  /** 状态徽章语义色调，undefined 表示默认中性样式。 */ statusTone?: 'success' | 'warning' | 'danger'
}

/** 单个格式化后的寄存器条目。 */
export interface FormattedRegister {
  /** 展示用寄存器名称（ARM64 遵循 Bugly r0~r30 习惯）。 */ label: string
  /** 按位宽补零后的十六进制值。 */ value: string
}

/**
 * 判断 ABI 是否为 64 位架构。
 *
 * @param abi Android ABI 名称
 * @returns 64 位架构返回 true
 */
export function is64BitAbi(abi: string | null | undefined): boolean {
  const normalized = (abi ?? '').toLowerCase()
  return normalized.includes('64')
}

/**
 * 判断 ABI 或寄存器集合是否属于 ARM64 架构。
 *
 * @param abi Android ABI 名称
 * @param keys 寄存器原始键列表
 * @returns 属于 ARM64 时返回 true
 */
function isArm64Context(abi: string | null | undefined, keys: string[]): boolean {
  const normalized = (abi ?? '').toLowerCase()
  if (normalized.startsWith('arm64') || normalized.includes('aarch64')) return true
  return keys.some(key => /^x\d+$/.test(key.toLowerCase()))
}

/**
 * 将十六进制寄存器值按架构位宽补齐前导零，非十六进制原样保留。
 *
 * @param rawValue 原始寄存器值字符串
 * @param abi Android ABI 名称
 * @returns 补零后的十六进制值
 */
export function formatRegisterHex(rawValue: string, abi: string | null | undefined): string {
  const trimmed = rawValue.trim()
  const hexMatch = /^0x([0-9a-fA-F]+)$/.exec(trimmed)
  if (!hexMatch) return trimmed
  /** 64 位补齐 16 位十六进制，32 位补齐 8 位。 */
  const width = is64BitAbi(abi) ? 16 : 8
  const digits = hexMatch[1].toLowerCase()
  return `0x${digits.length >= width ? digits : digits.padStart(width, '0')}`
}

/**
 * 计算单条寄存器在指定架构下的自然排序权重，避免字典序把 x10 排在 x2 前面。
 *
 * @param rawKey 原始寄存器键名
 * @param arm64 是否为 ARM64 上下文
 * @param abi Android ABI 名称
 * @returns 排序权重与次级排序键
 */
function registerOrder(rawKey: string, arm64: boolean, abi: string): [number, string] {
  const key = rawKey.toLowerCase()
  if (arm64) {
    const xMatch = /^x(\d+)$/.exec(key)
    if (xMatch) return [Number(xMatch[1]), key]
    const rMatch = /^r(\d+)$/.exec(key)
    if (rMatch) return [Number(rMatch[1]), key]
    if (key === 'fp') return [29, key]
    if (key === 'lr') return [30, key]
    if (key === 'sp') return [31, key]
    if (key === 'pc') return [32, key]
    if (key === 'pstate' || key === 'cpsr') return [33, key]
    return [100, key]
  }
  const normalizedAbi = abi.toLowerCase()
  if (normalizedAbi.startsWith('arm')) {
    const rMatch = /^r(\d+)$/.exec(key)
    if (rMatch) return [Number(rMatch[1]), key]
    if (key === 'fp') return [11, key]
    if (key === 'ip') return [12, key]
    if (key === 'sp') return [13, key]
    if (key === 'lr') return [14, key]
    if (key === 'pc') return [15, key]
    if (key === 'cpsr') return [16, key]
    return [100, key]
  }
  const x86Order = [
    'rax', 'rbx', 'rcx', 'rdx', 'r8', 'r9', 'r10', 'r11', 'r12', 'r13', 'r14', 'r15',
    'rdi', 'rsi', 'rbp', 'rsp', 'rip', 'eax', 'ebx', 'ecx', 'edx', 'edi', 'esi',
    'ebp', 'esp', 'eip', 'eflags',
  ]
  const index = x86Order.indexOf(key)
  return index >= 0 ? [index, key] : [100, key]
}

/**
 * 将原始寄存器名映射为 Bugly 风格展示名（ARM64 下 x0~x29 -> r0~r29，lr/x30 -> r30）。
 *
 * @param rawKey 原始寄存器键名
 * @param arm64 是否为 ARM64 上下文
 * @returns 展示用寄存器名
 */
function formatRegisterLabel(rawKey: string, arm64: boolean): string {
  const key = rawKey.toLowerCase()
  if (!arm64) return key
  const xMatch = /^x(\d+)$/.exec(key)
  if (xMatch) return `r${xMatch[1]}`
  if (key === 'lr') return 'r30'
  return key
}

/**
 * 将寄存器映射按自然顺序整理为 Bugly 风格条目列表。
 *
 * @param values 原始寄存器键值映射
 * @param abi Android ABI 名称
 * @returns 排序并格式化后的寄存器列表
 */
export function formatRegisters(values: Record<string, string>, abi: string): FormattedRegister[] {
  const entries = Object.entries(values)
  if (!entries.length) return []
  const arm64 = isArm64Context(abi, entries.map(([key]) => key))
  return entries
    .sort(([left], [right]) => {
      const [leftWeight, leftKey] = registerOrder(left, arm64, abi)
      const [rightWeight, rightKey] = registerOrder(right, arm64, abi)
      return leftWeight !== rightWeight ? leftWeight - rightWeight : leftKey.localeCompare(rightKey)
    })
    .map(([key, value]) => ({
      label: formatRegisterLabel(key, arm64),
      value: formatRegisterHex(value, abi),
    }))
}

/**
 * 将寄存器列表排版为多列对齐的 Tombstone 等宽行（每行 3 列，类似 Bugly 视图）。
 *
 * @param values 原始寄存器键值映射
 * @param abi Android ABI 名称
 * @param columnsPerRow 每行列数，默认 3
 * @returns 缩进并列对齐后的文本行数组
 */
export function formatRegisterLines(values: Record<string, string>, abi: string, columnsPerRow = 3): string[] {
  const items = formatRegisters(values, abi)
  if (!items.length) return []
  /** 每列按该列内最长文本对齐，确保各竖列干净整齐。 */
  const formatted = items.map(item => `${item.label}: ${item.value}`)
  const columnWidths = Array.from({ length: columnsPerRow }, () => 0)
  for (let index = 0; index < formatted.length; index++) {
    const col = index % columnsPerRow
    columnWidths[col] = Math.max(columnWidths[col], formatted[index].length)
  }
  const lines: string[] = []
  for (let index = 0; index < formatted.length; index += columnsPerRow) {
    const slice = formatted.slice(index, index + columnsPerRow)
    const row = slice
      .map((cell, colIndex) => colIndex === slice.length - 1 ? cell : cell.padEnd(columnWidths[colIndex], ' '))
      .join('  ')
    lines.push(`    ${row}`)
  }
  return lines
}

/**
 * 解析信号码可读名称：优先使用服务端提供的 codeName，缺失时使用 Linux 标准表补充。
 *
 * @param signal Native 信号信息
 * @returns 可读信号码名称，无匹配时返回 null
 */
export function resolveSignalCodeName(signal: NativeCurrent['signal']): string | null {
  if (signal.codeName && signal.codeName.trim()) return signal.codeName.trim()
  const signalName = signal.name.toUpperCase()
  return SIGNAL_CODE_NAMES[signalName]?.[signal.code] ?? COMMON_SIGNAL_CODE_NAMES[signal.code] ?? null
}

/**
 * 格式化 Tombstone 风格的信号行。
 *
 * @param signal Native 信号信息
 * @returns 单行信号描述
 */
export function formatSignalLine(signal: NativeCurrent['signal']): string {
  const codeName = resolveSignalCodeName(signal)
  const codePart = codeName ? `${signal.code} (${codeName})` : String(signal.code)
  const faultPart = signal.faultAddress != null ? ` fault addr: ${signal.faultAddress}` : ''
  return `signal: ${signal.number} (${signal.name}), code: ${codePart}${faultPart}`
}

/**
 * 将 ISO 时间格式化为 Tombstone 习惯的本地时间 `YYYY-MM-DD HH:mm:ss`。
 *
 * @param value ISO 时间字符串
 * @returns 格式化后的本地时间，非法输入返回原值或 null
 */
function formatTombstoneTime(value?: string | null): string | null {
  if (!value) return null
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const pad = (num: number) => String(num).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} `
    + `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

/**
 * 拼装完整的 Bugly / Android 风格纯文本 Tombstone 报告，供 Tombstone 标签页展示与复制。
 *
 * @param crash Native 主现场
 * @param event 可选完整事件详情（提供 Build fingerprint、发生时间、PID、包名等）
 * @returns 完整 Tombstone 纯文本
 */
export function buildTombstoneText(crash: NativeCurrent, event?: CrashEventDetailResponse | null): string {
  const lines: string[] = [
    '--- --- --- --- --- --- Android APM Native Crash --- --- --- --- --- ---',
  ]
  const buildFingerprint = event?.diagnostics?.device?.buildFingerprint
  if (buildFingerprint) {
    lines.push(`Build fingerprint: ${buildFingerprint}`)
  }
  lines.push(`ABI: ${crash.abi}`)
  const timeText = formatTombstoneTime(event?.occurredAt)
  if (timeText) {
    lines.push(`time: ${timeText}`)
  }
  const pid = event?.diagnostics?.process?.pid
  const processLabel = event?.diagnostics?.process?.name || event?.packageName || null
  const threadName = crash.threadName || 'unknown'
  const pidPart = pid != null ? `pid: ${pid}, ` : ''
  const processPart = processLabel ? `  >>> ${processLabel} <<<` : ''
  lines.push(`${pidPart}tid: ${crash.systemTid}, name: ${threadName}${processPart}`)
  lines.push(`线程类型：${crash.mainThread == null ? '主线程未知' : crash.mainThread ? '主线程' : '后台线程'}`)
  lines.push(formatSignalLine(crash.signal))
  if (crash.signal.abortMessage) {
    lines.push(`Abort message: '${crash.signal.abortMessage}'`)
  }

  lines.push(`寄存器：${partitionText(crash.registers)}`)
  /** 部分采集时仍显示已取得的寄存器值。 */
  const registerLines = formatRegisterLines(crash.registers.values, crash.abi)
  if (registerLines.length) {
    lines.push(...registerLines)
  }

  if (crash.backtrace.frames.length) {
    lines.push('')
    lines.push('backtrace:')
    const stackLines = nativeLines(crash.backtrace.frames, crash.modules)
    for (const line of stackLines) {
      lines.push(`    ${line.text}`)
    }
  }

  if (crash.modules.length) {
    lines.push('')
    lines.push('build id:')
    for (const mod of crash.modules) {
      const target = mod.path || mod.name
      lines.push(`    ${mod.abi}  ${mod.elfBuildId ?? 'unknown'}  ${target}`)
    }
  }

  return lines.join('\n')
}

/**
 * 判断模块是否属于系统库或 ART 编译产物（仅用于排序降噪与视觉弱化，不隐藏数据）。
 *
 * @param module Native 模块
 * @returns 是否为系统库或非业务产物
 */
function isSystemLikeModule(module: NativeModule): { systemLike: boolean; nonSoArtifact: boolean } {
  const lowerName = module.name.toLowerCase()
  const nonSoArtifact = /\.(?:oat|odex|vdex|art|apk|jar|dex)$/.test(lowerName)
  const systemPath = /^\/(?:system|apex|vendor|system_ext|product)\//.test(module.path ?? '')
  const systemLike = nonSoArtifact || systemPath || COMMON_SYSTEM_MODULE_NAMES.has(lowerName) || /^boot(?:-[a-z0-9_.-]+)?\.oat$/.test(lowerName)
  return { systemLike, nonSoArtifact }
}

/**
 * 结合主崩溃回溯帧统计每个模块的还原状态并按排查优先级排序。
 * 优先级：主栈缺 SO 的业务 .so -> 主栈其他未还原模块 -> 主栈已还原模块 -> 系统/ART 模块 -> 仅其他线程模块。
 *
 * @param modules 事件模块字典
 * @param frames 主崩溃线程回溯帧
 * @returns 排序后的模块汇总列表
 */
export function summarizeNativeModules(modules: NativeModule[], frames: NativeCurrentFrame[]): NativeModuleSummary[] {
  /** 按 moduleId 汇总主栈帧状态。 */
  const counts = new Map<string, { total: number; symbolicated: number; pending: number; failed: number; missingSo: number }>()
  for (const frame of frames) {
    if (!frame.moduleId) continue
    const bucket = counts.get(frame.moduleId) ?? { total: 0, symbolicated: 0, pending: 0, failed: 0, missingSo: 0 }
    bucket.total += 1
    if (frame.resolution.status === 'symbolicated') bucket.symbolicated += 1
    else if (frame.resolution.status === 'pending') bucket.pending += 1
    else if (frame.resolution.status === 'failed') bucket.failed += 1
    if (frame.resolution.reason === 'missing_so') bucket.missingSo += 1
    counts.set(frame.moduleId, bucket)
  }

  const summaries: NativeModuleSummary[] = modules.map(module => {
    const stat = counts.get(module.id) ?? { total: 0, symbolicated: 0, pending: 0, failed: 0, missingSo: 0 }
    const { systemLike, nonSoArtifact } = isSystemLikeModule(module)
    const needsUploadAttention = !nonSoArtifact && !systemLike && stat.missingSo > 0

    let statusLabel = '其他线程'
    let statusTone: NativeModuleSummary['statusTone'] = undefined
    if (stat.total > 0) {
      if (stat.missingSo > 0) {
        statusLabel = `缺少 SO · ${stat.missingSo} 帧`
        statusTone = 'warning'
      } else if (stat.failed > 0) {
        statusLabel = `还原失败 · ${stat.failed} 帧`
        statusTone = 'danger'
      } else if (stat.pending > 0) {
        statusLabel = `等待还原 · ${stat.pending} 帧`
        statusTone = 'warning'
      } else if (stat.symbolicated > 0) {
        statusLabel = `已还原 · ${stat.symbolicated} 帧`
        statusTone = 'success'
      } else {
        statusLabel = `主栈 · ${stat.total} 帧`
      }
    }

    return {
      module,
      mainFrameCount: stat.total,
      symbolicatedCount: stat.symbolicated,
      pendingCount: stat.pending,
      failedCount: stat.failed,
      missingSoCount: stat.missingSo,
      systemLike,
      nonSoArtifact,
      needsUploadAttention,
      statusLabel,
      statusTone,
    }
  })

  /** 计算模块排序优先级，数值越小越靠前。 */
  const priority = (item: NativeModuleSummary): number => {
    if (item.needsUploadAttention) return 0
    if (item.mainFrameCount > 0 && !item.systemLike && item.pendingCount > 0) return 1
    if (item.mainFrameCount > 0 && !item.systemLike) return 2
    if (item.mainFrameCount > 0 && item.missingSoCount > 0) return 3
    if (item.mainFrameCount > 0) return 4
    if (!item.systemLike) return 5
    return 6
  }

  return summaries.sort((left, right) => {
    const diff = priority(left) - priority(right)
    if (diff !== 0) return diff
    if (right.mainFrameCount !== left.mainFrameCount) return right.mainFrameCount - left.mainFrameCount
    return left.module.name.localeCompare(right.module.name)
  })
}
