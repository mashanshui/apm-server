import { afterEach, describe, expect, it, vi } from 'vitest'
import { buildQueryParams, crashApi, requireCurrentCrash } from './crashApi'

afterEach(() => {
  vi.restoreAllMocks()
})

describe('crashApi', () => {
  it('页码模式剔除游标和页长，拒绝缺少分母的响应', async () => {
    /** 模拟只有问题行的旧响应。 */
    const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({ issues: [] })))
    vi.stubGlobal('fetch', fetchMock)
    await expect(crashApi.issuePage('demo', { limit: 50, cursor: 'old', channel: 'prod' },
      { page: 3, sortBy: 'eventCount', order: 'asc' })).rejects.toThrow('协议错误')
    /** 实际请求的参数。 */
    const params = new URL(fetchMock.mock.calls[0][0], 'https://example.invalid').searchParams
    expect(Object.fromEntries(params)).toEqual({ channel: 'prod', page: '3', sortBy: 'eventCount', order: 'asc' })
  })

  it('builds supported query parameters and omits empty values', () => {
    const params = buildQueryParams({
      from: '2026-08-19T00:00:00Z',
      to: '2026-08-19T01:00:00Z',
      appVersion: '3.2.0',
      channel: '',
      limit: 50,
      timeoutMs: 2000,
    })

    expect(params.toString()).toContain('from=2026-08-19T00%3A00%3A00Z')
    expect(params.get('appVersion')).toBe('3.2.0')
    expect(params.get('channel')).toBeNull()
    expect(params.get('limit')).toBe('50')
  })

  it('scopes requests to the app without sending an ingest key', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({
      appId: 'demo-app',
      from: '2026-08-19T00:00:00Z',
      to: '2026-08-19T01:00:00Z',
      stats: {
        startedSessions: 1,
        crashEvents: 0,
        crashedSessions: 0,
        affectedDevices: 0,
        crashRatePer1000Sessions: 0,
        crashFreeSessionRate: 1,
        status: 'ok',
      },
      dataSource: 'memory',
    }), { status: 200, headers: { 'Content-Type': 'application/json' } }))
    vi.stubGlobal('fetch', fetchMock)

    await crashApi.overview('demo/app', { limit: 50 })

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit]
    expect(url).toContain('/api/v1/apps/demo%2Fapp/crashes/overview?limit=50')
    expect((init.headers as Record<string, string>)['X-App-Id']).toBeUndefined()
    expect((init.headers as Record<string, string>)['X-App-Key']).toBeUndefined()
    expect(init.credentials).toBe('include')
  })

  it('passes the trend interval as a dedicated query parameter', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({
      appId: 'demo-app',
      from: '2026-08-19T00:00:00Z',
      to: '2026-08-19T01:00:00Z',
      interval: 'day',
      points: [],
      dataSource: 'memory',
    }), { status: 200, headers: { 'Content-Type': 'application/json' } }))
    vi.stubGlobal('fetch', fetchMock)

    await crashApi.trend('demo-app', {}, 'day')

    expect(String(fetchMock.mock.calls[0][0])).toContain('interval=day')
  })

  it('converts a forbidden or missing resource into a safe error', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({
      code: 'EVENT_NOT_FOUND',
      message: 'Crash 事件不存在',
    }), { status: 404, headers: { 'Content-Type': 'application/json' } })))

    await expect(crashApi.event('demo-app', 'event-404')).rejects.toMatchObject({
      status: 404,
      code: 'EVENT_NOT_FOUND',
      message: 'Crash 事件不存在',
    })
  })
  /** 不转换旧详情或无实际来源的成功结果。 */
  it.each([
    {rawCrash:{},symbolicationStatus:'raw_only'},
    {symbolicationStatus:'symbolicated',groupingKind:'resolved',crashKind:'jvm',fatal:true,stack:{format:'retrace_text',content:'a'}},
    {symbolicationStatus:'pending',groupingKind:'temporary',crashKind:'jvm',fatal:true,stack:{format:'retrace_text',content:'a'}},
  ])('rejects unsupported detail contracts', value => {
    expect(()=>requireCurrentCrash(value as never)).toThrow('协议错误')
  })

  /** 诊断允许空帧和数值零，但不接受未知状态、格式或重复线程身份。 */
  it('validates current diagnostics without losing zero values', () => {
    const detail = {
      symbolicationStatus: 'pending', groupingKind: 'temporary', crashKind: 'jvm', fatal: true,
      stack: { format: 'raw_chain', content: { kind: 'jvm', fatal: true, throwableChain: [{ type: 'E', frames: [] }] } },
      diagnostics: {
        crashedThread: { status: 'ok', truncated: false, javaId: '1', name: 'same', state: 'RUNNABLE', systemTid: 42 },
        otherThreads: { status: 'ok', truncated: false, observedCount: 2, omittedCount: 0, threads: [
          { javaId: '2', name: 'same', state: 'WAITING', priority: 5, daemon: true, mainThread: true,
            truncated: false, symbolicationStatus: 'not_applicable', stack: { format: 'raw_frames', content: [] } },
          { javaId: '3', name: 'same', state: 'WAITING', priority: 5, daemon: false, mainThread: false,
            truncated: false, symbolicationStatus: 'failed', symbolicationReason: 'timeout',
            stack: { format: 'raw_frames', content: [{ className: 'A', methodName: 'run', lineNumber: 0 }] } },
        ] },
        logcat: { status: 'ok', truncated: false, main: { status: 'ok', truncated: false, lines: [] } },
        memory: { status: 'ok', truncated: false, javaHeapUsedBytes: 0 },
        openFiles: { status: 'ok', truncated: false, count: 0, entries: [] },
        process: { status: 'ok', truncated: false, pid: 42, foreground: false },
        device: { status: 'ok', truncated: false, apiLevel: 29, abis: [] },
      },
    }
    expect(requireCurrentCrash({ ...detail, rawStack: detail.stack.content } as never).rawStack).toEqual(detail.stack.content)
    expect(() => requireCurrentCrash({ ...detail, rawStack: { ...detail.stack.content, throwableChain: [null] } } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, diagnostics: { ...detail.diagnostics, otherThreads: {
      ...detail.diagnostics.otherThreads, threads: [{ ...detail.diagnostics.otherThreads.threads[1], rawFrames: [null] }],
    } } } as never)).toThrow('协议错误')
    expect(requireCurrentCrash(detail as never).diagnostics?.memory?.javaHeapUsedBytes).toBe(0)
    expect(requireCurrentCrash({ ...detail, diagnostics: null } as never).diagnostics).toBeNull()
    expect(() => requireCurrentCrash({ ...detail, diagnostics: { ...detail.diagnostics, memory: { status: 'unknown', truncated: false } } } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, diagnostics: { ...detail.diagnostics, otherThreads: {
      ...detail.diagnostics.otherThreads, threads: [{ ...detail.diagnostics.otherThreads.threads[0], stack: { format: 'future', content: [] } }],
    } } } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, diagnostics: { ...detail.diagnostics, otherThreads: {
      ...detail.diagnostics.otherThreads, threads: [{ ...detail.diagnostics.otherThreads.threads[0], javaId: '1' }],
    } } } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, diagnostics: { ...detail.diagnostics, openFiles: { status: 'ok', truncated: false, count: -1, entries: [] } } } as never)).toThrow('协议错误')
  })

  /** Native 保留 64 位和零地址，拒绝混合来源、悬空模块及未知线程关系。 */
  it('validates native detail and independent thread identities', () => {
    /** 未还原的物理帧仍必须携带独立等待状态。 */
    const pending = { status: 'pending', reason: 'missing_so' }
    const native = {
      abi: 'arm64-v8a', systemTid: 7, signal: { number: 11, name: 'SIGSEGV', code: 1, faultAddress: '0x0' },
      registers: { status: 'ok', truncated: false, values: { pc: '0xffffffffffffffff' } },
      modules: [{ id: 'm1', name: 'liba.so', abi: 'arm64-v8a', elfBuildId: 'abcdef12' }],
      backtrace: { status: 'ok', truncated: false, frames: [{ index: 0, moduleId: 'm1', relativePc: '0x11', resolution: pending }] },
      javaStack: { status: 'unavailable', reason: 'unsupported', truncated: false,
        symbolicationStatus: 'not_applicable', symbolicationReason: 'empty', stack: { format: 'raw_frames', content: [] } },
    }
    const diagnostics = {
      crashedThread: { status: 'ok', truncated: false, systemTid: 7, name: 'same' },
      otherThreads: { status: 'ok', truncated: false, threads: [{ javaId: '9', name: 'same', state: 'RUNNABLE', priority: 5,
        daemon: false, mainThread: false, truncated: false, relationToCrash: 'unknown', symbolicationStatus: 'not_applicable',
        stack: { format: 'raw_frames', content: [] } }] },
      nativeThreads: { status: 'ok', truncated: false, threads: [{ systemTid: 8, name: 'same', mainThread: true,
        backtrace: { status: 'ok', truncated: false, frames: [{ index: 0, moduleId: 'm1', relativePc: '0x0', resolution: pending }] } }] },
    }
    const detail = { crashKind: 'native', fatal: true, symbolicationStatus: 'pending', groupingKind: 'temporary',
      symbolicationReason: 'missing_so', nativeFrameCounts: { symbolicated: 0, pending: 1, failed: 0, notApplicable: 0 },
      stack: { format: 'native_stack', content: native }, diagnostics }
    const accepted = requireCurrentCrash(detail as never)
    expect(accepted.stack.format === 'native_stack' && accepted.stack.content.signal.faultAddress).toBe('0x0')
    expect(accepted.stack.format === 'native_stack' && accepted.stack.content.registers.values.pc).toBe('0xffffffffffffffff')
    expect(() => requireCurrentCrash({ ...detail, stack: { format: 'raw_native', content: native } } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, symbolFileId: 'mapping' } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, stack: { ...detail.stack, content: { ...native,
      backtrace: { ...native.backtrace, frames: [{ index: 0, moduleId: 'missing', relativePc: '0x0', resolution: pending }] } } } } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, diagnostics: { ...diagnostics, nativeThreads: { ...diagnostics.nativeThreads,
      threads: [{ ...diagnostics.nativeThreads.threads[0], systemTid: 7 }] } } } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, diagnostics: { ...diagnostics, otherThreads: { ...diagnostics.otherThreads,
      threads: [{ ...diagnostics.otherThreads.threads[0], relationToCrash: undefined }] } } } as never)).toThrow('协议错误')
    const noFrames = { ...native, modules: [], backtrace: { status: 'unavailable', reason: 'io_error', truncated: false, frames: [] } }
    expect(requireCurrentCrash({ ...detail, symbolicationReason: 'capture_stack_unavailable',
      nativeFrameCounts: { symbolicated: 0, pending: 0, failed: 0, notApplicable: 0 },
      stack: { format: 'native_stack', content: noFrames }, diagnostics: null } as never).stack.format).toBe('native_stack')
  })

  /** 结构化 Native 允许主栈成功而辅助栈等待，拒绝错误来源和非法地址。 */
  it('validates structured native frames and source types', () => {
    const source = { type: 'NATIVE_SO', symbolFileId: '11111111-1111-4111-8111-111111111111', revision: 1, sha256: 'a'.repeat(64) }
    const resolution = { status: 'symbolicated', reason: null, inline: [{ function: 'f', file: null, line: null, column: null }],
      source, attemptedSource: source, processedAt: '2026-11-12T00:00:00Z', retryAt: null }
    const native = { abi: 'arm64-v8a', systemTid: 7, signal: { number: 11, name: 'SIGSEGV', code: 1, faultAddress: '0x0' },
      registers: { status: 'ok', truncated: false, values: { pc: '0xffffffffffffffff' } },
      modules: [{ id: 'm', name: 'lib.so', abi: 'arm64-v8a', elfBuildId: 'abcd' }],
      backtrace: { status: 'ok', truncated: false, frames: [{ index: 0, moduleId: 'm', relativePc: '0x1', resolution }] }, javaStack: null }
    const detail = { crashKind: 'native', fatal: true, symbolicationStatus: 'symbolicated', groupingKind: 'temporary',
      symbolFileId: null, symbolFileRevision: null, symbolFileSha256: null, processedAt: '2026-11-12T00:00:00Z',
      nativeFrameCounts: { symbolicated: 1, pending: 0, failed: 0, notApplicable: 0 },
      stack: { format: 'native_stack', content: native }, diagnostics: null }
    expect(requireCurrentCrash(detail as never).stack.format).toBe('native_stack')
    expect(() => requireCurrentCrash({ ...detail, stack: { ...detail.stack, content: { ...native,
      backtrace: { ...native.backtrace, frames: [{ ...native.backtrace.frames[0], resolution: { ...resolution, source: null } }] } } } } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, stack: { ...detail.stack, content: { ...native,
      backtrace: { ...native.backtrace, frames: [{ ...native.backtrace.frames[0], relativePc: '0x00' }] } } } } as never)).toThrow('协议错误')
    expect(() => requireCurrentCrash({ ...detail, stack: { ...detail.stack, content: { ...native,
      backtrace: { ...native.backtrace, frames: [{ ...native.backtrace.frames[0], resolution: { ...resolution, source: { ...source, type: 'MAPPING' } } }] } } } } as never)).toThrow('协议错误')
  })

})
