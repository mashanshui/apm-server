import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import App from '../App.vue'
import router from '../router'
import { pinia } from '../stores/pinia'
import { useSessionStore } from '../stores/session'
import { useAppStore } from '../stores/apps'
import { crashApi, CrashApiError } from '../api/crashApi'
import type { CrashIssueSummary, CrashEventSummary, CrashEventDetailResponse } from '../types/crash'

vi.mock('../api/crashApi', async original => ({
  ...await original<typeof import('../api/crashApi')>(),
  crashApi: { overview: vi.fn(), trend: vi.fn(), issuePage: vi.fn(), issues: vi.fn(), events: vi.fn(), event: vi.fn() },
}))
enableAutoUnmount(afterEach)
/** 使用真实路由和导航，仅替换网络层。 */
const api = vi.mocked(crashApi)
/** 固定服务端窗口。 */
const range = { appId: 'app', from: '2026-09-01T00:00:00Z', to: '2026-09-02T00:00:00Z', dataSource: 'memory' }
/** 同一异常的两个不同问题。 */
const issues: CrashIssueSummary[] = ['A', 'B'].map(fingerprint => ({
  fingerprint, exceptionType: 'NullPointerException', eventCount: 1216, affectedDeviceCount: 86,
  groupingKind: 'resolved', buildId: null, fingerprintVersion: 'v1', crashedSessionCount: 90,
  firstSeenAt: range.from, lastSeenAt: range.to,
}))

/** 跨问题设备去重后的总数。 */
const result = { ...range, issues, totalIssues: 2, totalEvents: 2432, totalAffectedDevices: 86, nextCursor: null }

beforeEach(() => {

  vi.resetAllMocks()
  /** 已登录会话。 */
  const session = useSessionStore(pinia)
  session.initialized = true
  session.user = { id: 'test', platformAdmin: false, displayName: '测试', email: 'test@example.invalid' }
  useAppStore(pinia).apps = ['app', 'other'].map(appId => ({ appId, name: appId, role: 'VIEWER' } as never))
  api.overview.mockResolvedValue({ ...range, stats: { startedSessions: 0, crashEvents: 0, crashedSessions: 0,
    affectedDevices: 0, crashRatePer1000Sessions: null, crashFreeSessionRate: null, status: 'denominator_insufficient' } })
  api.trend.mockResolvedValue({ ...range, points: [], interval: 'hour' })
  api.issuePage.mockResolvedValue(result)
  api.issues.mockResolvedValue({ ...range, issues, nextCursor: null })
  api.events.mockResolvedValue({ ...range, fingerprint: 'A', events: [], nextCursor: null })
})

/** 进入真实应用路由。 */
async function open(path: string) {
  await router.push('/apps/app/crashes' + path)
  /** 当前页面实例。 */
  const wrapper = mount(App, { global: { plugins: [pinia, router] } })
  await flushPromises()
  return wrapper
}

it('概述独立请求榜单、统计和趋势，保留零值、缺分母和无趋势提示', async () => {
  /** 概述页面。 */
  const page = await open('')
  expect(api.issues).not.toHaveBeenCalled()
  expect(api.issuePage.mock.calls[0][2]).toEqual({ page: 1, sortBy: 'eventCount', order: 'desc' })
  expect(page.findAll('tbody tr')).toHaveLength(2)
  expect(page.find('nav.pagination-bar').exists()).toBe(false)
  expect(page.text()).toContain('不可计算')
  expect(page.text()).toContain('当前范围没有趋势数据')
  expect(page.get('.stats-grid').text()).toContain('0')
  expect(api.overview).toHaveBeenCalledTimes(1)
  expect(api.trend).toHaveBeenCalledTimes(1)
})

it('排行独立重试并展示空态', async () => {
  api.issuePage.mockRejectedValueOnce(new Error('失败')).mockResolvedValueOnce({ ...result, issues: [], totalIssues: 0 })
  /** 独立问题列表。 */
  const page = await open('/issues')
  await page.get('.notice button').trigger('click')
  await flushPromises()
  expect(page.text()).toContain('没有崩溃问题')
  expect(api.overview).not.toHaveBeenCalled()
  expect(api.trend).not.toHaveBeenCalled()
})

it('概述和列表复用已提交时间，退出问题恢复筛选，切换应用清空条件', async () => {
  /** 通过真实子菜单导航。 */
  const page = await open('?channel=prod')
  /** 首次默认时间窗固定到毫秒。 */
  const { from, to } = api.overview.mock.calls[0][1]
  await page.get('#channel').setValue('draft')
  await page.get('#crash-navigation a:last-child').trigger('click')
  await vi.waitFor(() => expect(page.find('nav.pagination-bar').exists()).toBe(true))
  expect(router.currentRoute.value.query).toMatchObject({ from, to, channel: 'prod' })
  await page.get('tbody button').trigger('click')
  await vi.waitFor(() => expect(page.find('.issue-heading').exists()).toBe(true))
  expect(router.currentRoute.value.params.fingerprint).toBe('A')
  await page.get('.issue-heading a').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.name).toBe('crash-issues')
  expect(router.currentRoute.value.query).toEqual({ from, to, channel: 'prod', interval: 'hour', page: '1', sortBy: 'lastSeenAt', order: 'desc' })
  await page.get('.app-switcher select').setValue('other')
  await flushPromises()
  expect(router.currentRoute.value.path).toBe('/apps/other/crashes')
  expect(Object.keys(router.currentRoute.value.query).sort()).toEqual(['from', 'interval', 'to'])
})

/** 构造同一设备倒序上报的现场。 */
function record(index: number): CrashEventSummary {
  return { ...issues[0], eventId: 'e' + index, occurredAt: new Date(Date.parse(range.to) - index * 1000).toISOString(),
    appVersion: '1.0', versionCode: 1, buildId: 'demo', channel: 'prod', environment: 'prod', osVersion: '16',
    deviceModel: 'Pixel', sessionId: null, anonymousDeviceId: 'masked', symbolicationStatus: 'symbolicated' }
}

/** 模拟 JVM 还原后详情。 */
function detail(eventId: string, fingerprint = 'A'): CrashEventDetailResponse {
  return { ...record(1), eventId, fingerprint, fingerprintVersion: 'resolved-v1', appId: 'app', packageName: 'example', fatal: true, crashKind: 'jvm',
    receivedAt: range.to, networkType: null, processId: null, symbolFileId: 'file', symbolFileRevision: 1,
    symbolFileSha256: 'a'.repeat(64), processedAt: range.to, symbolicationReason: null, diagnostics: null,
    stack: { format: 'retrace_text', content: 'trace-' + eventId } }
}

it('只加载当前指纹，统计独立于首批条数，分页去重并保留选择和折叠状态', async () => {
  /** 同一问题的首批上报。 */
  const events = Array.from({ length: 50 }, (_, index) => record(index + 1))
  api.events.mockResolvedValueOnce({ ...range, fingerprint: 'A', events: [...events, { ...record(80), fingerprint: 'B' }], nextCursor: 'next' })
    .mockResolvedValueOnce({ ...range, fingerprint: 'A', events: [record(50), record(51)], nextCursor: null })
  api.event.mockImplementation(async (_, id) => detail(id))
  /** 双栏页面。 */
  const page = await open('/issues/A?channel=prod')
  await vi.waitFor(() => expect(page.text()).toContain('trace-e1'))
  expect(api.issues.mock.calls[0][1]).toMatchObject({ fingerprint: 'A', channel: 'prod', limit: 50 })
  expect(api.events.mock.calls[0][2]).toEqual(api.issues.mock.calls[0][1])
  expect(page.get('.report-summary').text()).toContain('1,216')
  expect(page.get('.report-summary').text()).toContain('86')
  expect(page.findAll('.report-row')).toHaveLength(50)
  expect(page.get('.report-row').attributes('aria-pressed')).toBe('true')
  expect(api.event).toHaveBeenCalledTimes(1)
  await page.get('.pagination-actions button').trigger('click')
  await flushPromises()
  expect(api.events.mock.calls[1][2].cursor).toBe('next')
  expect(page.findAll('.report-row')).toHaveLength(51)
  expect(page.find('.pagination-actions button').exists()).toBe(false)
  await page.findAll('.report-row')[50].trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.query.eventId).toBe('e51')
  expect(page.text()).toContain('trace-e51')
  await page.get('#crash-detail-tab-logcat').trigger('click')
  page.get('.report-scroll').element.scrollTop = 480
  await page.get('.report-toggle').trigger('click')
  expect(page.get('.report-toggle').attributes('aria-expanded')).toBe('false')
  await page.get('.report-toggle').trigger('click')
  expect(page.get('.report-scroll').element.scrollTop).toBe(480)
  expect(page.get('#crash-detail-tab-logcat').attributes('aria-selected')).toBe('true')
  expect(page.findAll('.report-row')[50].attributes('aria-pressed')).toBe('true')
  expect(api.events).toHaveBeenCalledTimes(2)
  expect(api.issues).toHaveBeenCalledTimes(1)
  expect(api.event).toHaveBeenCalledTimes(2)
})

it('摘要失败独立重试，游标失效时可重新查询', async () => {
  api.issues.mockRejectedValueOnce(new Error('统计失败'))
  api.events.mockResolvedValueOnce({ ...range, fingerprint: 'A', events: [record(1)], nextCursor: 'old' })
    .mockRejectedValueOnce(new CrashApiError({ status: 400, code: 'INVALID_CURSOR', message: '游标无效' }))
  api.event.mockResolvedValue(detail('e1'))
  /** 统计失败不阻止首条显示。 */
  const page = await open('/issues/A')
  await vi.waitFor(() => expect(page.text()).toContain('trace-e1'))
  await page.get('.report-summary button').trigger('click')
  await flushPromises()
  expect(page.text()).toContain('1,216')
  expect(api.events).toHaveBeenCalledTimes(1)
  await page.get('.pagination-actions button').trigger('click')
  await flushPromises()
  expect(page.get('.report-scroll .notice button').text()).toBe('重新查询')
  await page.get('.report-scroll .notice button').trigger('click')
  await flushPromises()
  expect(api.events.mock.calls[2][2].cursor).toBeUndefined()
  expect(page.text()).toContain('临时问题可能已重新归组')
})

it('连续切换取消旧详情并卸载诊断，会话失效清空双栏', async () => {
  api.events.mockResolvedValue({ ...range, fingerprint: 'A', events: [record(1), record(2), record(3)], nextCursor: null })
  /** 控制第二次请求迟到。 */
  let finish!: (event: CrashEventDetailResponse) => void
  api.event.mockImplementation(async (_, id) => id === 'e2' ? new Promise(resolve => { finish = resolve }) : detail(id))
  /** 初始选中最新记录。 */
  const page = await open('/issues/A')
  await vi.waitFor(() => expect(page.text()).toContain('trace-e1'))
  await page.get('#crash-detail-tab-logcat').trigger('click')
  await page.findAll('.report-row')[1].trigger('click')
  await flushPromises()
  expect(page.find('.detail-tabs').exists()).toBe(false)
  expect(page.text()).not.toContain('trace-e1')
  await page.findAll('.report-row')[2].trigger('click')
  await flushPromises()
  expect(api.event.mock.calls[1][2]?.aborted).toBe(true)
  finish(detail('e2'))
  await flushPromises()
  expect(page.text()).toContain('trace-e3')
  expect(page.get('#crash-detail-tab-stack').attributes('aria-selected')).toBe('true')
  expect(api.events).toHaveBeenCalledTimes(1)
  window.dispatchEvent(new CustomEvent('apm:auth-expired'))
  await flushPromises()
  expect(page.find('.report-row').exists()).toBe(false)
  expect(page.text()).not.toContain('trace-e3')
})

it('历史事件直达使用包含该毫秒的窗口，不遍历未加载页', async () => {
  api.event.mockImplementation(async (_, id) => detail(id))
  api.events.mockResolvedValue({ ...range, fingerprint: 'A', events: [record(1)], nextCursor: 'later' })
  /** 用户分析只提供事件 ID。 */
  const page = await open('/events/history')
  expect(page.text()).toContain('trace-history')
  expect(page.text()).toContain('指定事件不在已加载')
  expect(api.events).toHaveBeenCalledTimes(1)
  expect(api.events.mock.calls[0][2]).toMatchObject({ from: '2026-08-31T23:59:59.001Z', to: '2026-09-01T23:59:59.001Z' })
  await page.get('.report-row').trigger('click')
  await flushPromises()
  expect(page.text()).toContain('trace-e1')
  expect(api.events).toHaveBeenCalledTimes(1)
})

it('刷新指定事件时提示重新归组，旧问题为空也能查看事件', async () => {
  api.event.mockResolvedValue(detail('moved', 'B'))
  /** 原临时问题链接。 */
  const page = await open('/issues/A?eventId=moved&from=' + range.from + '&to=' + range.to)
  expect(page.text()).toContain('trace-moved')
  expect(page.text()).toContain('临时问题可能已重新归组')
  expect(page.get('.crash-pane .notice a').attributes('href')).toContain('/issues/B?')
  expect(api.events.mock.calls[0][1]).toBe('A')
  expect(api.events.mock.calls[0][2].from).toBe(range.from)
  expect(page.find('.report-row').exists()).toBe(false)
})

it('指定记录无权访问时保留选择，可重试和切换，筛选后清空现场与游标', async () => {
  api.events.mockResolvedValueOnce({ ...range, fingerprint: 'A', events: [record(1)], nextCursor: 'later' })
  api.event.mockRejectedValueOnce(new CrashApiError({ status: 404, message: '无法访问' })).mockImplementation(async (_, id) => detail(id))
  /** 首批记录不包含指定事件。 */
  const page = await open('/issues/A?eventId=missing')
  expect(page.text()).toContain('无法访问')
  expect(api.event).toHaveBeenCalledTimes(1)
  await page.get('.crash-pane .error-state button').trigger('click')
  await flushPromises()
  expect(page.text()).toContain('trace-missing')
  await page.get('.report-row').trigger('click')
  await flushPromises()
  expect(page.text()).toContain('trace-e1')
  await page.get('#channel').setValue('new')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(router.currentRoute.value.query.eventId).toBeUndefined()
  expect(api.events.mock.calls.at(-1)?.[2]).toMatchObject({ channel: 'new', fingerprint: 'A' })
  expect(api.events.mock.calls.at(-1)?.[2].cursor).toBeUndefined()
  expect(page.text()).not.toContain('trace-e1')
  expect(page.text()).toContain('当前范围没有上报')
})

it('无效筛选保留输入且不显示无数据，修正后恢复统计并带到问题列表', async () => {
  api.overview.mockRejectedValueOnce(new CrashApiError({ status: 400, message: '查询筛选条件过长' }))
  /** 过长的渠道值。 */
  const invalid = 'x'.repeat(300)
  /** 无效条件对应的概述。 */
  const page = await open('?channel=' + invalid)
  expect(page.text()).toContain('查询筛选条件过长')
  expect(page.get<HTMLInputElement>('#channel').element.value).toBe(invalid)
  expect(page.text()).not.toContain('当前范围没有趋势数据')
  await page.get('#channel').setValue('prod')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(page.find('.error-state').exists()).toBe(false)
  expect(api.overview.mock.calls[1][1].channel).toBe('prod')
  await page.get('#crash-navigation a:last-child').trigger('click')
  await vi.waitFor(() => expect(api.issuePage).toHaveBeenCalledTimes(3))
  expect(api.issuePage.mock.calls[2][1]).toEqual(api.overview.mock.calls[1][1])
})

it('概述榜单失败单独重试，返回概述恢复筛选', async () => {
  api.issuePage.mockRejectedValueOnce(new Error('失败'))
  /** 只重试榜单。 */
  const page = await open('?channel=beta')
  await page.get('.issue-panel .notice button').trigger('click')
  await flushPromises()
  expect(api.overview).toHaveBeenCalledTimes(1)
  expect(api.trend).toHaveBeenCalledTimes(1)
  await page.get('tbody button').trigger('click')
  await vi.waitFor(() => expect(page.get('.issue-heading a').text()).toBe('返回概述'))
  await page.get('.issue-heading a').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.name).toBe('crash-overview')
  expect(router.currentRoute.value.query.channel).toBe('beta')
  expect(router.currentRoute.value.query.page).toBeUndefined()
})

it('切换页码、排序、筛选和应用时丢弃迟到结果', async () => {
  /** 模拟无需遵守取消信号的旧请求。 */
  let finish!: (data: typeof result) => void
  api.issuePage.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    .mockResolvedValue({ ...result, totalIssues: 45 })
  /** 第一次请求尚未完成。 */
  const page = await open('/issues?channel=prod')
  await router.push({ query: { ...router.currentRoute.value.query, page: '2' } })
  await flushPromises()
  finish({ ...result, issues: [] })
  await flushPromises()
  expect(page.findAll('tbody tr')).toHaveLength(2)
  await page.findAll('th button')[2].trigger('click')
  await flushPromises()
  expect(api.issuePage.mock.calls.at(-1)?.[2]).toEqual({ page: 1, sortBy: 'affectedDeviceCount', order: 'desc' })
  await page.findAll('.pagination-actions > button')[3].trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.query.page).toBe('3')
  await page.get('#channel').setValue('test')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(router.currentRoute.value.query.page).toBe('1')
  await page.get('.app-switcher select').setValue('other')
  await flushPromises()
  expect(api.issuePage.mock.calls.slice(0, -1).every(call => call[3]?.aborted)).toBe(true)
  expect(api.issuePage.mock.calls.at(-1)?.[0]).toBe('other')
})

it('事件切换保留手动收起的导航，修改筛选后显示原先被折叠的空态', async () => {
  api.events.mockResolvedValueOnce({ ...range, fingerprint: 'A', events: [record(1), record(2)], nextCursor: null })
  api.event.mockImplementation(async (_, id) => detail(id))
  /** 首批事件加载后关闭菜单与记录栏。 */
  const page = await open('/issues/A')
  await vi.waitFor(() => expect(page.text()).toContain('trace-e1'))
  await page.get('[aria-controls="crash-navigation"]').trigger('click')
  await page.findAll('.report-row')[1].trigger('click')
  await flushPromises()
  expect(page.get('[aria-controls="crash-navigation"]').attributes('aria-expanded')).toBe('false')
  await page.get('.report-toggle').trigger('click')
  await page.get('#channel').setValue('empty')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(page.get('.report-toggle').attributes('aria-expanded')).toBe('true')
  expect(page.text()).toContain('临时问题可能已重新归组')
})

it('列表跳页失败重试同页，切换记录并修改详情筛选后恢复原始查询', async () => {
  api.issuePage.mockRejectedValueOnce(new Error('失败')).mockResolvedValue({ ...result, totalIssues: 42 })
  api.events.mockResolvedValue({ ...range, fingerprint: 'A', events: [record(1), record(2)], nextCursor: null })
  api.event.mockImplementation(async (_, id) => detail(id))
  /** 原始查询位于末页。 */
  const page = await open('/issues?channel=prod&page=3&sortBy=affectedDeviceCount&order=asc')
  await page.get('.issue-panel .notice button').trigger('click')
  await flushPromises()
  expect(api.issuePage.mock.calls[1][2]).toEqual({ page: 3, sortBy: 'affectedDeviceCount', order: 'asc' })
  /** 所有已提交条件必须在详情操作后原样恢复。 */
  const original = router.currentRoute.value.query
  await page.get('tbody button').trigger('click')
  await vi.waitFor(() => expect(page.findAll('.report-row')).toHaveLength(2))
  await page.findAll('.report-row')[1].trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.query.eventId).toEqual('e2')
  await page.get('#channel').setValue('beta')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(router.currentRoute.value.query.channel).toBe('beta')
  expect(api.events.mock.calls.at(-1)?.[2]).not.toHaveProperty('page')
  await page.get('.issue-heading a').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.query).toEqual(original)
})

it('从排行榜通过浏览器后退恢复首次打开时的绝对时间窗', async () => {
  /** 首次进入时只指定渠道，时间由概述固定。 */
  const page = await open('?channel=initial')
  /** 首次查询窗口应在进入详情前写入历史记录。 */
  const { from, to } = api.overview.mock.calls[0][1]
  expect(router.currentRoute.value.query).toMatchObject({ from, to, channel: 'initial' })
  await page.get('.issue-panel tbody button').trigger('click')
  await vi.waitFor(() => expect(router.currentRoute.value.name).toBe('crash-issue-events'))
  router.back()
  await vi.waitFor(() => expect(api.overview).toHaveBeenCalledTimes(2))
  expect(api.overview.mock.calls[1][1]).toEqual(api.overview.mock.calls[0][1])
  expect(api.issuePage.mock.calls[1][1]).toEqual(api.overview.mock.calls[0][1])
})

/** 趋势超时不应清除成功的统计和问题排行。 */
it('失败趋势独立重试，不重复读取统计与排行', async () => {
  api.trend.mockRejectedValueOnce(new CrashApiError({ status: 503, code: 'QUERY_TIMEOUT', message: '趋势超时' }))
  /** 同一筛选上下文。 */
  const page = await open('')
  expect(page.get('.stats-grid').text()).toContain('0')
  expect(page.findAll('tbody tr')).toHaveLength(2)
  await page.get('.error-state button').trigger('click')
  await flushPromises()
  expect(api.trend).toHaveBeenCalledTimes(2)
  expect(api.overview).toHaveBeenCalledTimes(1)
  expect(api.issuePage).toHaveBeenCalledTimes(1)
  expect(page.find('.error-state').exists()).toBe(false)
})

/** 失权时跨区销毁，迟到的读取不能使诊断重新出现。 */
it('仅在当前应用失权时撤销所有分析区域', async () => {
  /** 真实路由下的概述和榜单。 */
  const page = await open('')
  window.dispatchEvent(new CustomEvent('apm:analysis-denied', { detail: 'other' }))
  await flushPromises()
  expect(page.findAll('tbody tr')).toHaveLength(2)
  window.dispatchEvent(new CustomEvent('apm:analysis-denied', { detail: 'app' }))
  await flushPromises()
  expect(page.find('tbody').exists()).toBe(false)
  expect(page.find('.stats-grid').exists()).toBe(false)
  expect(page.text()).toContain('访问权限已失效')
})

it('版本对比第 2 页进入同组后切换现场、修改筛选并返回原条件重新查询', async () => {
  // 冻结昨日的上海自然日。
  const end = Math.floor((Date.now()+28800000)/86400000)*86400000-28800000
  const original = {base:'B',target:'T',baseFrom:String(end-86400000),targetFrom:String(end-86400000),
    baseTo:String(end),targetTo:String(end),module:'jvm',category:'regression',tracking:'unhandled',is:'events',io:'desc',ip:'2'}
  const { versionOrigin } = await import('../utils/versionReturn')
  api.events.mockResolvedValue({ ...range, fingerprint:'A', events:[record(1),record(2)],nextCursor:null })
  api.event.mockImplementation(async (_, id) => detail(id))
  // 验证进入、换报和详情内重新筛选。
  const page = await open('/issues/A?'+new URLSearchParams({...versionOrigin(original),eventId:'e1'}))
  await page.findAll('.report-row')[1].trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.query.eventId).toBe('e2')
  await page.get('#channel').setValue('beta')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(router.currentRoute.value.query.channel).toBe('beta')
  // 只观察版本页重新发出的请求，不消费真实接口。
  const requests = vi.spyOn(globalThis,'fetch').mockImplementation(() => new Promise<Response>(() => {}))
  try {
    await page.get('.issue-heading a').trigger('click')
    await vi.waitFor(() => expect(router.currentRoute.value.name).toBe('versions'))
    expect(router.currentRoute.value.query).toEqual(original)
    await vi.waitFor(() => expect(requests.mock.calls.some(([url]) =>
      String(url).includes('/compare/issues?') && String(url).includes('trackingStatus=unhandled')
      && String(url).includes('page=2'))).toBe(true))
  } finally {
    requests.mockRestore()
  }
})
