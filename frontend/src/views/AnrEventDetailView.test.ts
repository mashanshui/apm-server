/** 只检查面板收到的事件身份，避免访问网络。 */
vi.mock('../components/EventAnalysisPanel.vue', () => ({ default: {
  props: ['eventType', 'eventId'], template: '<div class="analysis-stub">{{ eventType }}/{{ eventId }}</div>',
} }))
import { notApplicable, verifyTrackingReload } from './issueTrackingTestSupport'
import { issueTrackingApi } from '../api/issueTrackingApi'
import { useAppStore } from '../stores/apps'
import { createPinia, setActivePinia } from 'pinia'
import { reactive } from 'vue'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/http'
import { anrApi } from '../api/anrApi'
import { queryUserAnalysis } from '../api/userAnalysis'
import type { AnrEventDetail } from '../types/anr'
import AnrEventDetailView from './AnrEventDetailView.vue'

/** 响应式详情路由。 */
const routeState = vi.hoisted(() => ({ params: { appId: 'app-1', eventId: 'event-1' }, query: {}, fullPath: '/apps/app-1/anrs/events/event-1' }))
const route = reactive(routeState)
/** 记录同一历史项内的事件切换。 */
const replace = vi.hoisted(() => vi.fn())
vi.mock('../api/issueTrackingApi', () => ({ issueTrackingApi: { get: vi.fn(), members: vi.fn(), put: vi.fn() } }))
vi.mock('vue-router', () => ({ useRouter: () => ({ replace }), routerKey: Symbol('router'), useRoute: () => route, RouterLink: { template: '<a><slot /></a>' } }))
vi.mock('../api/anrApi', () => ({ anrApi: { event: vi.fn(), overview: vi.fn(), events: vi.fn() } }))
vi.mock('../api/userAnalysis', async (original) => ({
  ...(await original<typeof import('../api/userAnalysis')>()),
  queryUserAnalysis: vi.fn(),
}))
enableAutoUnmount(afterEach)

/** 构造独立分区包含零值、缺失及部分还原的响应。 */
function detail(eventId = 'event-1'): AnrEventDetail {
  return {
    group: { status: 'temporary', fingerprintVersion: 'anr-tmp-v1', fingerprint: 'a'.repeat(64), summary: 'demo.Main.run' },
    metadata: { eventId, occurredAt: '2026-11-20T00:00:00Z', receivedAt: '2026-11-20T00:00:01Z',
      packageName: 'com.example', appVersion: '1', versionCode: 1, buildId: 'b1', osVersion: '35', deviceModel: 'Pixel',
      environment: 'test', channel: 'test', sessionId: 'session', processId: 'process', anonymousDeviceId: 'device' },
    anr: { source: 'message_timeout', mainThreadStack: '<script>raw</script>', mainThreadStackTruncated: true,
      messageWhenMillis: 0, foreground: false, anrInfo: { status: 'unavailable', reason: 'not_found', truncated: false },
      trace: { status: 'partial', reason: 'size_limit', truncated: true, source: 'art_first_write', text: 'raw trace' },
      diagnostics: { memory: { status: 'ok', truncated: false, totalPssBytes: 0 },
        openFiles: { status: 'unavailable', reason: 'permission_denied', truncated: false, entries: [] } } },
    mainThreadJava: { status: 'symbolicated', text: 'restored.main()', symbolFileId: 'mapping-1', symbolFileRevision: 2 },
    traceJava: { status: 'partial', reason: 'output_limit', text: 'restored trace\n- locked', symbolFileId: 'mapping-1', symbolFileRevision: 2 },
  }
}

/** 合成同设备不同事件。 */
function batch(start: number, size: number) {
  return { appId: 'app-1', from: '', to: '', nextCursor: 'next', events: Array.from({ length: size }, (_, i) => ({
    ...detail('event-' + (i + start)).metadata, source: 'message_timeout' as const, group: detail().group,
    buildId: 'b1', osVersion: '35', anonymousDeviceId: 'demo', deviceModel: 'Phone', appVersion: '1', versionCode: 1,
  })) }
}

describe('ANR 详情', () => {
  beforeEach(() => {
    setActivePinia(createPinia()); vi.resetAllMocks()
    route.params.eventId = 'event-1'; route.fullPath = '/apps/app-1/anrs/events/event-1'
    route.query = {}
    Reflect.deleteProperty(route.params, 'fingerprint')
    vi.mocked(anrApi.overview).mockResolvedValue({ appId: 'app-1', from: '', to: '', eventCount: 1216, deviceCount: 86, issueCount: 1 })
    vi.mocked(anrApi.events).mockResolvedValue(batch(0, 50))
    vi.mocked(anrApi.event).mockResolvedValue(detail())
    vi.mocked(queryUserAnalysis).mockResolvedValue({ items: [], nextCursor: null })
  })

  /** 版本来源经过切换和刷新仍能恢复原问题页。 */
  it('切换同组上报后返回版本分析第 2 页', async () => {
    // 独立于详情的冻结版本窗口。
    const context = {source:'versions',v_base:'B',v_target:'T',v_baseFrom:'100',v_baseTo:'200',
      v_targetFrom:'200',v_targetTo:'300',v_ip:'2',v_tracking:'unhandled',v_category:'regression',v_is:'events'}
    route.query = context
    // 选择另一条现场，再按导航结果重新挂载。
    const wrapper = renderDetail()
    await flushPromises()
    await wrapper.findAll('.report')[3].trigger('click')
    expect(replace.mock.calls[0][0].query).toMatchObject({...context,eventId:'event-3'})
    wrapper.unmount()
    route.query = replace.mock.calls[0][0].query
    const refreshed = renderDetail()
    await flushPromises()
    expect(refreshed.text()).toContain('返回版本分析')
    expect(refreshed.text()).not.toContain('返回概述')
  })

  /** 销毁并重建详情页后，重新从接口获取保存的处理信息。 */
  it('提交正式组处理结果后重载保留状态、负责人、版本、备注和历史', async () => {
    // 正式主线程组的版本来自本次现场元数据。
    const item = detail()
    item.group = { ...item.group, status: 'formal', fingerprintVersion: 'anr-v1' }
    vi.mocked(anrApi.event).mockResolvedValue(item)
    await verifyTrackingReload(AnrEventDetailView, { appId: 'app-1', module: 'anr',
      fingerprintVersion: 'anr-v1', fingerprint: item.group.fingerprint }, item.metadata)
  })

  /** 切换正式组内上报保留草稿，权限变化和会话失效清除编辑入口。 */
  it('正式组处理记录跨上报共享并按应用角色授权', async () => {
    // 当前应用可写。
    useAppStore().apps = [{ appId: 'app-1', role: 'DEVELOPER' } as never]
    // 模拟正式问题。
    const fingerprint = 'a'.repeat(64)
    // 仅正式主线程组可以跟踪。
    const item = detail()
    item.group = { ...item.group, status: 'formal', fingerprintVersion: 'anr-v1', fingerprint }
    vi.mocked(anrApi.event).mockResolvedValue(item)
    // 路由指纹可能已过期。
    Reflect.set(route.params, 'fingerprint', 'b'.repeat(64))
    vi.mocked(issueTrackingApi.get).mockResolvedValue({
      module: 'anr', fingerprintVersion: 'anr-v1', fingerprint, status: 'OPEN', version: 0, tracked: false, fixVerification: notApplicable,
      assignee: null, fixedAppVersion: null, fixedVersionCode: null, fixedBuildId: null, note: null,
      updatedAt: null, updatedBy: null, resolvedAt: null, history: [], historyTotal: 0,
    })
    vi.mocked(issueTrackingApi.members).mockResolvedValue([])
    // 使用真实面板和响应式路由。
    const wrapper = mount(AnrEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    expect(issueTrackingApi.get).toHaveBeenCalledWith(expect.objectContaining({ fingerprint }), expect.any(AbortSignal))
    await wrapper.get('.tracking .tracking-toggle-btn').trigger('click')
    await wrapper.get('.tracking textarea').setValue('保留草稿')
    Reflect.set(route.params, 'fingerprint', fingerprint)
    route.params.eventId = 'event-2'
    route.fullPath += '?eventId=event-2'
    await flushPromises()
    expect(issueTrackingApi.get).toHaveBeenCalledTimes(1)
    expect(wrapper.get<HTMLTextAreaElement>('.tracking textarea').element.value).toBe('保留草稿')
    useAppStore().apps[0].role = 'VIEWER'
    await flushPromises()
    expect(wrapper.get('.tracking').text()).toContain('只读')
    expect(wrapper.find('.tracking form').exists()).toBe(false)
    window.dispatchEvent(new Event('apm:auth-expired'))
    await flushPromises()
    expect(wrapper.find('.tracking').exists()).toBe(false)
    wrapper.unmount()
    Reflect.deleteProperty(route.params, 'fingerprint')
  })

  /** 原始文本安全呈现，并保留截断、缺失、权限失败和零值。 */
  it('展示原文、分区状态和零值', async () => {
    const wrapper = mount(AnrEventDetailView, { global: { stubs: { AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' } } } })
    await flushPromises()
    expect(wrapper.text()).toContain('暂不支持跨版本问题跟踪')
    expect(issueTrackingApi.get).not.toHaveBeenCalled()
    await wrapper.findAll('.anr-stack .segmented-control button')[1].trigger('click')
    expect(wrapper.text()).toContain('<script>raw</script>')
    expect(wrapper.find('script').exists()).toBe(false)
    expect(wrapper.text()).toContain('采集内容已截断')
    expect(wrapper.text()).toContain('系统未提供')
    expect(wrapper.text()).toContain('权限受限')
    expect(wrapper.text()).toContain('0 B')
    expect(wrapper.text()).toContain('0 ms')
    expect(wrapper.text()).toContain('首次命中写入')
    expect(wrapper.text()).toContain('mapping 修订 2')
    expect(wrapper.text()).not.toContain('mapping-1')
    expect(wrapper.text()).not.toContain('SHA-256')
    expect(wrapper.text()).not.toContain('崩溃线程')
  })

  /** 两个分区独立切换，事件变化后优先还原。 */
  it('独立切换还原视图并在事件变化后重置', async () => {
    const wrapper = mount(AnrEventDetailView, { global: { stubs: { AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' } } } })
    await flushPromises()
    const panels = wrapper.findAll('.anr-stack')
    expect(panels[0].text()).toContain('restored.main()')
    expect(panels[1].text()).toContain('restored trace')
    expect(panels[1].text()).toContain('部分 Java 帧已还原')
    await panels[0].findAll('button')[1].trigger('click')
    await panels[1].findAll('button')[1].trigger('click')
    expect(panels[0].text()).toContain('<script>raw</script>')
    await panels[0].get('.stack-wrap-toggle').trigger('click')
    vi.mocked(anrApi.event).mockResolvedValue(detail('event-2'))
    route.params.eventId = 'event-2'; route.fullPath = '/apps/app-1/anrs/events/event-2'
    await flushPromises()
    expect(wrapper.findAll('.anr-stack')[0].find('.nowrap').exists()).toBe(false)
    expect(wrapper.findAll('.anr-stack')[0].text()).toContain('restored.main()')
  })

  /** 事件 ID 可复制并给出明确反馈。 */
  it('复制事件身份', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    const wrapper = mount(AnrEventDetailView, { global: { stubs: { AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' } } } })
    await flushPromises()
    expect(wrapper.get('.diagnosis > p .truncated-id').text()).toBe('event-1')
    await wrapper.get('.diagnosis > p .copy-icon-button').trigger('click')
    expect(writeText).toHaveBeenCalledWith('event-1')
    expect(wrapper.text()).toContain('已复制事件 ID')
  })

  /** 分区按钮只展示对应卡片，事件切换后回到主线程 Java 栈。 */
  it('通过按钮切换分区并在事件变化后重置', async () => {
    const wrapper = mount(AnrEventDetailView, { global: { stubs: { AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' } } } })
    await flushPromises()
    const tabs = wrapper.findAll('.detail-tabs button')
    expect(tabs.map(tab => tab.text())).toEqual(['主线程 Java 栈', '消息调度时序图', '系统 trace', 'ANR_INFO', '日志', '内存快照', 'FD 信息', '进程信息', 'AI分析'])
    expect(tabs[0].attributes('aria-selected')).toBe('true')
    // jsdom 的计算样式存在缓存，v-show 显隐直接断言内联 display。
    const displayOf = (selector: string) => (wrapper.find(selector).element as HTMLElement).style.display
    const stackDisplay = (index: number) => (wrapper.findAll('.anr-stack')[index].element as HTMLElement).style.display
    expect(displayOf('.anr-stack')).toBe('')
    expect(stackDisplay(1)).toBe('none')
    await tabs[8].trigger('click')
    expect(wrapper.get('.analysis-stub').text()).toBe('anr/event-1')
    await tabs[2].trigger('click')
    expect(stackDisplay(0)).toBe('none')
    expect(stackDisplay(1)).toBe('')
    await tabs[5].trigger('click')
    expect(displayOf('[aria-label="内存快照"]')).toBe('')
    expect(stackDisplay(1)).toBe('none')
    vi.mocked(anrApi.event).mockResolvedValue(detail('event-2'))
    route.params.eventId = 'event-2'; route.fullPath = '/apps/app-1/anrs/events/event-2'
    await flushPromises()
    expect(wrapper.findAll('.detail-tabs button')[0].attributes('aria-selected')).toBe('true')
    expect(stackDisplay(0)).toBe('')
  })

  /** 每个 ANR 分区的标签和面板双向关联，方向键切换真实选中项与焦点。 */
  it('通过键盘切换关联的详情面板', async () => {
    /** 挂入文档后可验证活动元素。 */
    const wrapper = mount(AnrEventDetailView, { attachTo: document.body, global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    /** 按页面顺序读取所有详情标签。 */
    const tabs = wrapper.findAll('.detail-tabs [role="tab"]')
    for (const tab of tabs) {
      /** 标签所控制的面板标识。 */
      const panelId = tab.attributes('aria-controls')
      expect(panelId).toBeTruthy()
      /** 面板须反向引用标签并可通过键盘进入。 */
      const panel = wrapper.get(`#${panelId}`)
      expect(panel.attributes('role')).toBe('tabpanel')
      expect(panel.attributes('aria-labelledby')).toBe(tab.attributes('id'))
      expect(panel.attributes('tabindex')).toBe('0')
    }
    ;(tabs[0].element as HTMLButtonElement).focus()
    await tabs[0].trigger('keydown', { key: 'ArrowRight' })
    expect(document.activeElement).toBe(tabs[1].element)
    expect(tabs[1].attributes('aria-selected')).toBe('true')
    expect((wrapper.get('#anr-detail-panel-dispatch').element as HTMLElement).style.display).toBe('')
    expect((wrapper.get('#anr-detail-panel-main').element as HTMLElement).style.display).toBe('none')
    wrapper.unmount()
  })

  /** 更换事件后调度筛选和所选消息不会沿用上一次现场。 */
  it('切换事件时重置消息调度状态', async () => {
    const first = detail()
    first.anr.dispatchTimeline = { status: 'ok', truncated: false, history: [
      { type: 'long_message', startOffsetUs: -300000, endOffsetUs: 0, wallTimeUs: 300000, count: 1 },
    ] }
    vi.mocked(anrApi.event).mockResolvedValue(first)
    const wrapper = mount(AnrEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    await wrapper.get('#anr-detail-tab-dispatch').trigger('click')
    await wrapper.get('#anr-detail-panel-dispatch input[type="checkbox"]').setValue(true)
    const second = detail('event-2')
    second.anr.dispatchTimeline = { status: 'ok', truncated: false, history: [
      { type: 'short_group', startOffsetUs: -100000, endOffsetUs: 0, wallTimeUs: 100000, count: 1 },
    ] }
    vi.mocked(anrApi.event).mockResolvedValue(second)
    route.params.eventId = 'event-2'; route.fullPath = '/apps/app-1/anrs/events/event-2'
    await flushPromises()
    await wrapper.get('#anr-detail-tab-dispatch').trigger('click')
    expect((wrapper.get('#anr-detail-panel-dispatch input[type="checkbox"]').element as HTMLInputElement).checked).toBe(false)
    expect(wrapper.get('#anr-detail-panel-dispatch').text()).toContain('短消息组')
  })

  /** 切换事件后旧请求的迟到响应不得覆盖新事件的调度快照。 */
  it('切换事件时忽略旧事件的迟到响应', async () => {
    /** 延迟兑现的旧事件请求及其控制句柄。 */
    let resolveFirst!: (value: AnrEventDetail) => void
    const firstPending = new Promise<AnrEventDetail>(resolve => { resolveFirst = resolve })
    const first = detail('event-1')
    first.anr.dispatchTimeline = { status: 'ok', truncated: false, history: [
      { type: 'long_message', startOffsetUs: -300_000, endOffsetUs: 0, wallTimeUs: 300_000, count: 1,
        handler: 'example.StaleHandler' },
    ] }
    const second = detail('event-2')
    second.anr.dispatchTimeline = { status: 'ok', truncated: false, history: [
      { type: 'short_group', startOffsetUs: -100_000, endOffsetUs: 0, wallTimeUs: 100_000, count: 1 },
    ] }
    vi.mocked(anrApi.event).mockReturnValueOnce(firstPending).mockResolvedValueOnce(second)
    const wrapper = mount(AnrEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
    } } })
    route.params.eventId = 'event-2'; route.fullPath = '/apps/app-1/anrs/events/event-2'
    await flushPromises()
    resolveFirst(first)
    await flushPromises()
    await wrapper.get('#anr-detail-tab-dispatch').trigger('click')
    expect(wrapper.get('#anr-detail-panel-dispatch').text()).toContain('短消息组')
    expect(wrapper.get('#anr-detail-panel-dispatch').text()).not.toContain('StaleHandler')
  })

  /** 独立于游标页的全量分母以及事件键去重。 */
  it('默认选择最新上报，续页保留同一设备不同事件，游标失效重查', async () => {
    Object.assign(route.params, { eventId: '', fingerprint: 'a'.repeat(64) })
    route.query = { from: '2026-11-19T00:00:00Z', to: '2026-11-21T00:00:00Z' }
    vi.mocked(anrApi.events).mockResolvedValueOnce(batch(0, 50)).mockResolvedValueOnce(batch(49, 3))
      .mockRejectedValueOnce(new ApiError({ code: 'INVALID_CURSOR', message: '游标失效', status: 400 }))
    /** 不挂载共享导航。 */
    const wrapper = renderDetail()
    await flushPromises()
    expect(wrapper.text()).toContain('1216 次 · 86 台设备')
    expect(replace).toHaveBeenCalledWith(expect.objectContaining({ query: expect.objectContaining({ eventId: 'event-0' }) }))
    expect(wrapper.findAll('.report')).toHaveLength(50)
    await wrapper.get('.report-scroll .button').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('.report')).toHaveLength(52)
    await wrapper.get('.report-scroll .button').trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '重新查询')!.trigger('click')
    await flushPromises()
    expect(wrapper.findAll('.report')).toHaveLength(50)
    expect(vi.mocked(anrApi.events).mock.calls[3][2]).toBeUndefined()
  })

  /** 折叠不卸载详情和列表。 */
  it('保留选中、滚动和时序分区，旧地址按事件固定窗口', async () => {
    /** 直达工作区。 */
    const wrapper = renderDetail()
    await flushPromises()
    expect(vi.mocked(anrApi.events).mock.calls[0][1].to).toBe('2026-11-20T00:00:00.001Z')
    await wrapper.get('#anr-detail-tab-dispatch').trigger('click')
    wrapper.get('.report-scroll').element.scrollTop = 240
    await wrapper.get('.rail-toggle').trigger('click')
    expect(wrapper.get('.rail-toggle').attributes('aria-expanded')).toBe('false')
    await wrapper.get('.rail-toggle').trigger('click')
    expect(wrapper.get('.report-scroll').element.scrollTop).toBe(240)
    expect(wrapper.get('#anr-detail-tab-dispatch').attributes('aria-selected')).toBe('true')
    expect(wrapper.findAll('[aria-pressed=true].report')).toHaveLength(1)
    expect(anrApi.event).toHaveBeenCalledTimes(1)
    expect(anrApi.events).toHaveBeenCalledTimes(1)
    await wrapper.findAll('.report')[3].trigger('click')
    expect(replace).toHaveBeenCalledWith(expect.objectContaining({ query: expect.objectContaining({ eventId: 'event-3' }) }))
  })

  /** 已移组时保留指定现场，原组不混入该记录。 */
  it('旧组为空，重归组直达仍显示指定事件', async () => {
    Object.assign(route.params, { eventId: '', fingerprint: 'b'.repeat(64) })
    route.query = { eventId: 'event-1', origin: 'issues', page: '3', sortBy: 'eventCount', order: 'asc',
      from: '2026-11-19T00:00:00Z', to: '2026-11-21T00:00:00Z' }
    vi.mocked(anrApi.events).mockResolvedValue({ ...batch(0, 0), nextCursor: null })
    /** 旧指纹地址。 */
    const wrapper = renderDetail()
    await flushPromises()
    expect(wrapper.text()).toContain('归组已变化')
    expect(wrapper.text()).toContain('当前问题已无上报')
    expect(wrapper.text()).toContain('返回问题列表')
    expect(wrapper.text()).toContain('restored trace')
    expect(replace).not.toHaveBeenCalled()
  })

  /** 统计、列表、详情独立失败与会话清理。 */
  it('保留授权范围内可见区域，过期后清空所有数据', async () => {
    Object.assign(route.params, { fingerprint: 'a'.repeat(64) })
    route.query = { from: '2026-11-19T00:00:00Z', to: '2026-11-21T00:00:00Z' }
    vi.mocked(anrApi.event).mockRejectedValueOnce(new ApiError({ status: 404, message: '无法查看' }))
    vi.mocked(anrApi.overview).mockRejectedValueOnce(new Error())
    vi.mocked(anrApi.events).mockRejectedValueOnce(new Error())
    /** 独立区域。 */
    const wrapper = renderDetail()
    await flushPromises()
    expect(wrapper.text()).not.toContain('restored trace')
    expect(replace).not.toHaveBeenCalled()
    for (const button of wrapper.findAll('button').filter(b => b.text() === '重试')) await button.trigger('click')
    await flushPromises()
    expect(wrapper.findAll('.report')).toHaveLength(50)
    expect(wrapper.text()).toContain('restored trace')
    expect(wrapper.text()).toContain('1216 次')
    window.dispatchEvent(new Event('apm:auth-expired'))
    await flushPromises()
    expect(wrapper.findAll('.report')).toHaveLength(0)
    expect(wrapper.text()).not.toContain('restored trace')
    expect(wrapper.text()).not.toContain('1216 次')
  })

  /** 默认主线程分区不查前序卡顿；切到时序图按需加载，切换事件与会话失效立即取消并清理。 */
  it('在消息调度时序图分区按需关联前序卡顿并在事件切换与会话失效时清理', async () => {
    /** 合法设备摘要与进程 ID，确保面板可发起前序卡顿查询。 */
    const deviceId = 'c'.repeat(64)
    const processId = '33333333-3333-4333-8333-333333333333'
    const capturedAt = Date.parse('2026-11-20T00:00:00.000Z')
    const firstEvent = detail('event-1')
    firstEvent.metadata.anonymousDeviceId = deviceId
    firstEvent.metadata.processId = processId
    firstEvent.anr.dispatchTimeline = { status: 'ok', truncated: false, capturedAt, history: [] }

    const secondEvent = detail('event-2')
    secondEvent.metadata.anonymousDeviceId = deviceId
    secondEvent.metadata.processId = processId
    secondEvent.anr.dispatchTimeline = { status: 'ok', truncated: false, capturedAt: capturedAt + 10_000, history: [] }

    vi.mocked(anrApi.event).mockResolvedValueOnce(firstEvent).mockResolvedValueOnce(secondEvent)
    vi.mocked(queryUserAnalysis).mockResolvedValueOnce({
      items: [{
        eventId: 'jank-pre-1',
        type: 'jank',
        deviceId,
        sessionId: 'session',
        processId,
        occurredAt: capturedAt - 5_000,
        receivedAt: capturedAt - 4_000,
        summary: 'CheckoutActivity · 920 ms',
        appVersion: '1',
        deviceModel: 'Pixel',
      }],
      nextCursor: null,
    })

    const wrapper = renderDetail()
    await flushPromises()
    // 默认处于主线程 Java 栈页签，不触发前序卡顿请求。
    expect(queryUserAnalysis).not.toHaveBeenCalled()

    // 切换到消息调度时序图页签后触发按需加载并展示关联结果。
    await wrapper.get('#anr-detail-tab-dispatch').trigger('click')
    await flushPromises()
    expect(queryUserAnalysis).toHaveBeenCalledTimes(1)
    expect(wrapper.get('#anr-detail-panel-dispatch').text()).toContain('CheckoutActivity · 920 ms')

    // 切换 ANR 事件后回到主线程页签，清空上一事件的前序卡顿且不提前发新请求。
    route.params.eventId = 'event-2'
    route.fullPath = '/apps/app-1/anrs/events/event-2'
    await flushPromises()
    expect(wrapper.text()).not.toContain('CheckoutActivity · 920 ms')
    expect(queryUserAnalysis).toHaveBeenCalledTimes(1)

    // 再次进入时序图触发在途请求，随后会话失效必须立即中止该请求并清空页面。
    let inflightSignal: AbortSignal | undefined
    vi.mocked(queryUserAnalysis).mockImplementationOnce((_appId, _body, signal) => {
      inflightSignal = signal
      return new Promise(() => {})
    })
    await wrapper.get('#anr-detail-tab-dispatch').trigger('click')
    await flushPromises()
    expect(inflightSignal?.aborted).toBe(false)

    window.dispatchEvent(new Event('apm:auth-expired'))
    await flushPromises()
    expect(inflightSignal?.aborted).toBe(true)
    expect(wrapper.find('#anr-detail-panel-dispatch').exists()).toBe(false)
  })
})

/** 仅替换全局导航。 */
function renderDetail() {
  return mount(AnrEventDetailView, { global: { stubs: { AppLayout: { template: '<div><slot /></div>' },
    RouterLink: { template: '<a><slot /></a>' } } } })
}
