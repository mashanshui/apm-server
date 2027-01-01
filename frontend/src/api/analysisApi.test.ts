import { afterEach, expect, it, vi } from 'vitest'
import { analysisApi } from './analysisApi'

/** 各用例只使用各自的模拟 HTTP 响应。 */
afterEach(() => { vi.restoreAllMocks() })

/** 同一 ID 必须走当前类型的历史接口，并禁止浏览器缓存。 */
it.each(['crash', 'anr', 'jank', 'memory-leak'] as const)('查询 %s 事件的指定报告页', async eventType => {
  const request = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json([])) // 网络边界。
  await analysisApi.list('app', eventType, 'same', 2)
  expect(request).toHaveBeenCalledWith(
    `/api/v1/apps/app/${eventType}/events/same/analysis-reports?page=2&size=20`,
    expect.objectContaining({ cache: 'no-store', credentials: 'include' }),
  )
})

/** 主报告与挂接记录的元数据和正文都须独立验证。 */
it('拒绝旧版本、错误工具版本及跨事件的修复记录', async () => {
  const request = vi.spyOn(globalThis, 'fetch') // 每次只篡改一处。
  const identity = { eventType: 'anr', eventId: 'event', schemaVersion: 6, appId: 'a', reportId: 'r' } // 当前事件。
  const result = { ...identity, evidenceId: 'e', execution: { toolVersion: '0.7.0' } } // 有效正文。
  const report = { ...identity, evidenceId: 'e', result } // 有效主报告。
  for (const invalid of [
    { schemaVersion: 5 }, { eventType: 'jank' }, { execution: { toolVersion: '0.6.0' } },
  ]) {
    for (const item of [
      { ...report, result: { ...result, ...invalid } },
      { ...report, repairs: [{ ...identity, result: { ...result, ...invalid } }] },
    ]) {
      request.mockResolvedValueOnce(Response.json([item]))
      await expect(analysisApi.list('a', 'anr', 'event')).rejects.toMatchObject({ code: 'PROTOCOL_INVALID' })
    }
  }
})
