import { beforeEach, describe, expect, it, vi } from 'vitest'
import { buildMemoryLeakQueryParams, memoryLeakApi } from './memoryLeakApi'

describe('memoryLeakApi', () => {
  beforeEach(() => vi.restoreAllMocks())

  it('为问题和趋势端点分别使用参数白名单', async () => {
    // 每次请求都返回独立的 Response，避免第一个请求读取 body 后影响第二个请求。
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => (
      new Response(JSON.stringify({ status: 'ok' }), { status: 200 })
    ))
    const filters = { page: 2, pageSize: 50, sort: 'affectedDevices' as const, order: 'asc' as const, interval: '5m' as const, keyword: '<Activity>' }
    expect(buildMemoryLeakQueryParams(filters).toString()).toContain('page=2')
    expect(buildMemoryLeakQueryParams(filters).toString()).not.toContain('interval=')
    expect(buildMemoryLeakQueryParams(filters, 'trend').toString()).toContain('interval=5m')
    expect(buildMemoryLeakQueryParams(filters, 'trend').toString()).not.toContain('page=')
    await memoryLeakApi.issues('app/a', filters)
    await memoryLeakApi.trend('app/a', filters)
    expect(String(fetchMock.mock.calls[0][0])).toContain('/api/v1/apps/app%2Fa/memory-leaks/issues')
    expect(String(fetchMock.mock.calls[1][0])).toContain('/api/v1/apps/app%2Fa/memory-leaks/trend')
    expect(String(fetchMock.mock.calls[1][0])).toContain('interval=5m')
    expect(String(fetchMock.mock.calls[1][0])).not.toContain('page=')
  })

  it('编码报告路径并只发送报告列表允许的公共参数', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response('{}', { status: 200 }))
    const filters = { from: '2026-01-01T00:00:00Z', page: 2, pageSize: 20, signature: '重复', keyword: 'a&b', sort: 'occurrences' as const, interval: 'hour' as const }
    await memoryLeakApi.reports('app/a', 'sig/a?', filters)
    await memoryLeakApi.report('app/a', 'event/a?')
    const listUrl = String(fetchMock.mock.calls[0][0])
    expect(listUrl).toContain('/apps/app%2Fa/memory-leaks/issues/sig%2Fa%3F/reports?')
    expect(listUrl).toContain('page=2')
    expect(listUrl).toContain('keyword=a%26b')
    expect(listUrl).not.toMatch(/signature=|sort=|interval=/)
    expect(String(fetchMock.mock.calls[1][0])).toBe('/api/v1/apps/app%2Fa/memory-leaks/reports/event%2Fa%3F')
  })

  /** 应用列表保留路径筛选并剔除问题列表专属的排序和趋势参数。 */
  it('应用报告列表发送完整公共筛选和分页', async () => {
    /** 捕获应用级请求 URL。 */
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response('{}', { status: 200 }))
    /** 筛选包含特殊签名及不属于报告列表的参数。 */
    const filters = { from: '2026-01-01T00:00:00Z', page: 3, pageSize: 50, signature: 'a/b', keyword: 'x&y',
      dumpReason: 'manual', sort: 'occurrences' as const, interval: 'hour' as const }
    await memoryLeakApi.allReports('app/a', filters)
    /** 编码后的请求路径和查询字符串。 */
    const url = String(fetchMock.mock.calls[0][0])
    expect(url).toContain('/apps/app%2Fa/memory-leaks/reports?')
    expect(url).toContain('signature=a%2Fb')
    expect(url).toContain('keyword=x%26y')
    expect(url).toContain('dumpReason=manual')
    expect(url).toContain('page=3')
    expect(url).not.toMatch(/sort=|interval=/)
  })
})
