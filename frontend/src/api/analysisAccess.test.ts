import { expect, it, vi } from 'vitest'
import { requestJson } from './http'

/** 只通知有效分析请求的应用级失权，不误伤其他区域。 */
it('区分应用失权、事件缺失、取消和非分析请求', async () => {
  /** 只记录失权事件的次数。 */
  const denied = vi.fn()
  /** 可切换后端状态。 */
  const fetchMock = vi.spyOn(globalThis, 'fetch')
  window.addEventListener('apm:analysis-denied', denied)
  try {
    for (const [path, code, status, aborted] of [
      ['crashes/events/x/analysis-reports', 'FORBIDDEN', 403, false],
      ['crashes/events/x', 'EVENT_NOT_FOUND', 404, false],
      ['janks/issues', 'APP_NOT_FOUND', 404, true],
      ['settings/update', 'FORBIDDEN', 403, false],
      ['memory-metrics/runs', 'APP_NOT_FOUND', 404, false],
      ['anrs/trend', 'FORBIDDEN', 403, false],
    ] as const) {
      fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ code }), { status }))
      await expect(requestJson('/api/v1/apps/example/' + path, { signal: aborted ? AbortSignal.abort() : undefined })).rejects.toMatchObject({ code })
    }
    expect(denied).toHaveBeenCalledTimes(3)
  } finally {
    window.removeEventListener('apm:analysis-denied', denied)
    fetchMock.mockRestore()
  }
})
