import { afterEach, expect, it, vi } from 'vitest'
import { issueTrackingApi } from './issueTrackingApi'

afterEach(() => vi.restoreAllMocks())

/** 验证路径编码、信号、全量提交与冲突透传。 */
it('按正式组读写并保留冲突详情', async () => {
  // 特殊字符覆盖路径分隔符和查询分隔符。
  const key = { appId: 'a/b', module: 'jvm', fingerprintVersion: 'resolved-v1', fingerprint: 'a?#' } as const
  // 模拟两次成功和一次冲突。
  const fetcher = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(new Response('[]'))
    .mockResolvedValueOnce(new Response('{}'))
    .mockResolvedValueOnce(new Response('{"code":"ISSUE_TRACKING_CONFLICT"}', { status: 409 }))
  // 调用方负责取消。
  const signal = new AbortController().signal
  // 仅写入允许的业务字段。
  const body = { status: 'OPEN', expectedVersion: 0, assigneeUserId: null, fixedVersionCode: null,
    fixedBuildId: null, fixedAppVersion: null, note: null } as const
  await issueTrackingApi.members(key.appId, signal)
  await issueTrackingApi.get(key, signal)
  await expect(issueTrackingApi.put(key, body, signal)).rejects.toMatchObject({ status: 409, code: 'ISSUE_TRACKING_CONFLICT' })
  // 两次请求必须使用同一路径。
  const path = '/api/v1/apps/a%2Fb/issues/jvm/resolved-v1/a%3F%23/tracking'
  expect(fetcher.mock.calls.map(call => call[0])).toEqual(['/api/v1/apps/a%2Fb/members', path, path])
  expect(fetcher.mock.calls.every(call => call[1]?.signal === signal)).toBe(true)
  expect(fetcher.mock.calls[2][1]).toMatchObject({ method: 'PUT', body: JSON.stringify(body) })
})

/** 读取错误体时被取消的旧请求不能清理新会话，当前请求的 401 仍须通知全局。 */
it.each([true, false])('读取 401 时取消状态为 %s，按请求有效性通知登录失效', async (cancelled) => {
  // 让取消发生在收到响应头之后、读取错误体结束之前。
  const controller = new AbortController()
  // 模拟浏览器在取消时终止错误体读取。
  const response = new Response(null, { status: 401 })
  vi.spyOn(response, 'json').mockImplementation(async () => {
    if (cancelled) {
      controller.abort()
      throw new DOMException('已取消', 'AbortError')
    }
    return { code: 'AUTH_REQUIRED' }
  })
  vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(response)
  // 监听真实 HTTP 模块的会话失效事件。
  const expired = vi.fn()
  window.addEventListener('apm:auth-expired', expired)
  try {
    await expect(issueTrackingApi.members('app', controller.signal)).rejects.toMatchObject({ status: 401 })
    expect(expired).toHaveBeenCalledTimes(cancelled ? 0 : 1)
  } finally {
    window.removeEventListener('apm:auth-expired', expired)
  }
})
