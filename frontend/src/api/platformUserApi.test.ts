import { afterEach, expect, it, vi } from 'vitest'
import { platformUserApi as api } from './platformUserApi'

afterEach(() => { vi.unstubAllGlobals() })

/** 验证真实 HTTP 包装层。 */
it('编码平台查询、写入路径并传递冲突', async () => {
  /** 模拟传输。 */
  const send = vi.fn().mockImplementation(async () => new Response('{}'))
  vi.stubGlobal('fetch', send)
  /** 取消信号。 */
  const signal = new AbortController().signal
  await api.list({ query: 'A+B', status: 'ACTIVE', page: 2 }, signal)
  await api.create('a@example.org', '甲', 'sample-pass')
  await api.rename('a/b', '乙')
  await api.reset('a/b', 'next-pass')
  await api.status('a/b', 'DISABLED')
  expect(send.mock.calls.map(([url, opts]) => [url, opts.method])).toEqual([
    ['/api/v1/admin/users?page=2&size=20&query=A%2BB&status=ACTIVE', 'GET'],
    ['/api/v1/admin/users', 'POST'], ['/api/v1/admin/users/a%2Fb', 'PATCH'],
    ['/api/v1/admin/users/a%2Fb/reset-password', 'POST'], ['/api/v1/admin/users/a%2Fb/status', 'PATCH'],
  ])
  expect(send.mock.calls[0][1].signal).toBe(signal)
  send.mockResolvedValueOnce(new Response('{"code":"USER_EMAIL_CONFLICT"}', { status: 409 }))
  await expect(api.create('a@example.org', '甲', 'sample-pass')).rejects.toMatchObject({ code: 'USER_EMAIL_CONFLICT' })
})
