import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { ApiError } from '../api/http'
import { issueTrackingApi } from '../api/issueTrackingApi'
import type { IssueTracking } from '../types/issueTracking'
import IssueTrackingPanel from './IssueTrackingPanel.vue'

enableAutoUnmount(afterEach)
vi.mock('../api/issueTrackingApi', () => ({ issueTrackingApi: { get: vi.fn(), put: vi.fn(), members: vi.fn() } }))
/** 正式测试问题。 */
const issue = { appId: 'app', module: 'anr', fingerprintVersion: 'anr-v1', fingerprint: 'a'.repeat(64) } as const
/** 当前样本。 */
const props = { issue, role: 'DEVELOPER', sample: { appVersion: '2', versionCode: 5, buildId: 'b' } }
/** 默认处理状态。 */
const value: IssueTracking = { ...issue, tracked: false, version: 0, status: 'OPEN', assignee: null, note: null,
  fixedAppVersion: null, fixedVersionCode: null, fixedBuildId: null, resolvedAt: null, updatedAt: null,
  updatedBy: null, historyTotal: 0, history: [] }
/** 可指派成员。 */
const actor = { userId: 'u', displayName: '开发者', role: 'DEVELOPER', assignable: true }

beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(issueTrackingApi.get).mockResolvedValue(value)
  vi.mocked(issueTrackingApi.members).mockResolvedValue([actor, { ...actor, userId: 'v', displayName: '观察者', assignable: false }])
})

/** 保存、指派、版本提示与变更历史。 */
it('保存后立即刷新版本与历史', async () => {
  // 服务端确认后的新快照。
  const after = { status: 'RESOLVED', note: '已处理', assigneeUserId: 'u', fixedAppVersion: '2', fixedBuildId: 'b',
    fixedVersionCode: 5, resolvedAt: '2026-12-01T00:00:00Z' } as const
  vi.mocked(issueTrackingApi.put).mockResolvedValue({ ...value, ...after, version: 1, tracked: true, historyTotal: 1,
    assignee: { ...actor, active: true, member: true },
    history: [{ id: 1, action: 'CREATED', actor, createdAt: after.resolvedAt, before: null, after }] })
  // 可写面板。
  const wrapper = mount(IssueTrackingPanel, { props })
  await flushPromises()
  expect(wrapper.text()).not.toContain('观察者')
  await wrapper.get('select').setValue('RESOLVED')
  expect(wrapper.text()).toContain('待核实')
  await wrapper.findAll('select')[1].setValue('u')
  await wrapper.get('button[type=button]').trigger('click')
  expect(wrapper.text()).not.toContain('待核实')
  await wrapper.get('textarea').setValue('已处理')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(issueTrackingApi.put).toHaveBeenCalledWith(issue, { expectedVersion: 0, status: 'RESOLVED', assigneeUserId: 'u',
    fixedAppVersion: '2', fixedVersionCode: 5, fixedBuildId: 'b', note: '已处理' }, expect.any(AbortSignal))
  expect(wrapper.get('article').text()).toContain('已处理')
  expect(wrapper.text()).toContain('已保存')
})

/** 失败时不能未经确认清除草稿。 */
it.each([[409, '其他成员'], [403, '权限不足']] as const)('保留草稿直至显式重载 %s', async (status, message) => {
  vi.mocked(issueTrackingApi.put).mockRejectedValue(new ApiError({ status, message: '失败' }))
  // 模拟存在未保存修改的用户。
  const wrapper = mount(IssueTrackingPanel, { props })
  await flushPromises()
  await wrapper.get('textarea').setValue('草稿')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(wrapper.text()).toContain(message)
  expect(wrapper.get('textarea').element.value).toBe('草稿')
  vi.mocked(issueTrackingApi.get).mockResolvedValue({ ...value, note: '最新' })
  await wrapper.get('[role=alert] button').trigger('click')
  await flushPromises()
  expect(wrapper.get('textarea').element.value).toBe('最新')
})

/** 非正式归组不加载，查看者无写入口。 */
it('限制非正式组与查看者', async () => {
  // 先展示不支持的归组。
  const wrapper = mount(IssueTrackingPanel, { props: { issue: null, role: 'VIEWER' } })
  expect(wrapper.text()).toContain('暂不支持')
  expect(issueTrackingApi.get).not.toHaveBeenCalled()
  await wrapper.setProps({ issue })
  await flushPromises()
  expect(wrapper.text()).toContain('只读')
  expect(wrapper.find('form').exists()).toBe(false)
})

/** 即使客户端忽略取消，旧请求也不能污染新问题或恢复失效会话。 */
it('切换应用、问题和会话时隔离迟到的读写结果', async () => {
  // 旧请求的手动完成器。
  let finish!: (result: IssueTracking) => void
  vi.mocked(issueTrackingApi.get).mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  // 当前组件实例跨问题复用。
  const wrapper = mount(IssueTrackingPanel, { props })
  await wrapper.setProps({ issue: { ...issue, appId: 'other' } })
  finish({ ...value, note: '旧应用' })
  await flushPromises()
  expect(vi.mocked(issueTrackingApi.get).mock.calls[0][1]?.aborted).toBe(true)
  expect(wrapper.get('textarea').element.value).toBe('')
  await wrapper.get('textarea').setValue('旧问题')
  await wrapper.setProps({ issue: { ...issue, appId: 'other', fingerprint: 'b'.repeat(64) } })
  await flushPromises()
  expect(wrapper.get('textarea').element.value).toBe('')
  vi.mocked(issueTrackingApi.put).mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  await wrapper.get('form').trigger('submit')
  window.dispatchEvent(new Event('apm:auth-expired'))
  finish({ ...value, note: '旧会话' })
  await flushPromises()
  expect(wrapper.find('form').exists()).toBe(false)
  expect(wrapper.text()).not.toContain('开发者')
})

/** 核验提醒不阻止无构建、无版本码的已解决提交。 */
it('已解决未填版本码时显示提示并允许保存', async () => {
  // 仅由服务端写入解决时间。
  const resolvedAt = '2026-12-01T01:00:00Z'
  vi.mocked(issueTrackingApi.put).mockResolvedValue({ ...value, status: 'RESOLVED', tracked: true, version: 1, resolvedAt })
  // 测试实际提交路径，避免只检查提示文字。
  const wrapper = mount(IssueTrackingPanel, { props })
  await flushPromises()
  await wrapper.get('select').setValue('RESOLVED')
  expect(wrapper.text()).toContain('待核实')
  expect(wrapper.get<HTMLButtonElement>('button[type=submit]').element.disabled).toBe(false)
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(issueTrackingApi.put).toHaveBeenCalledWith(issue, {
    expectedVersion: 0, status: 'RESOLVED', assigneeUserId: null, fixedAppVersion: null,
    fixedVersionCode: null, fixedBuildId: null, note: null,
  }, expect.any(AbortSignal))
  expect(wrapper.text()).toContain('已保存')
  expect(wrapper.text()).toContain('解决时间')
})
