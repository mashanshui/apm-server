import { afterEach, expect, it, vi } from 'vitest'
import { appMemberApi as api } from './appMemberApi'

afterEach(() => { vi.unstubAllGlobals() })

/** 轻量指派路径不得用于管理查询。 */
it('编码成员路径、过滤项并传递失权错误', async () => {
  /** 模拟传输。 */
  const send = vi.fn().mockImplementation(async () => new Response('{}'))
  vi.stubGlobal('fetch', send)
  /** 应用路径。 */
  const base = '/api/v1/apps/a%2Fb/members'
  await api.list('a/b', { query: 'a&b', role: 'VIEWER', status: 'ACTIVE', page: 1 })
  await api.add('a/b', 'a@example.org', 'ADMIN')
  await api.change('a/b', 'u?', 'VIEWER')
  await api.remove('a/b', 'u?')
  expect(send.mock.calls.map(([url, opts]) => [url, opts.method])).toEqual([
    [base + '/manage?page=1&size=20&query=a%26b&status=ACTIVE&role=VIEWER', 'GET'],
    [base, 'POST'], [base + '/u%3F', 'PATCH'], [base + '/u%3F', 'DELETE'],
  ])
  send.mockResolvedValueOnce(new Response('{}', { status: 403 }))
  await expect(api.remove('a', 'u')).rejects.toMatchObject({ status: 403 })
})
