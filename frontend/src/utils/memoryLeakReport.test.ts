import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { groupMemoryLeakThreads, highlightedMemoryLeakMetrics, isTrackedMemoryLeakReason, parseMemoryLeakNumber } from './memoryLeakReport'

/** 本机真实报告路径由测试环境提供，不将设备数据纳入仓库。 */
const fixturePath = process.env.KOOM_REPORT_FIXTURE

describe('memoryLeakReport', () => {
  it('只接受两种组件泄漏原因的完整原文', () => {
    expect(isTrackedMemoryLeakReason('Activity Leak')).toBe(true)
    expect(isTrackedMemoryLeakReason('Fragment Leak')).toBe(true)
    for (const reason of ['activity leak', 'Fragment', 'Fragment Leak ', 'Custom Activity Leak',
      'Activity Leak, 4096', 'Bitmap Size Over Threshold, 4096', 'Primitive Array Size Over Threshold', null, undefined]) {
      expect(isTrackedMemoryLeakReason(reason)).toBe(false)
    }
  })

  it('宽松解析数值并在异常时保留原文', () => {
    expect(parseMemoryLeakNumber(' 12.5mb ')).toBe(12.5)
    expect(parseMemoryLeakNumber(0)).toBe(0)
    expect(parseMemoryLeakNumber('无法读取')).toBe('无法读取')
    expect(parseMemoryLeakNumber(undefined)).toBeNull()
  })

  it('按线程前缀分组并按数量降序排列', () => {
    const threads = Array.from({ length: 700 }, (_, index) => `Thread-${index + 2}`).join(',')
    const groups = groupMemoryLeakThreads([`${threads},binder:14737_1,binder:14737_2`])
    expect(groups[0].name).toBe('Thread')
    expect(groups[0].threads).toHaveLength(700)
    expect(groups[1]).toEqual({ name: 'binder:14737', threads: ['binder:14737_1', 'binder:14737_2'] })
    expect(groupMemoryLeakThreads({ invalid: true })).toEqual([])
  })

  it('只突出 KOOM 已知触发原因对应的指标', () => {
    expect(highlightedMemoryLeakMetrics('reason_thread_oom')).toEqual(['threadCount'])
    expect(highlightedMemoryLeakMetrics('reason_fd_oom')).toEqual(['fdCount'])
    expect(highlightedMemoryLeakMetrics('reason_fast_huge_delta')).toContain('jvmUsed')
    expect(highlightedMemoryLeakMetrics('unknown')).toEqual([])
  })

  it.skipIf(!fixturePath)('从真实 KOOM 报告解析线程组和 PSS', () => {
    const report = JSON.parse(readFileSync(fixturePath!, 'utf8')) as { runningInfo: { threadList: unknown; pss: string } }
    const threads = groupMemoryLeakThreads(report.runningInfo.threadList)
    expect(threads.find((group) => group.name === 'Thread')?.threads).toHaveLength(700)
    expect(parseMemoryLeakNumber(report.runningInfo.pss)).toBe(Number.parseFloat(report.runningInfo.pss))
    expect(parseMemoryLeakNumber('异常数值')).toBe('异常数值')
  })
})
