/** 只检查面板收到的事件身份，避免访问网络。 */
vi.mock('../components/EventAnalysisPanel.vue', () => ({ default: {
  props: ['eventType', 'eventId'], template: '<div class="analysis-stub">{{ eventType }}/{{ eventId }}</div>',
} }))
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/http'
import MemoryLeakReportDetailView from './MemoryLeakReportDetailView.vue'

/** 报告深链接带回问题详情所需的筛选和页码。 */
const route = vi.hoisted(() => ({ params: { appId: 'app-1', eventId: 'event-1' }, query: { issueSignature: 'sig-a', reportPage: '2', page: '3' } as Record<string, string>, fullPath: '/report/event-1' }))
/** 单报告接口模拟。 */
const api = vi.hoisted(() => ({ report: vi.fn() }))
vi.mock('vue-router', async (importOriginal) => ({ ...await importOriginal<typeof import('vue-router')>(), useRoute: () => route }))
vi.mock('../api/memoryLeakApi', () => ({ memoryLeakApi: api }))

/** 构造包含真实样本字段形态的可控报告。 */
function report() {
  return { eventId: 'event-1', occurredAt: '2026-01-01T12:00:00Z', receivedAt: '2026-01-01T12:01:00Z',
    packageName: 'com.example', appVersion: '1.0', versionCode: 1, anonymousDeviceId: 'device', processName: 'main',
    sessionId: 'session-1' as string | null, processId: 'process-1' as string | null,
    buildId: null, environment: null, channel: null, deviceModel: 'Pixel', scene: 'Home', manufacturer: 'Example', sdkInt: 34,
    dumpReason: 'reason_thread_oom', paths: [{ signature: 'sig-a', gcRoot: 'Thread', leakReason: 'Activity Leak', instanceCount: 1,
      path: [{ reference: 'com.example.Widget', referenceType: 'instance' }] }],
    report: { runningInfo: { dumpReason: 'reason_thread_oom', threadCount: '721', pss: '69.04785mb', threadList: ['Thread-2,Thread-3'] },
      leakObjects: [{ className: 'android.graphics.Bitmap', objectId: '123', size: '2073600', extDetail: '1920 x 1080' }],
      classInfos: [{ className: 'com.example.Widget', instanceCount: '2' }] } }
}

/** 隔离应用壳层和引用链组件，保留真实页面行为。 */
function render() {
  return mount(MemoryLeakReportDetailView, { global: { stubs: {
    AppLayout: { template: '<main><slot /></main>' }, MemoryLeakPathChain: { template: '<div>引用链节点</div>' }, RouterLink: RouterLinkStub,
  } } })
}

describe('MemoryLeakReportDetailView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    route.query = { issueSignature: 'sig-a', reportPage: '2', page: '3' }
    api.report.mockResolvedValue(report())
  })

  it('保留全部路径的原始顺序，仅允许组件泄漏固定来源报告', async () => {
    /** 混合报告中间的数组路径仍可展开。 */
    const value = report()
    value.paths = ['Activity Leak', 'Primitive Array Size Over Threshold', 'Fragment Leak'].map(
      (leakReason, index) => ({ ...value.paths[0], signature: 'path-' + index, leakReason }))
    api.report.mockResolvedValue(value)
    /** 检查每条路径自己的提示和导航目标。 */
    const view = render()
    await flushPromises()
    await view.get('#memory-tab-analysis').trigger('click')
    expect(view.get('.analysis-stub').text()).toBe('memory-leak/' + value.eventId)
    await view.get('#memory-tab-path').trigger('click')
    /** 折叠态同样显示不纳入统计的说明。 */
    const paths = view.findAll('.report-path')
    expect(paths).toHaveLength(3)
    paths.forEach((path, index) => {
      expect(path.get('summary').text()).toContain(value.paths[index].leakReason)
      expect(path.text()).toContain('引用链节点')
      expect(path.text().includes('不计入泄漏问题统计')).toBe(index === 1)
      expect(path.find('.issue-link').exists()).toBe(index !== 1)
    })
    /** 两个可跳转入口都必须携带原始事件。 */
    const links = view.findAllComponents(RouterLinkStub).filter(link => link.text() === '查看问题详情')
    expect(links.map(link => link.props('to'))).toEqual([0, 2].map(index => expect.objectContaining({
      params: { appId: 'app-1', signature: 'path-' + index },
      query: expect.objectContaining({ originEventId: 'event-1' }),
    })))
  })

  it('线程触发时展开线程分组并突出线程数，Bitmap 保留 SDK 原值', async () => {
    const wrapper = render()
    await flushPromises()
    expect(wrapper.get('[aria-selected="true"]').text()).toContain('引用链')
    await wrapper.get('#memory-tab-metadata').trigger('click')
    expect(wrapper.get('#memory-panel-metadata').isVisible()).toBe(true)
    expect(wrapper.get('#memory-panel-path').isVisible()).toBe(false)
    await wrapper.get('#memory-tab-threads').trigger('click')
    expect(wrapper.get('section[aria-label="线程分组"]').isVisible()).toBe(true)
    expect(wrapper.get('.thread-group summary').text()).toContain('Thread-* ×2')
    expect(wrapper.get('[data-metric="threadCount"]').classes()).toContain('highlighted')
    expect(wrapper.get('[data-metric="threadCount"]').text()).toContain('721')
    expect(wrapper.get('[aria-label="大对象"]').text()).toContain('2073600')
    expect(wrapper.get('[aria-label="大对象"]').text()).toContain('1920 x 1080')
    expect(wrapper.get('[aria-label="大对象"]').text()).not.toContain('1.98 MB')
    const back = wrapper.findAllComponents(RouterLinkStub).find((link) => link.text() === '返回问题详情')
    expect(back?.props('to')).toEqual(expect.objectContaining({ name: 'memory-leak-issue-detail', params: { appId: 'app-1', signature: 'sig-a' }, query: expect.objectContaining({ reportPage: '2', page: '3' }) }))
  })

  /** 报告详情采用与其他事件一致的标识名称，并将进程名与进程 ID 区分。 */
  it('分别显示和复制设备 ID、启动 ID、进程 ID，并保留进程名', async () => {
    /** 捕获复制动作，确认进程 ID 使用真实值。 */
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    /** 已加载报告的详情页面。 */
    const wrapper = render()
    await flushPromises()
    /** 页面中所有元数据标签。 */
    const labels = wrapper.findAll('dt').map((item) => item.text())
    expect(labels).toEqual(expect.arrayContaining(['设备 ID', '启动 ID', '进程 ID', '进程名']))
    expect(labels).not.toEqual(expect.arrayContaining(['匿名设备', '会话', '进程']))
    expect(wrapper.get('.identity-fields').findAll('code').map((item) => item.text())).toEqual(['device', 'session-1', 'process-1'])
    await wrapper.get('button[aria-label="复制进程 ID"]').trigger('click')
    expect(writeText).toHaveBeenCalledWith('process-1')
  })

  /** 历史报告没有进程 ID 时显示占位，不能以启动 ID 填充。 */
  it('进程 ID 缺失时禁用复制且不替换为启动 ID', async () => {
    /** 会话存在但进程 ID 缺失的报告。 */
    const value = report()
    value.processId = null
    api.report.mockResolvedValue(value)
    /** 展示历史记录的详情页面。 */
    const wrapper = render()
    await flushPromises()
    expect(wrapper.get('.identity-fields').findAll('code').map((item) => item.text())).toEqual(['device', 'session-1', '—'])
    expect(wrapper.get('button[aria-label="复制进程 ID"]').element).toHaveProperty('disabled', true)
  })

  it('线程列表和引用链缺失时显示空状态，其余异常数值保留原文', async () => {
    const value = report()
    value.paths = []
    value.dumpReason = 'unknown'
    value.report.runningInfo = { dumpReason: 'unknown', threadCount: '异常', pss: '无法解析', threadList: [] as unknown as string[] }
    api.report.mockResolvedValue(value)
    const wrapper = render()
    await flushPromises()
    expect(wrapper.get('[aria-label="线程分组"]').text()).toContain('没有线程列表数据')
    expect(wrapper.get('[aria-label="线程分组"]').text()).not.toContain('0 个线程')
    expect(wrapper.get('[aria-selected="true"]').text()).toBe('运行快照')
    expect(wrapper.get('[aria-label="疑似问题"]').text()).toContain('该报告没有疑似问题引用链')
    expect(wrapper.get('[data-metric="pss"]').text()).toContain('无法解析')
  })

  it('404 显示失败状态并提供重试', async () => {
    api.report.mockRejectedValue(new ApiError({ status: 404, code: 'EVENT_NOT_FOUND', message: '报告不存在' }))
    const wrapper = render()
    await flushPromises()
    expect(wrapper.get('.error-state').text()).toContain('报告不存在')
    expect(wrapper.get('.error-state button').text()).toContain('重试')
  })

  /** 列表的 signature 是筛选条件，不能误判为问题详情来源。 */
  it('从应用报告列表返回时恢复签名筛选和分页', async () => {
    route.query = { fromReportList: '1', signature: 'filter-signature', dumpReason: 'manual', page: '4', pageSize: '50' }
    /** 展示来源上下文的报告页面。 */
    const wrapper = render()
    await flushPromises()
    /** 用户可见的返回链接。 */
    const back = wrapper.findAllComponents(RouterLinkStub).find((link) => link.text() === '返回全部报告')
    expect(back?.props('to')).toEqual({ name: 'memory-leak-reports', params: { appId: 'app-1' },
      query: { signature: 'filter-signature', dumpReason: 'manual', page: '4', pageSize: '50' } })
  })

  it('旧链接的来源签名只能指向本报告中对应的组件泄漏', async () => {
    /** 另一条可追踪路径不能让大图签名通过校验。 */
    const value = report()
    value.paths.push({ ...value.paths[0], signature: 'bitmap', leakReason: 'Bitmap Size Over Threshold' })
    route.query = { issueSignature: 'bitmap', fromReportList: '1', keyword: 'Bitmap', page: '4' }
    api.report.mockResolvedValue(value)
    /** 面包屑及返回按钮均应回到原列表。 */
    const view = render()
    await flushPromises()
    expect(view.text()).toContain('返回全部报告')
    expect(view.findAllComponents(RouterLinkStub).map(link => link.props('to'))).not.toContainEqual(
      expect.objectContaining({ params: { appId: 'app-1', signature: 'bitmap' } }))
  })

  /** 同时存在两个来源标记时，问题详情的来源优先。 */
  it('优先返回问题详情并移除报告列表来源标记', async () => {
    route.query = { issueSignature: 'sig-a', fromReportList: '1', page: '3', reportPage: '2' }
    /** 展示具有双重来源标记的报告页面。 */
    const wrapper = render()
    await flushPromises()
    /** 返回问题详情的路由。 */
    const back = wrapper.findAllComponents(RouterLinkStub).find((link) => link.text() === '返回问题详情')
    expect(back?.props('to')).toEqual({ name: 'memory-leak-issue-detail', params: { appId: 'app-1', signature: 'sig-a' },
      query: { page: '3', reportPage: '2' } })
  })

  it('切入原文才展示可复制的纯文本 JSON', async () => {
    const value = report()
    value.report.classInfos[0].className = '<script>alert(1)</script>'
    api.report.mockResolvedValue(value)
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    const wrapper = render()
    await flushPromises()
    const raw = wrapper.get('section[aria-label="原始报告"]')
    expect(raw.find('pre').exists()).toBe(false)
    await wrapper.get('#memory-tab-raw').trigger('click')
    expect(raw.get('pre').isVisible()).toBe(true)
    expect(raw.get('pre').text()).toContain('<script>alert(1)</script>')
    expect(raw.find('script').exists()).toBe(false)
    expect(raw.get('button').text()).toBe('复制 JSON')
    expect(raw.find('button svg.copy-icon-svg').exists()).toBe(true)
    expect(wrapper.get('.report-header-sub .truncated-id').text()).toBe('event-1')
    expect(wrapper.find('.report-header-sub .copy-icon-button').exists()).toBe(true)
    await raw.get('button').trigger('click')
    expect(writeText).toHaveBeenCalledWith(expect.stringContaining('<script>alert(1)</script>'))
  })
})
