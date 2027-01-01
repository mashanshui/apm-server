import type { CrashPayload, NativeCurrentFrame, NativeModule, StackFrame } from '../types/crash'

/** 行号由源数组位置决定，折叠时不重新编号。 */
export interface StackDisplayLine {
  /** 纯文本内容。 */ text: string
  /** 仅明确的系统帧可合并。 */ kind: 'app' | 'system' | 'header' | 'meta'
}

/** 仅匹配完整包名前缀，防止相似包误标。 */
function inPackage(name: string, pkg?: string) {
  return !!pkg && name.startsWith(pkg + '.')
}

/** Java 和卡顿的结构化帧，卡顿不传包名。 */
export function frameLines(frames: StackFrame[], pkg?: string): StackDisplayLine[] {
  return frames.map(f => ({
    text: `at ${f.className}.${f.methodName}(${f.fileName || '未知文件'}:${f.lineNumber ?? '?'})`,
    kind: (f.applicationFrame ?? inPackage(f.className, pkg)) ? 'app' : 'system',
  }))
}

/** 每个异常头隔断系统帧段。 */
export function chainLines(crash?: CrashPayload | null, pkg?: string): StackDisplayLine[] {
  return crash?.throwableChain.flatMap((node, index) => [
    { kind: 'header' as const, text: (index ? 'Caused by: ' : '') + node.type + (node.message ? ': ' + node.message : '') },
    ...frameLines(node.frames, pkg),
  ]) ?? []
}

/** 限定系统分区，不猜测未知模块。 */
const systemPath = /^\/(?:system|apex|vendor|system_ext|product)\//

/** 按物理帧顺序映射，不拆分内联链。 */
export function nativeLines(frames: NativeCurrentFrame[], modules: NativeModule[]): StackDisplayLine[] {
  // 同一字典在一次转换中只索引一次。
  const byId = new Map(modules.map(m => [m.id, m]))
  return frames.map(f => {
    // 没有模块身份时保留原始地址。
    const mod = f.moduleId ? byId.get(f.moduleId) : undefined
    // 采集函数和后台符号独立展示。
    const name = f.functionName ? ' (' + f.functionName + (f.functionOffset ? '+' + f.functionOffset : '') + ')' : ''
    // 模块身份不能用路径推断。
    const identity = mod ? ' [' + mod.abi + '::' + (mod.elfBuildId ?? 'Build ID 未知') + ']' : ''
    return {
      text: '#' + String(f.index).padStart(2, '0') + ' pc ' + (f.relativePc ?? '相对地址未知') + ' '
        + (mod?.path || mod?.name || '未知模块') + name + identity,
      kind: systemPath.test(mod?.path ?? '') ? 'system' : mod?.path?.startsWith('/data/app/') ? 'app' : 'meta',
    }
  })
}

/** 保留原缩进与未知内容，线程属性、锁、候选说明均不折叠。 */
export function textLines(value?: string | null, pkg?: string): StackDisplayLine[] {
  if (!value?.trim()) return []
  return value.split(/\r?\n/).map(text => {
    // 仅识别明确帧，不用消息中出现的包名推断业务属性。
    const line = text.trim()
    if (/^(?:"[^"]+"\s|----- |Cmd line:|Caused by:|Suppressed:|[\w.$]+(?:Error|Exception|Throwable)\b)/.test(line)) {
      return { text, kind: 'header' }
    }
    // R8 候选和 ART 的 Java 行。
    const java = /^(?:<OR>\s+)?(?:at\s+([^\s(]+)|([\w.$]+\.[\w$<>]+)\()/.exec(line)
    if (java) return { text, kind: inPackage(java[1] || java[2], pkg) ? 'app' : 'system' }
    // Native trace 仅判断地址后的模块路径。
    const path = /^(?:native:\s*)?#\d+\s+(?:pc\s+)?(?:0x)?[\da-f]+\s+(\S+)/i.exec(line)?.[1]
    return { text, kind: path && systemPath.test(path) ? 'system' : 'meta' }
  })
}

/** 可见行或局部切换按钮，索引始终指向原数组。 */
export type StackRow = { index: number; line: StackDisplayLine } | { index: number; count: number }

/** 每个长段保留首尾，局部展开后仍保留收起入口。 */
export function collapse(lines: StackDisplayLine[], expanded = new Set<number>()): StackRow[] {
  // 单次扫描生成可见行。
  const rows: StackRow[] = []
  for (let i = 0; i < lines.length; i++) {
    rows.push({ index: i, line: lines[i] })
    if (lines[i].kind !== 'system') continue
    // 找到系统段的最后一帧。
    let end = i
    while (lines[end + 1]?.kind === 'system') end++
    if (end - i < 2) continue
    rows.push({ index: i, count: end - i - 1 })
    if (expanded.has(i)) {
      for (let middle = i + 1; middle < end; middle++) rows.push({ index: middle, line: lines[middle] })
    }
    rows.push({ index: end, line: lines[end] })
    i = end
  }
  return rows
}
