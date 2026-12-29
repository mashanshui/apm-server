import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { ApiError } from '../api/http'
import { issueTrackingApi } from '../api/issueTrackingApi'
import type { IssueTracking } from '../types/issueTracking'
import { notApplicable } from '../views/issueTrackingTestSupport'
import IssueTrackingPanel from './IssueTrackingPanel.vue'

enableAutoUnmount(afterEach)
vi.mock('../api/issueTrackingApi', () => ({ issueTrackingApi: { get: vi.fn(), put: vi.fn(), members: vi.fn() } }))
/** 正式测试问题。 */
const issue = { appId: 'app', module: 'anr', fingerprintVersion: 'anr-v1', fingerprint: 'a'.repeat(64) } as const
/** 当前样本。 */
const props = { issue, role: 'DEVELOPER', sample: { appVersion: '2', versionCode: 5, buildId: 'b' } }
/** 默认处理状态。 */
const value: IssueTracking = { ...issue, tracked: false, version: 0,
  fixVerification: notApplicable,
  status: 'OPEN', assignee: null, note: null,
  fixedAppVersion: null, fixedVersionCode: null, fixedBuildId: null, resolvedAt: null, updatedAt: null,
  updatedBy: null, historyTotal: 0, history: [] }
/** 可指派成员。 */
const actor = { userId: 'u', displayName: '开发者', role: 'DEVELOPER', assignable: true }

beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(issueTrackingApi.get).mockResolvedValue(value)
  vi.mocked(issueTrackingApi.members).mockResolvedValue([actor, { ...actor, userId: 'v', displayName: '观察者', assignable: false }])
})

/** 默认收拢为紧凑摘要条，点击编辑处理后行内展开，保存后刷新版本、历史并自动收拢。 */
it('默认收拢为紧凑摘要条，展开编辑保存后立即刷新版本与历史并收起表单', async () => {
  const after = { status: 'RESOLVED', note: '已处理', assigneeUserId: 'u', fixedAppVersion: '2', fixedBuildId: 'b',
    fixedVersionCode: 5, resolvedAt: '2026-12-01T00:00:00Z' } as const
  vi.mocked(issueTrackingApi.put).mockResolvedValue({ ...value, ...after, version: 1, tracked: true, historyTotal: 1,
    assignee: { ...actor, active: true, member: true },
    history: [{ id: 1, action: 'CREATED', actor, createdAt: after.resolvedAt, before: null, after }] })
  const wrapper = mount(IssueTrackingPanel, { props })
  await flushPromises()
  // 默认收拢为紧凑摘要条，不渲染编辑表单。
  expect(wrapper.find('section.tracking form').exists()).toBe(false)
  expect(wrapper.get('.tracking-toggle-btn').text()).toBe('编辑处理')
  expect(wrapper.find('details').exists()).toBe(false)

  // 点击编辑处理后在当前面板行内展开表单。
  await wrapper.get('.tracking-toggle-btn').trigger('click')
  expect(wrapper.find('section.tracking form').exists()).toBe(true)
  expect(wrapper.text()).toContain('暂无变更记录')
  expect(wrapper.text()).not.toContain('观察者')
  expect(wrapper.text()).toContain('开发者 · 开发者')
  await wrapper.get('select').setValue('RESOLVED')
  expect(wrapper.text()).toContain('待核实')
  await wrapper.findAll('select')[1].setValue('u')
  await wrapper.get('.tracking-sample-btn').trigger('click')
  expect(wrapper.text()).not.toContain('待核实')
  await wrapper.get('textarea').setValue('已处理')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(issueTrackingApi.put).toHaveBeenCalledWith(issue, { expectedVersion: 0, status: 'RESOLVED', assigneeUserId: 'u',
    fixedAppVersion: '2', fixedVersionCode: 5, fixedBuildId: 'b', note: '已处理' }, expect.any(AbortSignal))
  expect(wrapper.find('section.tracking form').exists()).toBe(false)
  expect(wrapper.get('details.history').attributes('open')).toBeUndefined()
  expect(wrapper.get('article').text()).toContain('已处理')
  expect(wrapper.text()).toContain('已保存')
})

/** 失败时不能未经确认清除草稿，且保持表单展开。 */
it.each([[409, '其他成员'], [403, '权限不足']] as const)('保留草稿直至显式重载 %s', async (status, message) => {
  vi.mocked(issueTrackingApi.put).mockRejectedValue(new ApiError({ status, message: '失败' }))
  const wrapper = mount(IssueTrackingPanel, { props })
  await flushPromises()
  await wrapper.get('.tracking-toggle-btn').trigger('click')
  await wrapper.get('textarea').setValue('草稿')
  await wrapper.get('form').trigger('submit')
  await flushPromises()
  expect(wrapper.text()).toContain(message)
  expect(wrapper.find('form').exists()).toBe(true)
  expect(wrapper.get('textarea').element.value).toBe('草稿')
  vi.mocked(issueTrackingApi.get).mockResolvedValue({ ...value, note: '最新' })
  await wrapper.get('[role=alert] button').trigger('click')
  await flushPromises()
  await wrapper.get('.tracking-toggle-btn').trigger('click')
  expect(wrapper.get('textarea').element.value).toBe('最新')
})

/** 非正式归组不加载，查看者无写入口。 */
it('限制非正式组与查看者', async () => {
  const wrapper = mount(IssueTrackingPanel, { props: { issue: null, role: 'VIEWER' } })
  expect(wrapper.text()).toContain('暂不支持')
  expect(issueTrackingApi.get).not.toHaveBeenCalled()
  await wrapper.setProps({ issue })
  await flushPromises()
  expect(wrapper.text()).toContain('只读')
  expect(wrapper.find('.tracking-toggle-btn').exists()).toBe(false)
  expect(wrapper.find('form').exists()).toBe(false)
})

/** 即使客户端忽略取消，旧请求也不能污染新问题或恢复失效会话。 */
it('切换应用、问题和会话时隔离迟到的读写结果', async () => {
  let finish!: (result: IssueTracking) => void
  vi.mocked(issueTrackingApi.get).mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  const wrapper = mount(IssueTrackingPanel, { props })
  await wrapper.setProps({ issue: { ...issue, appId: 'other' } })
  finish({ ...value, note: '旧应用' })
  await flushPromises()
  expect(vi.mocked(issueTrackingApi.get).mock.calls[0][1]?.aborted).toBe(true)
  await wrapper.get('.tracking-toggle-btn').trigger('click')
  expect(wrapper.get('textarea').element.value).toBe('')
  await wrapper.get('textarea').setValue('旧问题')
  await wrapper.setProps({ issue: { ...issue, appId: 'other', fingerprint: 'b'.repeat(64) } })
  await flushPromises()
  await wrapper.get('.tracking-toggle-btn').trigger('click')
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
  const resolvedAt = '2026-12-01T01:00:00Z'
  vi.mocked(issueTrackingApi.put).mockResolvedValue({ ...value, status: 'RESOLVED', tracked: true, version: 1, resolvedAt })
  const wrapper = mount(IssueTrackingPanel, { props })
  await flushPromises()
  await wrapper.get('.tracking-toggle-btn').trigger('click')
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

/** 包含可跳转样本的服务端快照。 */
const resolved: IssueTracking = { ...value, tracked: true, version: 7, status: 'RESOLVED', note: '保存值',
  fixedVersionCode: 5, fixedAppVersion: '2', fixedBuildId: 'b', assignee: { ...actor, active: true, member: true },
  fixVerification: { ...notApplicable, status: 'REOCCURRRED' as never, reasons: ['HIGHER_VERSION_CODE'], matchedEvents: 3,
    affectedDevices: 2, ignoredOlderEvents: 1, windowFrom: '2026-12-01T00:00:00Z', windowTo: '2026-12-30T01:00:00Z',
    sample: { eventId: 'hit', appVersion: '3', versionCode: 6, buildId: 'c', occurredAt: '2026-12-23T00:00:00Z' } } }
resolved.fixVerification.status = 'REOCCURRED'

/** 仅替换路由组件。 */
const global = { stubs: { RouterLink: RouterLinkStub } }

it('摘要态直接展示再现核验与重开按钮，重开沿用保存快照并保留样本返回来源', async () => {
  vi.mocked(issueTrackingApi.get).mockResolvedValue(resolved)
  vi.mocked(issueTrackingApi.put).mockResolvedValue({ ...value, version: 8 })
  const versionSource = { source: 'versions', v_tracking: 'reoccurred' }
  const panel = mount(IssueTrackingPanel, { props: { ...props, versionSource }, global })
  await flushPromises()
  expect(panel.find('form').exists()).toBe(false)
  expect(panel.get('header').text()).toContain('修复后再现')
  expect(panel.text()).toContain('更高版本码再次命中')
  expect(panel.text()).toContain('命中 3 次 · 影响 2 台设备')
  expect(panel.text()).toContain('已忽略旧构建 1 次')
  expect(panel.getComponent(RouterLinkStub).props('to')).toEqual({ name: 'anr-event-detail',
    params: { appId: 'app', eventId: 'hit' }, query: versionSource })
  // 展开编辑修改草稿后点击快捷重开，仍以已保存快照为准。
  await panel.get('.tracking-toggle-btn').trigger('click')
  await panel.get('textarea').setValue('草稿')
  await panel.get('.reopen').trigger('click')
  await flushPromises()
  expect(issueTrackingApi.put).toHaveBeenCalledWith(issue, { expectedVersion: 7, status: 'OPEN', note: '保存值',
    fixedAppVersion: '2', fixedBuildId: 'b', fixedVersionCode: 5, assigneeUserId: 'u' }, expect.any(AbortSignal))
  expect(panel.find('.evidence').exists()).toBe(false)
})

it('待核实时只读成员能查看样本，写入冲突保留草稿', async () => {
  vi.mocked(issueTrackingApi.get).mockResolvedValue({ ...resolved, fixVerification: { ...resolved.fixVerification,
    status: 'NEEDS_VERIFICATION', reasons: ['DIFFERENT_BUILD_SAME_VERSION_CODE'] } })
  vi.mocked(issueTrackingApi.put).mockRejectedValue(new ApiError({ status: 409, message: '冲突' }))
  const panel = mount(IssueTrackingPanel, { props: { ...props, role: 'VIEWER' }, global })
  await flushPromises()
  expect(panel.text()).toContain('修复待核实')
  expect(panel.text()).toContain('打开命中样本')
  expect(panel.find('.reopen').exists()).toBe(false)
  await panel.setProps({ role: 'ADMIN' })
  await flushPromises()
  await panel.get('.tracking-toggle-btn').trigger('click')
  await panel.get('textarea').setValue('未保存')
  await panel.get('.reopen').trigger('click')
  await flushPromises()
  expect(panel.get('[role=alert]').text()).toContain('其他成员')
  expect(panel.get('textarea').element.value).toBe('未保存')
})

it.each([['NO_REOCCURRENCE','窗口内未见再现'], ['UNAVAILABLE','核验暂不可用']] as const)(
  '无命中或不可用均无快捷重开 %s', async (status, label) => {
    vi.mocked(issueTrackingApi.get).mockResolvedValue({ ...resolved, fixVerification: { ...notApplicable, status } })
    const panel = mount(IssueTrackingPanel, { props, global })
    await flushPromises()
    expect(panel.text()).toContain(label)
    expect(panel.find('.reopen').exists()).toBe(false)
    expect(panel.find('.tracking-toggle-btn').exists()).toBe(true)
  })

/** 失效负责人不能静默清除，重开仅带入用户明确选定的替代人。 */
it.each([
  ['账号禁用', false, true, null],
  ['已退出应用', false, false, 'u'],
  ['降级为只读', true, true, 'u'],
] as const)('%s 时先更换或清空负责人，再按保存快照重开', async (_, active, member, replacement) => {
  const assignee = { userId: 'v', displayName: member ? '旧成员' : null, active, member, assignable: false }
  vi.mocked(issueTrackingApi.get).mockResolvedValue({ ...resolved, assignee })
  vi.mocked(issueTrackingApi.put).mockResolvedValue({ ...value, version: 8 })
  const panel = mount(IssueTrackingPanel, { props, global })
  await flushPromises()
  expect(panel.text()).toContain('原负责人已无法指派')
  expect(panel.get<HTMLButtonElement>('.reopen').element.disabled).toBe(true)
  await panel.get('.tracking-toggle-btn').trigger('click')
  expect(panel.get<HTMLButtonElement>('button[type=submit]').element.disabled).toBe(true)
  await panel.get('form').trigger('submit')
  expect(issueTrackingApi.put).not.toHaveBeenCalled()
  await panel.get('textarea').setValue('临时备注')
  const select = panel.findAll('select')[1]
  select.element.selectedIndex = replacement === null ? 0 : 2
  await select.trigger('change')
  expect(panel.get<HTMLButtonElement>('.reopen').element.disabled).toBe(false)
  await panel.get('.reopen').trigger('click')
  await flushPromises()
  expect(issueTrackingApi.put).toHaveBeenCalledTimes(1)
  expect(issueTrackingApi.put).toHaveBeenCalledWith(issue, { expectedVersion: 7, status: 'OPEN',
    assigneeUserId: replacement, note: '保存值', fixedAppVersion: '2', fixedBuildId: 'b', fixedVersionCode: 5 },
    expect.any(AbortSignal))
  expect(panel.find('.reopen').exists()).toBe(false)
})

/** 候选有返回上限，不能以候选缺失判断当前负责人失效。 */
it('可指派负责人不在前 200 人时沿用保存值', async () => {
  vi.mocked(issueTrackingApi.get).mockResolvedValue(resolved)
  vi.mocked(issueTrackingApi.members).mockResolvedValue([])
  vi.mocked(issueTrackingApi.put).mockResolvedValue({ ...value, version: 8 })
  const panel = mount(IssueTrackingPanel, { props, global })
  await flushPromises()
  expect(panel.text()).not.toContain('原负责人已无法指派')
  await panel.get('.reopen').trigger('click')
  await flushPromises()
  expect(issueTrackingApi.put).toHaveBeenCalledWith(issue, expect.objectContaining({ status: 'OPEN', assigneeUserId: 'u' }),
    expect.any(AbortSignal))
})
