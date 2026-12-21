import { parseMemoryLeakFilters, toMemoryLeakApiFilters } from './memoryLeakQuery'
import { describe, expect, it } from 'vitest'
import { createDefaultMemoryMetricFilters, memoryMetricFiltersToQuery, memoryMetricQueryWarning, parseMemoryMetricFilters, toMemoryApiFilters } from './memoryQuery'

describe('memoryQuery', () => {
  it('峰值与报告只去掉首尾 ASCII 空白，保留 Unicode 空格与前导零', () => {
    /** 不换行空格、全角空格与纯 ASCII 空白分别验证。 */
    const query = { appVersion: ' \u00a000123\u00a0\t', deviceModel: '\u3000', processName: ' \t ' }
    /** 运行峰值请求。 */
    const peaks = toMemoryApiFilters(parseMemoryMetricFilters(query))
    /** 泄漏报告请求。 */
    const reports = toMemoryLeakApiFilters(parseMemoryLeakFilters(query))
    for (const filters of [peaks, reports]) {
      expect(filters.appVersion).toBe('\u00a000123\u00a0')
      expect(filters.deviceModel).toBe('\u3000')
      expect(filters.processName).toBeUndefined()
    }
  })

  it('从 URL 恢复指标、峰值时前后台和分位数，非法值回退默认值', () => {
    const filters = parseMemoryMetricFilters({ metric: 'invalid', interval: 'day', foreground: 'false', percentile: 'p95' })
    expect(filters.metric).toBe('pss')
    expect(filters.interval).toBe('day')
    expect(filters.foreground).toBe('false')
    expect(filters.percentile).toBe('p95')
  })

  it('将峰值时前后台筛选转换为 API 布尔值且不生成 32/64 位参数', () => {
    const filters = { ...createDefaultMemoryMetricFilters(new Date('2026-01-02T00:00:00Z')), foreground: 'true' as const, processName: 'worker' }
    const query = memoryMetricFiltersToQuery(filters)
    const api = toMemoryApiFilters(filters)
    expect(query.foreground).toBe('true')
    expect(api.foreground).toBe(true)
    expect(Object.keys(query).some((key) => /bit|arch/i.test(key))).toBe(false)
  })

  it('对非法地址参数回退默认时间并给出修正提示', () => {
    const filters = parseMemoryMetricFilters({ from: 'not-a-time', bitness: '64', metric: 'fd' })
    expect(filters.metric).toBe('pss')
    expect(filters.from).not.toBe('not-a-time')
    expect(memoryMetricQueryWarning({ from: 'not-a-time' })).toContain('from')
    expect(memoryMetricQueryWarning({ bitness: '64' })).toContain('bitness')
  })
})
