import { notApplicable, verifyTrackingReload } from './issueTrackingTestSupport'
import { issueTrackingApi } from '../api/issueTrackingApi'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { reactive } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import CrashEventDetailView from './CrashEventDetailView.vue'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import { crashApi, requireCurrentCrash } from '../api/crashApi'

import CrashReports from '../components/CrashReports.vue'
import FilterBar from '../components/FilterBar.vue'
import { RouterLinkStub } from '@vue/test-utils'
/** 记录详情内部导航。 */
const navigation = { replace: vi.fn(), push: vi.fn() }
/** 当前地址。 */
const routeMock = reactive({
  params: { appId: 'app-1', eventId: 'event-1' },
  query: {},
  fullPath: '/apps/app-1/crashes/events/event-1',
})

vi.mock('../api/issueTrackingApi', () => ({ issueTrackingApi: { get: vi.fn(), members: vi.fn(), put: vi.fn() } }))
vi.mock('vue-router', () => ({
  useRoute: () => routeMock,
  useRouter: () => navigation,
  RouterLink: { template: '<a><slot /></a>' },
}))

vi.mock('../api/crashApi', async importOriginal => ({
  ...await importOriginal<typeof import('../api/crashApi')>(),
  crashApi: { event: vi.fn() },
  errorMessage: (error: unknown) => error instanceof Error ? error.message : '请求失败',
  isAbortError: () => false,
}))

vi.mock('../components/CrashReports.vue', () => ({ default: { template: '<aside />' } }))
vi.mock('../components/EventAnalysisPanel.vue', () => ({ default: { props: ['appId', 'eventId'], template: '<section class="analysis-stub" :data-event="eventId" />' } }))
vi.mock('../components/EventIdentityFields.vue', () => ({ default: { template: '<div />' } }))
vi.mock('../components/StatusMessage.vue', () => ({ default: { props: ['message'], template: '<div>{{ message }}</div>' } }))

const mockedCrashApi = vi.mocked(crashApi)

/** 构造详情响应，便于覆盖固定还原结果和缺少 mapping 的页面状态。 */
function eventResponse(overrides: Partial<Awaited<ReturnType<typeof crashApi.event>>> = {}) {
  return {
    appId: 'app-1', eventId: 'event-1', packageName: 'com.example.app',
    occurredAt: '2026-09-19T00:00:00Z', receivedAt: '2026-09-19T00:00:01Z',
    sessionId: null, processId: null, anonymousDeviceId: null, appVersion: '1.0', versionCode: 1,
    buildId: 'release-1', channel: 'prod', environment: 'release', osVersion: '35', deviceModel: 'demo',
    networkType: null, exceptionType: 'java.lang.IllegalStateException', fingerprint: 'fingerprint',
    fingerprintVersion: 'resolved-v1', symbolicationStatus: 'symbolicated' as const,
    groupingKind: 'resolved' as const, crashKind: 'jvm', fatal: true, symbolFileSha256: 'a'.repeat(64), processedAt: '2026-11-05T00:00:00Z',
    stack: { format: 'retrace_text' as const, content: 'com.example.RealClass.realMethod(RealClass.java:42)' },
    symbolFileId: 'symbol-1', symbolFileRevision: 2, symbolicationReason: null,
    diagnostics: null,
    ...overrides,
  }
}

describe('CrashEventDetailView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    routeMock.query = {}
    routeMock.params.appId = 'app-1'
    routeMock.params.eventId = 'event-1'
    routeMock.fullPath = '/apps/app-1/crashes/events/event-1'
    mockedCrashApi.event.mockResolvedValue(eventResponse())
  })

  /** 版本来源经过切换和刷新仍能恢复原问题页。 */
  it('切换同组上报后返回版本分析第 2 页', async () => {
    // 独立于详情的冻结版本窗口。
    const context = {source:'versions',v_base:'B',v_target:'T',v_baseFrom:'100',v_baseTo:'200',
      v_targetFrom:'200',v_targetTo:'300',v_ip:'2',v_tracking:'unhandled',v_category:'regression',v_is:'events'}
    routeMock.query = context
    // 记录用户切换和筛选触发的导航。
    const wrapper = mount(CrashEventDetailView, {global:{stubs:{
      AppLayout:{template:'<div><slot/></div>'},RouterLink:RouterLinkStub,
    }}})
    await flushPromises()
    wrapper.getComponent(CrashReports).vm.$emit('select','event-2')
    expect(navigation.replace.mock.calls[0][0].query).toMatchObject({...context,eventId:'event-2'})
    const bar = wrapper.getComponent(FilterBar)
    bar.vm.$emit('submit',{...bar.props('modelValue'),appVersion:'next'})
    expect(navigation.push.mock.calls[0][0].query).toMatchObject({...context,appVersion:'next'})
    routeMock.query = navigation.push.mock.calls[0][0].query
    await flushPromises()
    expect(wrapper.findAllComponents(RouterLinkStub).find(link=>link.text()==='返回版本分析')!.props('to'))
      .toEqual({name:'versions',params:{appId:'app-1'},query:{base:'B',target:'T',baseFrom:'100',baseTo:'200',
        targetFrom:'200',targetTo:'300',ip:'2',tracking:'unhandled',category:'regression',is:'events'}})
    wrapper.unmount()
  })

  /** 销毁并重建详情页后，重新从接口获取保存的处理信息。 */
  it('提交正式组处理结果后重载保留状态、负责人、版本、备注和历史', async () => {
    // 正式 JVM 样本带有可用于修复锚点的构建标识。
    const item = eventResponse({ fingerprint: 'a'.repeat(64) })
    mockedCrashApi.event.mockResolvedValue(item)
    await verifyTrackingReload(CrashEventDetailView, { appId: 'app-1', module: 'jvm',
      fingerprintVersion: 'resolved-v1', fingerprint: item.fingerprint }, item)
  })

  /** 切换正式组内上报保留草稿，权限变化和会话失效清除编辑入口。 */
  it('正式组处理记录跨上报共享并按应用角色授权', async () => {
    // 当前应用可写。
    useAppStore().apps = [{ appId: 'app-1', role: 'DEVELOPER' } as never]
    // 模拟正式问题。
    const fingerprint = 'a'.repeat(64)
    mockedCrashApi.event.mockResolvedValue(eventResponse({ fingerprint }))
    // 路由指纹可能已过期。
    Reflect.set(routeMock.params, 'fingerprint', 'b'.repeat(64))
    vi.mocked(issueTrackingApi.get).mockResolvedValue({
      module: 'jvm', fingerprintVersion: 'resolved-v1', fingerprint, status: 'OPEN', version: 0, tracked: false, fixVerification: notApplicable,
      assignee: null, fixedAppVersion: null, fixedVersionCode: null, fixedBuildId: null, note: null,
      updatedAt: null, updatedBy: null, resolvedAt: null, history: [], historyTotal: 0,
    })
    vi.mocked(issueTrackingApi.members).mockResolvedValue([])
    // 使用真实面板和响应式路由。
    const wrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    expect(issueTrackingApi.get).toHaveBeenCalledWith(expect.objectContaining({ fingerprint }), expect.any(AbortSignal))
    await wrapper.get('.tracking .tracking-toggle-btn').trigger('click')
    await wrapper.get('.tracking textarea').setValue('保留草稿')
    Reflect.set(routeMock.params, 'fingerprint', fingerprint)
    routeMock.params.eventId = 'event-2'
    routeMock.fullPath += '?eventId=event-2'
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
    Reflect.deleteProperty(routeMock.params, 'fingerprint')
  })

  /** 详情展示固定还原结果，历史无副本时禁用原始视图。 */
  it('shows the fixed symbolication result with a disabled raw toggle', async () => {
    const wrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' },
      RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()

    expect(wrapper.text()).toContain('com.example.RealClass.realMethod')
    expect(wrapper.text()).toContain('revision 2')
    expect(wrapper.text()).not.toContain('App app-1')
    expect(wrapper.text()).not.toContain('实际符号表 ID')
    expect(wrapper.text()).not.toContain('实际 SHA-256')
    expect(wrapper.text()).not.toContain('symbol-1')
    expect(wrapper.text()).not.toContain('a'.repeat(64))
    expect(wrapper.findAll('.meta-item dt').map(item => item.text())).not.toContain('指纹')
    expect(wrapper.find('.issue-heading .truncated-id').text()).toBe('fingerprint')
    expect(wrapper.find('.issue-heading .copy-icon-button').exists()).toBe(true)
    expect(wrapper.get('.segmented-control button:disabled').text()).toBe('原始')
    expect(wrapper.text().includes('没有可展示的异常链')).toBe(false)
    expect(wrapper.find('.analysis-stub').exists()).toBe(true)
    wrapper.unmount()
  })

  /** Native 详情展示零地址和原始函数名，任何角色均不出现 JVM 操作入口。 */
  it.each(['OWNER', 'ADMIN', 'DEVELOPER', 'VIEWER'])('shows native raw details without JVM actions for %s', async role => {
    useAppStore().apps = [{ appId: 'app-1', role } as never]
    mockedCrashApi.event.mockResolvedValue(eventResponse({
      crashKind: 'native', symbolicationStatus: 'pending', groupingKind: 'temporary', symbolicationReason: 'missing_so',
      symbolFileId: null, symbolFileRevision: null, symbolFileSha256: null, processedAt: null,
      nativeFrameCounts: { symbolicated: 0, pending: 1, failed: 0, notApplicable: 0 },
      stack: { format: 'native_stack', content: { abi: 'arm64-v8a', systemTid: 7,
        signal: { number: 11, name: 'SIGSEGV', code: 1, faultAddress: '0x0' },
        registers: { status: 'ok', truncated: false, values: { pc: '0xffffffffffffffff' } },
        modules: [{ id: 'm1', name: 'liba.so', abi: 'arm64-v8a', elfBuildId: 'abcdef12' }],
        backtrace: { status: 'ok', truncated: false, frames: [{ index: 0, moduleId: 'm1', relativePc: '0x11', functionName: '<script>run</script>',
          resolution: { status: 'pending', reason: 'missing_so' } }] } } },
    }))
    const wrapper = mount(CrashEventDetailView, { global: { stubs: { AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' } } } })
    await flushPromises()
    expect(wrapper.text()).toContain('暂不支持跨版本问题跟踪')
    expect(issueTrackingApi.get).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('SIGSEGV')
    expect(wrapper.text()).toContain('主栈：已还原 0 · 等待 1')
    expect(wrapper.text()).toContain('缺少匹配的 SO 符号文件')
    expect(wrapper.text()).not.toContain('脱敏原始异常链')
    expect(wrapper.text()).toContain('0x0')
    expect(wrapper.text()).toContain('0xffffffffffffffff')
    expect(wrapper.text()).toContain('<script>run</script>')
    expect(wrapper.find('script').exists()).toBe(false)
    expect(wrapper.text()).toContain('Native 帧按实际符号来源独立处理')
    expect(wrapper.text()).not.toContain('上传此版本的 mapping')
    expect(wrapper.find('.analysis-stub').exists()).toBe(true)
    expect(wrapper.text().includes('上传此模块 SO')).toBe(['OWNER', 'ADMIN'].includes(role))
    wrapper.unmount()
  })

  /** Native 主栈成功不改变构建内临时归组。 */
  it('已还原 Native 仍保留临时指纹和构建标识', async () => {
    mockedCrashApi.event.mockResolvedValue(eventResponse({
      crashKind: 'native', groupingKind: 'temporary', fingerprintVersion: 'native-tmp-v1',
      symbolicationStatus: 'symbolicated', symbolFileId: null, symbolFileRevision: null, symbolFileSha256: null,
      nativeFrameCounts: { symbolicated: 1, pending: 0, failed: 0, notApplicable: 0 },
      stack: { format: 'native_stack', content: { abi: 'arm64-v8a', systemTid: 7,
        signal: { number: 11, name: 'SIGSEGV', code: 1 },
        registers: { status: 'ok', truncated: false, values: {} }, modules: [],
        backtrace: { status: 'ok', truncated: false, frames: [{ index: 0, relativePc: '0x11',
          resolution: { status: 'symbolicated', inline: [{ function: 'sample' }] } }] } } },
    }))
    /** 使用实际元数据和状态展示。 */
    const page = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: true,
    } } })
    await flushPromises()
    expect(page.get('.badge-success').text()).toBe('已还原')
    expect(page.text()).toContain('临时问题 · release-1')
    expect(page.text()).toContain('native-tmp-v1')
    expect(page.text()).not.toContain('正式问题')
    page.unmount()
  })

  /** 未还原时保留原始内容和原因，并安全渲染服务端返回的文本。 */
  it('keeps raw fallback and escapes retraced text', async () => {
    mockedCrashApi.event.mockResolvedValue(eventResponse({
      symbolicationStatus: 'pending', groupingKind: 'temporary',
      stack: { format: 'raw_chain', content: { kind: 'jvm', fatal: true, throwableChain: [] } },
      symbolFileId: null,
      symbolFileRevision: null,
      symbolicationReason: 'mapping_missing',
    }))
    const rawWrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' },
      RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    expect(rawWrapper.text()).toContain('当前 buildId 没有可用 mapping')
    expect(rawWrapper.text().includes('没有可展示的异常链')).toBe(true)
    expect(rawWrapper.find('.symbolicated-panel').exists()).toBe(false)

    mockedCrashApi.event.mockResolvedValue(eventResponse({
      stack: { format: 'retrace_text', content: '<script>alert(1)</script>\n候选二' },
    }))
    routeMock.fullPath = '/apps/app-1/crashes/events/event-1?refresh=2'
    const escapedWrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' },
      RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    expect(escapedWrapper.get('.stack-scroll').text()).toContain('<script>alert(1)</script>')
    expect(escapedWrapper.get('.stack-scroll').element.innerHTML).not.toContain('<script>alert(1)</script>')
    expect(escapedWrapper.text()).toContain('候选二')
    rawWrapper.unmount(); escapedWrapper.unmount()
  })

  /** 直接进入详情时 currentApp 未加载，角色来自应用列表且不能串应用。 */
  it('uses the current route app membership when opening detail directly', async () => {
    const store = useAppStore()
    store.apps = [{ appId: 'app-1', role: 'DEVELOPER' } as never]
    const wrapper = mount(CrashEventDetailView, { global: { stubs: { AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' } } } })
    await flushPromises()
    expect(wrapper.get('.analysis-stub').attributes('data-event')).toBe('event-1')
    expect(wrapper.text()).toContain('AI分析')
    store.apps = [{ appId: 'other-app', role: 'OWNER' } as never]
    await flushPromises()
    expect(wrapper.get('.analysis-stub').attributes('data-event')).toBe('event-1')
    wrapper.unmount()
  })

  /** 路由刷新后只保留最新单份材料，failed 仍可分析和由管理员管理文件。 */
  it('moves from failed raw chain to a fixed result after refresh', async () => {
    useAppStore().apps = [{appId:'app-1',role:'OWNER'} as never]
    mockedCrashApi.event.mockResolvedValue(eventResponse({symbolicationStatus:'failed',groupingKind:'temporary',symbolicationReason:'output_limit',
      stack:{format:'raw_chain',content:{kind:'jvm',fatal:true,throwableChain:[]}}}))
    const wrapper=mount(CrashEventDetailView,{global:{stubs:{AppLayout:{template:'<div><slot /></div>'},RouterLink:{template:'<a><slot /></a>'}}}})
    await flushPromises()
    expect(wrapper.text()).toContain('还原失败')
    expect(wrapper.text().includes('没有可展示的异常链')).toBe(true)
    expect(wrapper.text()).toContain('上传此版本的 mapping')
    mockedCrashApi.event.mockResolvedValue(eventResponse())
    routeMock.fullPath+='?refresh=current'
    await flushPromises()
    expect(wrapper.text().includes('没有可展示的异常链')).toBe(false)
    expect(wrapper.text()).toContain('首次成功结果已固定')
    expect(wrapper.find('.analysis-stub').exists()).toBe(true)
    wrapper.unmount()
  })

  /** 旧详情不会用空链或猜测字段降级展示。 */
  it('shows an explicit protocol error for an old backend detail', async () => {
    mockedCrashApi.event.mockImplementation(async()=>requireCurrentCrash({rawCrash:{},symbolicationStatus:'raw_only'} as never))
    const wrapper=mount(CrashEventDetailView,{global:{stubs:{AppLayout:{template:'<div><slot /></div>'},RouterLink:{template:'<a><slot /></a>'}}}})
    await flushPromises()
    expect(wrapper.text()).toContain('协议错误')
    expect(wrapper.text().includes('没有可展示的异常链')).toBe(false)
    expect(wrapper.find('.analysis-stub').exists()).toBe(false)
    wrapper.unmount()
  })

  /** 切换应用与事件后忽略旧请求的迟到结果，并显示主异常源端裁剪。 */
  it('ignores a late previous event after switching routes', async () => {
    let completeOld!: (value: ReturnType<typeof eventResponse>) => void
    mockedCrashApi.event.mockImplementationOnce(() => new Promise(resolve => { completeOld = resolve }))
    mockedCrashApi.event.mockResolvedValueOnce(eventResponse({
      appId: 'app-2', eventId: 'event-2', packageName: 'com.example.app2',
      diagnostics: { coreTruncation: { truncated: true, reason: 'size_limit' } },
    }))
    const wrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
    } } })
    routeMock.params.appId = 'app-2'
    routeMock.params.eventId = 'event-2'
    routeMock.fullPath = '/apps/app-2/crashes/events/event-2'
    await flushPromises()
    expect(wrapper.text()).toContain('包名 com.example.app2')
    expect(wrapper.text()).not.toContain('App app-2')
    expect(wrapper.text()).toContain('主异常在设备端因大小限制被裁剪')
    completeOld(eventResponse())
    await flushPromises()
    expect(wrapper.text()).toContain('包名 com.example.app2')
    expect(wrapper.text()).not.toContain('com.example.app ')
    expect(wrapper.text()).not.toContain('event-1')
    wrapper.unmount()
  })

  /** 全局 401 事件到达时，即使页面尚未跳转也要清除已显示的诊断和选择。 */
  it('clears displayed diagnostics immediately on authentication expiry', async () => {
    /** 合成的线程和日志现场，不包含实际用户数据。 */
    const diagnostic = {
      otherThreads: { status: 'ok' as const, truncated: false, threads: [
        { javaId: '2', name: 'synthetic-thread', state: 'WAITING', priority: 5, daemon: false,
          mainThread: true, truncated: false, symbolicationStatus: 'pending' as const,
          stack: { format: 'raw_frames' as const, content: [] } },
      ] },
      logcat: { status: 'ok' as const, truncated: false,
        main: { status: 'ok' as const, truncated: false, lines: ['synthetic-main-log'] },
        events: { status: 'ok' as const, truncated: false, lines: ['synthetic-events-log'] } },
    }
    mockedCrashApi.event.mockResolvedValue(eventResponse({ diagnostics: diagnostic }))
    /** 页面保持挂载，以模拟跳转登录页尚未完成。 */
    const wrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    await wrapper.findAll('[aria-label="日志缓冲区"] button')[2].trigger('click')
    expect(wrapper.text()).toContain('synthetic-thread')
    expect(wrapper.text()).toContain('synthetic-events-log')

    window.dispatchEvent(new CustomEvent('apm:auth-expired'))
    await flushPromises()
    expect(wrapper.text()).toContain('登录状态已失效')
    expect(wrapper.text()).not.toContain('synthetic-thread')
    expect(wrapper.text()).not.toContain('synthetic-events-log')
    expect(wrapper.find('.thread-list').exists()).toBe(false)

    // 跳转尚未完成时，其他路由变化也不能重新请求旧事件。
    routeMock.fullPath += '?refresh=after-expiry'
    await flushPromises()
    expect(mockedCrashApi.event).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  /** 会话失效和主动退出都必须取消在途请求，并拒绝在取消后返回的旧详情。 */
  it.each(['expired', 'logout'] as const)('ignores late detail after %s', async mode => {
    /** 模拟已登录用户，确保覆盖真实会话从有效到失效的转换。 */
    const session = useSessionStore()
    session.user = { id: 'user-1', email: 'test@example.invalid', platformAdmin: false, displayName: '测试用户' }
    /** 测试主动延迟返回的旧请求。 */
    let completeOld!: (value: ReturnType<typeof eventResponse>) => void
    mockedCrashApi.event.mockImplementationOnce(() => new Promise(resolve => { completeOld = resolve }))
    /** 在途请求所属的页面。 */
    const wrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
    } } })
    /** 真实传输层收到的中止信号。 */
    const signal = mockedCrashApi.event.mock.calls[0][2] as AbortSignal
    expect(signal.aborted).toBe(false)

    if (mode === 'expired') {
      session.handleExpired()
      window.dispatchEvent(new CustomEvent('apm:auth-expired'))
    } else {
      session.clear()
    }
    expect(signal.aborted).toBe(true)
    completeOld(eventResponse({ exceptionType: 'synthetic-late-crash' }))
    await flushPromises()
    expect(wrapper.text()).toContain('登录状态已失效')
    expect(wrapper.text()).not.toContain('synthetic-late-crash')
    expect(wrapper.find('.detail-tabs').exists()).toBe(false)

    // 同一组件仍挂载时重新建立会话，只接受新会话发出的请求结果。
    mockedCrashApi.event.mockResolvedValueOnce(eventResponse({ exceptionType: 'synthetic-new-session' }))
    session.user = { id: 'user-2', email: 'new@example.invalid', platformAdmin: false, displayName: '新用户' }
    await flushPromises()
    expect(mockedCrashApi.event).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('synthetic-new-session')
    expect(wrapper.text()).not.toContain('synthetic-late-crash')
    wrapper.unmount()
  })

  /** 分区按钮只展示对应卡片，事件切换后回到堆栈分区。 */
  it('switches detail sections via tabs and resets on event change', async () => {
    mockedCrashApi.event.mockResolvedValue(eventResponse({
      diagnostics: { memory: { status: 'ok', truncated: false, totalPssBytes: 0 } },
    }))
    const wrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' },
      RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    const tabs = wrapper.findAll('.detail-tabs button')
    expect(tabs.map(tab => tab.text())).toEqual(['崩溃堆栈', '线程快照', '日志', '内存快照', 'FD 信息', '进程信息', 'AI分析'])
    expect(tabs[0].attributes('aria-selected')).toBe('true')
    // jsdom 的计算样式存在缓存，v-show 显隐直接断言内联 display。
    expect((wrapper.find('.detail-tab-panel').element as HTMLElement).style.display).toBe('')
    expect((wrapper.find('[aria-label="内存快照"]').element as HTMLElement).style.display).toBe('none')
    await tabs[3].trigger('click')
    expect(tabs[3].attributes('aria-selected')).toBe('true')
    expect((wrapper.find('.detail-tab-panel').element as HTMLElement).style.display).toBe('none')
    expect((wrapper.find('[aria-label="内存快照"]').element as HTMLElement).style.display).toBe('')
    expect(wrapper.find('[aria-label="内存快照"]').text()).toContain('0 B')
    routeMock.params.eventId = 'event-2'
    routeMock.fullPath = '/apps/app-1/crashes/events/event-2'
    await flushPromises()
    expect(wrapper.findAll('.detail-tabs button')[0].attributes('aria-selected')).toBe('true')
    expect((wrapper.find('.detail-tab-panel').element as HTMLElement).style.display).toBe('')
    wrapper.unmount()
  })

  /** 每个 Crash 分区的标签和面板双向关联，方向键切换真实选中项与焦点。 */
  it('connects crash tabs to panels and supports keyboard navigation', async () => {
    /** 挂入文档后可验证活动元素。 */
    const wrapper = mount(CrashEventDetailView, { attachTo: document.body, global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' },
      RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    /** 事件实际可用的标签，包括 JVM fatal 的AI分析。 */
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
    expect((wrapper.get('#crash-detail-panel-threads').element as HTMLElement).style.display).toBe('')
    expect((wrapper.get('#crash-detail-panel-stack').element as HTMLElement).style.display).toBe('none')
    wrapper.unmount()
  })

  /** 非致命事件不能进入分析面板。 */
  it('隐藏非致命崩溃的分析入口', async () => {
    mockedCrashApi.event.mockResolvedValue(eventResponse({ fatal: false }))
    const wrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: true,
    } } })
    await flushPromises()
    expect(wrapper.find('#crash-detail-tab-analysis').exists()).toBe(false)
    expect(wrapper.find('.analysis-stub').exists()).toBe(false)
    wrapper.unmount()
  })

  /** Native 致命事件提供 Tombstone 与 AI分析分区，诊断分区仍可按按钮查看。 */
  it('shows the tombstone and analysis tabs for fatal native events', async () => {
    mockedCrashApi.event.mockResolvedValue(eventResponse({
      crashKind: 'native', symbolicationStatus: 'pending', groupingKind: 'temporary',
      diagnostics: {
        device: { status: 'ok', truncated: false, abis: ['arm64-v8a'], buildFingerprint: 'TEST/DEVICE/16:user/release-keys' },
        process: { status: 'ok', truncated: false, pid: 4321, name: 'com.example.app' },
      },
      stack: { format: 'native_stack', content: { abi: 'arm64-v8a', systemTid: 7, threadName: 'RenderThread',
        signal: { number: 11, name: 'SIGSEGV', code: 1, faultAddress: '0x0' },
        registers: { status: 'ok', truncated: false, values: { x0: '0x1', lr: '0x2', pc: '0x3' } },
        modules: [{ id: 'm1', name: 'libdemo.so', abi: 'arm64-v8a', elfBuildId: 'aabbccdd' }],
        backtrace: { status: 'ok', truncated: false, frames: [{ index: 0, moduleId: 'm1', relativePc: '0x10', resolution: { status: 'pending', reason: 'missing_so' } }] } } },
    }))
    const wrapper = mount(CrashEventDetailView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' },
      RouterLink: { template: '<a><slot /></a>' },
    } } })
    await flushPromises()
    const tabLabels = wrapper.findAll('.detail-tabs button').map(tab => tab.text())
    expect(tabLabels).toContain('Tombstone')
    expect(tabLabels).toContain('AI分析')
    await wrapper.findAll('.detail-tabs button')[1].trigger('click')
    expect((wrapper.find('[aria-label="线程快照"]').element as HTMLElement).style.display).toBe('')
    expect((wrapper.find('.detail-tab-panel').element as HTMLElement).style.display).toBe('none')

    await wrapper.get('#crash-detail-tab-tombstone').trigger('click')
    const tombstonePanel = wrapper.get('#crash-detail-panel-tombstone')
    expect((tombstonePanel.element as HTMLElement).style.display).toBe('')
    expect(tombstonePanel.text()).toContain('Build fingerprint: TEST/DEVICE/16:user/release-keys')
    expect(tombstonePanel.text()).toContain('pid: 4321, tid: 7, name: RenderThread')
    expect(tombstonePanel.text()).toContain('r0: 0x0000000000000001')
    expect(tombstonePanel.text()).toContain('r30: 0x0000000000000002')
    expect(tombstonePanel.text()).toContain('复制 Tombstone')
    wrapper.unmount()
  })

})
