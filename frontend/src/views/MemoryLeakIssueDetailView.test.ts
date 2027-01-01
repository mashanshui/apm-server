import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { readMemorySource, saveMemorySource } from '../utils/memorySource'
import { ApiError } from '../api/http'
import MemoryLeakIssueDetailView from './MemoryLeakIssueDetailView.vue'

/** 固定深链接包含原列表筛选与单独的报告页码。 */
const route = vi.hoisted(() => ({ params: { appId: 'app-1', signature: 'sig-a' },
  query: { from: '2026-01-01T00:00:00Z', to: '2026-01-02T00:00:00Z', page: '3', pageSize: '50', reportPage: '2', keyword: 'Widget' },
  fullPath: '/apps/app-1/memory-leaks/issues/sig-a?reportPage=2' }))
/** 记录导航与三个独立请求。 */
const router = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }))
const api = vi.hoisted(() => ({ issues: vi.fn(), trend: vi.fn(), reports: vi.fn(), report: vi.fn() }))
vi.mock('vue-router', async (importOriginal) => ({ ...await importOriginal<typeof import('vue-router')>(), useRoute: () => route, useRouter: () => router }))
vi.mock('../api/memoryLeakApi', () => ({ memoryLeakApi: api }))
vi.mock('../stores/apps', () => ({ useAppStore: () => ({ apps: [{ appId: 'app-1', packageName: 'com.example' }] }) }))

/** 创建页面并用简单组件替代图表和应用壳层。 */
function render() {
  return mount(MemoryLeakIssueDetailView, { global: { stubs: {
    EventAnalysisPanel: { props: ['eventType', 'eventId'], template: '<div class="analysis-stub">{{ eventType }}/{{ eventId }}</div>' },
    AppLayout: { template: '<main><slot /></main>' }, MemoryLeakFilterBar: { template: '<div />' },
    MemoryLeakTrendChart: { template: '<div>趋势图</div>' }, MemoryLeakPathChain: { template: '<div>引用链节点</div>' }, RouterLink: RouterLinkStub,
  } } })
}

describe('MemoryLeakIssueDetailView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    route.query.reportPage = '2'
    for (const key of ['originEventId','eventId','anonymousDeviceId','entry']) Reflect.deleteProperty(route.query,key)
    api.report.mockImplementation(async (_, id) => ({ eventId:id, occurredAt:'2026-01-01T12:00:00Z',
      packageName:'com.example', anonymousDeviceId:null, sessionId:null, processId:null, paths:[{signature:'sig-a',leakReason:'Fragment Leak',path:[]}], report:{} }))
    api.issues.mockResolvedValue({ items: [{ signature: 'sig-a', leakClass: 'com.example.Widget', leakReason: 'Activity Leak', gcRoot: 'Thread',
      path: [{ reference: 'com.example.Widget', referenceType: 'instance' }], lastOccurredAt: '2026-01-01T12:00:00Z',
      occurrences: 3, occurrenceRatio: 1, affectedDevices: 2, deviceRatio: 1, versions: ['1.0'] }], total: 1 })
    api.trend.mockRejectedValue(new Error('趋势请求失败'))
    api.reports.mockResolvedValue({ total: 60, page: 2, pageSize: 20, items: [{ eventId: 'event-1', occurredAt: '2026-01-01T12:00:00Z',
      appVersion: '1.0', deviceModel: 'Pixel', manufacturer: 'Example', sdkInt: 34, scene: 'Home', dumpReason: 'manual', processName: 'main' }] })
  })

  /** 内嵌分析必须使用选中报告的事件标识，不能使用问题签名。 */
  it('内嵌报告使用选中的事件读取分析', async () => {
    const wrapper = render() // 模拟问题页初次加载。
    await flushPromises()
    await wrapper.get('.report-row').trigger('click')
    await flushPromises()
    await wrapper.get('#memory-tab-analysis').trigger('click')
    expect(wrapper.get('.analysis-stub').text()).toBe('memory-leak/event-1')
    wrapper.unmount()
  })

  it('不显示签名筛选后的占比，趋势失败时仍显示报告并恢复 URL 查询', async () => {
    const wrapper = render()
    await flushPromises()
    expect(wrapper.get('h1').text()).toBe('Widget')
    expect(wrapper.get('h1').attributes('title')).toBe('com.example.Widget')
    expect(wrapper.text()).toContain('3')
    expect(wrapper.text()).not.toContain('100%')
    expect(wrapper.text()).not.toContain('100.0%')
    expect(wrapper.get('[aria-label="问题趋势"]').find('.error-state').exists()).toBe(true)
    expect(wrapper.get('[aria-label="关联报告"]').text()).toContain('Pixel')
    expect(wrapper.text()).toContain('第 2 / 3 页')
    expect(api.issues).toHaveBeenCalledWith('app-1', expect.objectContaining({ signature: 'sig-a', page: 1, pageSize: 1, keyword: 'Widget' }), expect.any(AbortSignal))
    expect(api.reports).toHaveBeenCalledWith('app-1', 'sig-a', expect.objectContaining({ page: 2, pageSize: 20, keyword: 'Widget', from: route.query.from }), expect.any(AbortSignal))
    const back = wrapper.findAllComponents(RouterLinkStub).find((link) => link.text() === '返回问题列表')
    expect(back?.props('to')).toEqual(expect.objectContaining({ name: 'memory-leaks', query: expect.objectContaining({ page: '3', keyword: 'Widget' }) }))
    expect((back?.props('to') as { query: Record<string, string> }).query.reportPage).toBeUndefined()
    await wrapper.get('.report-row').trigger('click')
    expect(router.push).not.toHaveBeenCalled()
    expect(router.replace).toHaveBeenCalledWith(expect.objectContaining({ query: expect.objectContaining({eventId:'event-1'}) }))
    expect(api.report).toHaveBeenCalledTimes(1)
    const link = wrapper.findAllComponents(RouterLinkStub).find(item => item.text() === '查看独立报告')
    expect(link?.props('to')).toEqual(expect.objectContaining({ name: 'memory-leak-report-detail', params: { appId: 'app-1', eventId: 'event-1' },
      query: expect.objectContaining({ reportPage: '2', issueSignature: 'sig-a', page: '3' }) }))
    expect(wrapper.find('.issue-signature .truncated-id').text()).toBe('sig-a')
    expect(wrapper.find('.issue-signature .copy-icon-button').exists()).toBe(true)
    expect(wrapper.find('.evidence > p > code').exists()).toBe(false)
    expect(wrapper.get('#memory-panel-path .report-path-body').text()).not.toContain('Signature：')
  })

  it('默认选样后返回第 3 页保留原设备，来源参数不重复携带设备', async () => {
    /** 用现有的设备筛选进入问题详情。 */
    const device = 'c'.repeat(64)
    Object.assign(route.query, { anonymousDeviceId: device })
    const first = render()
    await flushPromises()
    /** 模拟 Vue Router 在自动选中首条后恢复详情。 */
    const selected = router.replace.mock.calls[0][0].query
    expect(selected.entry).not.toContain(device)
    first.unmount()
    Object.assign(route.query, selected)
    const detail = render()
    await flushPromises()
    /** 页面上的实际返回链接。 */
    const back = detail.findAllComponents(RouterLinkStub).find(link => link.text() === '返回问题列表')
    expect(back?.props('to')).toMatchObject({ query: { page: '3', anonymousDeviceId: device } })
    detail.unmount()
  })

  it('普通移页不越过当前页读取正文', async () => {
    Object.assign(route.query,{eventId:'missing'})
    const view = render()
    await flushPromises()
    expect(view.text()).toContain('选中报告不在本页')
    expect(api.report).not.toHaveBeenCalled()
  })
  it('固定事件先直查，移除冲突条件并保留原样本', async () => {
    Object.assign(route.query,{originEventId:'pinned',reportPage:'1'})
    const view = render()
    await flushPromises()
    expect(api.report).toHaveBeenCalledTimes(1)
    expect(api.report.mock.invocationCallOrder[0]).toBeLessThan(api.reports.mock.invocationCallOrder[0])
    expect(api.reports.mock.calls[0][2].keyword).toBeUndefined()
    const standalone = view.findAllComponents(RouterLinkStub).find(item => item.text() === '查看独立报告')
    expect(standalone?.props('to')).toEqual(expect.objectContaining({ params: { appId: 'app-1', eventId: 'pinned' } }))
    expect(view.find('.evidence > p > code').exists()).toBe(false)
    expect(api.reports).toHaveBeenCalledTimes(1)
  })
  it('固定样本切换到同组报告时不恢复冲突关键词，返回时保留原入口', async () => {
    Object.assign(route.query, { originEventId: 'pinned', reportPage: '1' })
    /** 旧链接复用顶层设备筛选，解除固定后只保留来源引用。 */
    const device = 'd'.repeat(64)
    Object.assign(route.query, { anonymousDeviceId: device })
    Object.assign(route.query, { entry: saveMemorySource(route.query, 'app-1') })
    /** 旧链接带有不适用于当前签名的关键词。 */
    const view = render()
    await flushPromises()
    await view.get('.report-row').trigger('click')
    /** 当前选择应沿用已经核验的同组查询范围。 */
    const query = router.push.mock.calls[0][0].query
    expect(query.keyword).toBeUndefined()
    expect(query.anonymousDeviceId).toBeUndefined()
    expect(query.entry).not.toContain(device)
    expect(readMemorySource(query, 'app-1').filters.anonymousDeviceId).toBe(device)
    expect(query.originEventId).toBeUndefined()
    expect(query.eventId).toBe('event-1')
    expect(query.returnEvent).toBe('pinned')
    expect(JSON.parse(query.entry).keyword).toBe('Widget')
  })

  it('七天前的固定报告先重建覆盖窗口，不查询旧时间范围', async () => {
    Object.assign(route.query, { originEventId: 'old', reportPage: '1' })
    api.report.mockResolvedValue({ eventId: 'old', occurredAt: '2025-12-25T12:00:00Z',
      anonymousDeviceId: null, sessionId: null, processId: null, packageName: 'com.example',
      paths: [{ signature: 'sig-a', leakReason: 'Activity Leak', path: [] }], report: {} })
    render()
    await flushPromises()
    expect(api.reports).not.toHaveBeenCalled()
    expect(JSON.parse(router.replace.mock.calls[0][0].query.entry)).toMatchObject({
      from: route.query.from, to: route.query.to, keyword: 'Widget',
    })
    expect(router.replace).toHaveBeenCalledWith({ query: expect.objectContaining({
      originEventId: 'old', from: '2025-12-24T12:00:00.000Z', to: '2025-12-26T12:00:00.000Z',
    }) })
  })

  it.each(['eventId', 'originEventId'])('%s 的签名与组件原因必须来自同一路径', async key => {
    Object.assign(route.query, { [key]: 'event-1' })
    api.report.mockResolvedValue({ eventId: 'event-1', paths: [
      { signature: 'sig-a', leakReason: 'Bitmap Size Over Threshold', path: [] },
      { signature: 'sig-b', leakReason: 'Activity Leak', path: [] },
    ] })
    /** 无效样本不应渲染报告正文或静默改选。 */
    const view = render()
    await flushPromises()
    expect(view.text()).toContain('签名不匹配')
    expect(view.find('#memory-panel-path').exists()).toBe(false)
    expect(api.report).toHaveBeenCalledTimes(1)
    if (key === 'originEventId') expect(api.reports).not.toHaveBeenCalled()
  })

  it('固定报告不匹配时禁止回退其他样本', async () => {
    Object.assign(route.query,{originEventId:'another'})
    api.report.mockResolvedValue({eventId:'another',paths:[]})
    const view = render()
    await flushPromises()
    expect(view.text()).toContain('签名不匹配')
    expect(api.reports).not.toHaveBeenCalled()
  })
  it('选择不同报告才读取第二份，重复点击不会追加查询', async () => {
    route.query.reportPage='1'
    api.reports.mockResolvedValue({total:2,items:[{eventId:'event-1'},{eventId:'event-2'}]})
    const view = render()
    await flushPromises()
    await view.get('.sample-title button.button').trigger('click')
    expect(api.report).toHaveBeenCalledTimes(1)
    expect(view.get('.report-row').attributes('disabled')).toBeDefined()
    await view.findAll('.report-row')[1].trigger('click')
    await view.findAll('.report-row')[1].trigger('click')
    await flushPromises()
    expect(api.report).toHaveBeenCalledTimes(2)
    expect(view.text()).toContain('节点字段一致')
  })

  it('对比读取失败保留原样本，失权清除所有证据',async()=>{
    route.query.reportPage='1'
    api.reports.mockResolvedValue({total:2,items:[{eventId:'one'},{eventId:'two'}]})
    const view=render()
    await flushPromises()
    await view.get('.sample-title button.button').trigger('click')
    api.report.mockRejectedValueOnce(new ApiError({status:422,message:'报告超限'}))
      .mockRejectedValueOnce(new ApiError({status:404,code:'APP_NOT_FOUND',message:'失权'}))
    await view.findAll('.report-row')[1].trigger('click')
    await flushPromises()
    const standalone = view.findAllComponents(RouterLinkStub).find(item => item.text() === '查看独立报告')
    expect(standalone?.props('to')).toEqual(expect.objectContaining({ params: { appId: 'app-1', eventId: 'one' } }))
    expect(view.text()).toContain('报告超限')
    await view.get('.evidence .error-state button').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('权限已失效')
    expect(view.find('.evidence').exists()).toBe(false)
  })
  it('退出比较后忽略候选页的迟到正文',async()=>{
    route.query.reportPage='1'
    api.reports.mockResolvedValueOnce({total:21,items:[{eventId:'one'}]}).mockResolvedValueOnce({total:21,items:[{eventId:'two'}]})
    const view=render()
    await flushPromises()
    await view.get('.sample-title button.button').trigger('click')
    await view.findAll('.pagination-actions button')[1].trigger('click')
    await flushPromises()
    expect(api.report).toHaveBeenCalledTimes(1)
    let finish!: (data:unknown)=>void
    api.report.mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
    await view.get('.report-row').trigger('click')
    await view.get('.sample-title button.button').trigger('click')
    finish({eventId:'two',paths:[{signature:'sig-a',leakReason:'Fragment Leak',path:[]}]})
    await flushPromises()
    expect(view.find('.comparison').exists()).toBe(false)
    const standalone = view.findAllComponents(RouterLinkStub).find(item => item.text() === '查看独立报告')
    expect(standalone?.props('to')).toEqual(expect.objectContaining({ params: { appId: 'app-1', eventId: 'one' } }))
    expect(view.text()).toContain('第 1 / 2 页')
  })
  /** 筛选无结果或摘要缺少路径时，不提供没有正文的折叠入口。 */
  it.each([
    { label: '筛选无结果', items: [] },
    { label: '代表路径为空', items: [{ signature: 'sig-a', path: [], versions: [], occurrences: 1, affectedDevices: 1 }] },
  ])('$label 时隐藏代表引用链', async ({ items }) => {
    api.issues.mockResolvedValueOnce({ items, total: items.length })
    api.trend.mockResolvedValueOnce({ status: 'no_data', points: [] })
    api.reports.mockResolvedValueOnce({ items: [], total: 0, page: 1, pageSize: 20 })
    /** 使用实际详情页检查空状态与折叠入口。 */
    const wrapper = render()
    await flushPromises()
    expect(wrapper.find('details[aria-label="完整引用链"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('当前筛选范围没有趋势数据')
    if (!items.length) expect(wrapper.get('[aria-label="问题摘要"]').text()).toContain('当前筛选范围没有该问题')
  })

  it('趋势重试独立恢复，不重置报告列表', async () => {
    api.trend.mockRejectedValueOnce(new Error('失败')).mockResolvedValueOnce({ status: 'ok', points: [{ bucketStart: '2026-01-01T00:00:00Z', occurrenceCount: 1, affectedDeviceCount: 1 }] })
    const wrapper = render()
    await flushPromises()
    expect(wrapper.get('.full-class-name code').text()).toBe('com.example.Widget')
    // 存在同组关联报告时默认折叠上方代表引用链，避免连续重复铺展。
    expect(wrapper.get('details[aria-label="完整引用链"]').attributes('open')).toBeUndefined()
    expect(wrapper.get('details[aria-label="问题趋势"]').attributes('open')).toBeDefined()
    expect(wrapper.get('.issue-tools details').attributes('open')).toBeUndefined()
    await wrapper.get('[aria-label="问题趋势"] .error-state button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('趋势图')
    expect(wrapper.text()).toContain('Pixel')
    expect(api.reports).toHaveBeenCalledTimes(1)
  })

  it('报告页码超过末页时可返回最后一页', async () => {
    route.query.reportPage = '999'
    api.reports.mockResolvedValue({ total: 60, page: 999, pageSize: 20, items: [] })
    const wrapper = render()
    await flushPromises()
    await wrapper.get('[aria-label="关联报告"] .pagination-actions button').trigger('click')
    expect(router.push).toHaveBeenCalledWith(expect.objectContaining({ query: expect.objectContaining({ reportPage: '3' }) }))
  })

  it('多签名且历史堆重分析时隐藏当前问题签名，仅对其他路径展示单行省略签名与复制图标', async () => {
    api.report.mockResolvedValue({
      eventId: 'event-1',
      occurredAt: '2026-01-01T12:00:00Z',
      receivedAt: '2026-01-01T12:01:00Z',
      packageName: 'com.example',
      anonymousDeviceId: null,
      sessionId: null,
      processId: null,
      dumpReason: 'reanalysis',
      paths: [
        { signature: 'sig-b', gcRoot: 'Static', leakReason: 'Activity Leak', path: [{ reference: 'com.example.Other', referenceType: 'instance' }] },
        { signature: 'sig-a', gcRoot: 'Thread', leakReason: 'Fragment Leak', path: [{ reference: 'com.example.Widget', referenceType: 'instance' }] },
      ],
      report: {},
    })
    const wrapper = render()
    await flushPromises()

    expect(wrapper.text()).toContain('历史堆重分析')
    const pathPanels = wrapper.findAll('#memory-panel-path .report-path')
    expect(pathPanels).toHaveLength(2)
    expect(pathPanels[0].attributes('open')).toBeDefined()
    expect(pathPanels[0].get('.report-path-body').text()).not.toContain('Signature：')
    expect(pathPanels[1].get('.path-signature-row .truncated-id').text()).toBe('sig-b')
    expect(pathPanels[1].find('.path-signature-row .copy-icon-button').exists()).toBe(true)
  })
})
