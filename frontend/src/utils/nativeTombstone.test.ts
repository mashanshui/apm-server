import { describe, expect, it } from 'vitest'
import type { CrashEventDetailResponse, NativeCurrent } from '../types/crash'
import {
  buildTombstoneText,
  formatRegisterLines,
  formatRegisters,
  resolveSignalCodeName,
  summarizeNativeModules,
} from './nativeTombstone'

/** 构造最小合成 Native 现场用于格式化验证。 */
function createNativeSample(overrides: Partial<NativeCurrent> = {}): NativeCurrent {
  return {
    abi: 'arm64-v8a',
    systemTid: 32387,
    threadName: 'hui.performance',
    mainThread: true,
    signal: { number: 11, name: 'SIGSEGV', code: 1, faultAddress: '0x0' },
    registers: {
      status: 'ok',
      truncated: false,
      values: {
        lr: '0x712b03a4',
        pc: '0x7ae38968fc',
        sp: '0x7ff05be9d0',
        x0: '0xb400007c1e7b8e70',
        x1: '0x7ff05bea88',
        x10: '0x6',
        x2: '0x7aea1750c0',
      },
    },
    modules: [
      { id: 'm1', name: 'libapm_crash_demo.so', abi: 'arm64-v8a', elfBuildId: 'bb53ccf1' },
      { id: 'm2', name: 'libc.so', abi: 'arm64-v8a', elfBuildId: '1b9fecf8' },
      { id: 'm3', name: 'boot.oat', abi: 'arm64-v8a', elfBuildId: '73f9b9fa' },
    ],
    backtrace: {
      status: 'ok',
      truncated: false,
      frames: [
        { index: 0, moduleId: 'm1', relativePc: '0x1234', functionName: 'crash_now', functionOffset: '0x8', resolution: { status: 'pending', reason: 'missing_so' } },
        { index: 1, moduleId: 'm2', relativePc: '0x5678', resolution: { status: 'pending', reason: 'missing_so' } },
      ],
    },
    ...overrides,
  }
}

describe('nativeTombstone', () => {
  /** 已匹配 SO 的解析失败不能提示重复上传。 */
  it('区分还原失败与缺少 SO', () => {
    /** 模拟后端解析结果超限。 */
    const sample = createNativeSample()
    sample.backtrace.frames[0].resolution = { status: 'failed', reason: 'native_output_limit' }
    expect(summarizeNativeModules(sample.modules, sample.backtrace.frames)).toContainEqual(
      expect.objectContaining({ failedCount: 1, needsUploadAttention: false, statusLabel: '还原失败 · 1 帧' }),
    )
  })

  /** 线程身份缺失、采集失败及部分值均保留在复制文本中。 */
  it('保留线程类型和寄存器采集详情', () => {
    /** 截断时保留已采集的值。 */
    const partial = buildTombstoneText(createNativeSample({
      mainThread: false,
      registers: { status: 'partial', reason: 'size_limit', truncated: true, values: { pc: '0x1' } },
    }))
    expect(partial).toContain('线程类型：后台线程')
    expect(partial).toContain('寄存器：部分采集 · 大小受限 · 已截断')
    expect(partial).toContain('pc: 0x0000000000000001')
    /** 没有寄存器值时也应说明失败原因。 */
    const unavailable = buildTombstoneText(createNativeSample({
      mainThread: undefined,
      registers: { status: 'unavailable', reason: 'permission_denied', truncated: false, values: {} },
    }))
    expect(unavailable).toContain('线程类型：主线程未知')
    expect(unavailable).toContain('寄存器：不可用 · 权限受限')
    expect(buildTombstoneText(createNativeSample())).toContain('线程类型：主线程')
  })

  /** ARM64 按 Bugly 习惯显示 r0~r30 并按数字顺序排列、补齐 16 位十六进制。 */
  it('formats arm64 registers in Bugly order with 64-bit zero padding', () => {
    const sample = createNativeSample()
    const registers = formatRegisters(sample.registers.values, sample.abi)
    expect(registers.map(item => item.label)).toEqual(['r0', 'r1', 'r2', 'r10', 'r30', 'sp', 'pc'])
    expect(registers[0].value).toBe('0xb400007c1e7b8e70')
    expect(registers[1].value).toBe('0x0000007ff05bea88')
    expect(registers[3].value).toBe('0x0000000000000006')
    expect(registers[4].value).toBe('0x00000000712b03a4')

    const lines = formatRegisterLines(sample.registers.values, sample.abi)
    expect(lines).toHaveLength(3)
    expect(lines[0]).toContain('r0: 0xb400007c1e7b8e70')
    expect(lines[0]).toContain('r2: 0x0000007aea1750c0')
    expect(lines[1]).toContain('r10: 0x0000000000000006')
    expect(lines[1]).toContain('r30: 0x00000000712b03a4')
    expect(lines[2]).toContain('pc: 0x0000007ae38968fc')
  })

  /** 32 位 ARM 补齐 8 位十六进制并保持自然顺序。 */
  it('pads 32-bit arm registers to 8 hex digits', () => {
    const registers = formatRegisters({ pc: '0x1234', r10: '0xa', r2: '0x2', r0: '0x0' }, 'armeabi-v7a')
    expect(registers).toEqual([
      { label: 'r0', value: '0x00000000' },
      { label: 'r2', value: '0x00000002' },
      { label: 'r10', value: '0x0000000a' },
      { label: 'pc', value: '0x00001234' },
    ])
  })

  /** 信号码名称在缺失时按标准 Linux 宏名补充，已有值不被覆盖。 */
  it('resolves fallback signal code names without overriding server values', () => {
    expect(resolveSignalCodeName({ number: 11, name: 'SIGSEGV', code: 1 })).toBe('SEGV_MAPERR')
    expect(resolveSignalCodeName({ number: 11, name: 'SIGSEGV', code: 1, codeName: 'CUSTOM_CODE' })).toBe('CUSTOM_CODE')
    expect(resolveSignalCodeName({ number: 5, name: 'SIGTRAP', code: 1 })).toBe('TRAP_BRKPT')
  })

  /** 完整 Tombstone 拼装头信息、信号、寄存器、回溯栈和 build id，缺失字段不伪造。 */
  it('builds complete tombstone text and compact context text', () => {
    const sample = createNativeSample()
    const event = {
      packageName: 'com.example.demo',
      occurredAt: '2026-12-15T03:49:45Z',
      diagnostics: {
        device: { status: 'ok', truncated: false, abis: ['arm64-v8a'], buildFingerprint: 'TEST/DEMO/16:user/release-keys' },
        process: { status: 'ok', truncated: false, pid: 8621, name: 'com.example.demo' },
      },
    } as unknown as CrashEventDetailResponse

    const fullText = buildTombstoneText(sample, event)
    expect(fullText).toContain('Build fingerprint: TEST/DEMO/16:user/release-keys')
    expect(fullText).toContain('ABI: arm64-v8a')
    expect(fullText).toContain('pid: 8621, tid: 32387, name: hui.performance  >>> com.example.demo <<<')
    expect(fullText).toContain('signal: 11 (SIGSEGV), code: 1 (SEGV_MAPERR) fault addr: 0x0')
    expect(fullText).toContain('r0: 0xb400007c1e7b8e70')
    expect(fullText).toContain('backtrace:')
    expect(fullText).toContain('#00 pc 0x1234 libapm_crash_demo.so (crash_now+0x8) [arm64-v8a::bb53ccf1]')
    expect(fullText).toContain('build id:')
    expect(fullText).toContain('arm64-v8a  bb53ccf1  libapm_crash_demo.so')
  })

  /** 模块按主栈还原状态分类排序，优先展示缺 SO 的业务库，系统库与其他线程靠后。 */
  it('prioritizes missing-so app modules ahead of system and auxiliary modules', () => {
    const sample = createNativeSample()
    const summaries = summarizeNativeModules(sample.modules, sample.backtrace.frames)
    expect(summaries.map(item => item.module.name)).toEqual(['libapm_crash_demo.so', 'libc.so', 'boot.oat'])
    expect(summaries[0].needsUploadAttention).toBe(true)
    expect(summaries[0].statusLabel).toBe('缺少 SO · 1 帧')
    expect(summaries[1].systemLike).toBe(true)
    expect(summaries[1].needsUploadAttention).toBe(false)
    expect(summaries[2].statusLabel).toBe('其他线程')
    expect(summaries[2].nonSoArtifact).toBe(true)
  })
})
