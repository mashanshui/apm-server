import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import AppLayout from './AppLayout.vue'
import { appApi } from '../api/appApi'
import { useSessionStore } from '../stores/session'
import { reactive } from 'vue'

const routerMock = vi.hoisted(() => ({ push: vi.fn() }))
/** 在模块模拟前创建的初始路由数据。 */
const routeState = vi.hoisted(() => ({ name: 'crash-overview' as string, query: {} as Record<string, string> }))
/** 响应式路由替身，用于验证页面跳转后的自动展开。 */
const routeMock = reactive(routeState)

enableAutoUnmount(afterEach)

vi.mock('vue-router', () => ({
  useRoute: () => routeMock,
  useRouter: () => routerMock,
  RouterLink: { template: '<a><slot /></a>' },
}))

vi.mock('../api/appApi', () => ({
  appApi: {
    list: vi.fn(),
    get: vi.fn(),
    create: vi.fn(),
    update: vi.fn(),
    getIngestCredential: vi.fn(),
  },
}))

const mockedAppApi = vi.mocked(appApi)
const appFixtures = [
  { appId: 'mobile-apm', name: '移动 APM', description: null, packageName: 'com.example.mobile', role: 'OWNER' as const, createdAt: '2026-08-25T00:00:00Z', updatedAt: '2026-08-25T00:00:00Z' },
  { appId: 'other-apm', name: '另一个应用', description: null, packageName: 'com.example.other', role: 'VIEWER' as const, createdAt: '2026-08-25T00:00:00Z', updatedAt: '2026-08-25T00:00:00Z' },
]

describe('AppLayout', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    routeMock.name = 'crash-overview'
    routeMock.query = {}
    useSessionStore().user = {
      id: 'user-1',
      email: 'test@example.com',
      platformAdmin: false, displayName: '测试用户',
    }
  })

  it('按会话显示用户管理并保留成员切换上下文', async () => {
    mockedAppApi.list.mockResolvedValue(appFixtures)
    routeMock.name = 'app-members'
    /** 模拟两个应用的导航。 */
    const wrapper = mount(AppLayout, {
      props: { appId: 'mobile-apm' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
    })
    await flushPromises()
    expect(wrapper.text()).not.toContain('用户管理')
    expect(wrapper.get('.router-link-active').text()).toContain('成员管理')
    await wrapper.get('.app-switcher select').setValue('other-apm')
    expect(routerMock.push).toHaveBeenCalledWith({ name: 'app-members', params: { appId: 'other-apm' } })
    useSessionStore().user!.platformAdmin = true
    routeMock.name = 'platform-users'
    await flushPromises()
    expect(wrapper.get('.router-link-active').text()).toContain('用户管理')
  })

  it('loads the app switcher and navigates to the selected app', async () => {
    mockedAppApi.list.mockResolvedValue([
      {
        appId: 'mobile-apm',
        name: '移动 APM',
        description: null,
        packageName: 'com.example.mobile',
        role: 'OWNER',
        createdAt: '2026-08-25T00:00:00Z',
        updatedAt: '2026-08-25T00:00:00Z',
      },
      {
        appId: 'other-apm',
        name: '另一个应用',
        description: null,
        packageName: 'com.example.other',
        role: 'VIEWER',
        createdAt: '2026-08-25T00:00:00Z',
        updatedAt: '2026-08-25T00:00:00Z',
      },
    ])
    const wrapper = mount(AppLayout, {
      props: { appId: 'mobile-apm' },
      slots: { default: '<p>内容</p>' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
    })
    await flushPromises()

    expect(wrapper.get('.topbar-context').text()).toContain('移动 APM')
    expect(wrapper.get('.app-switcher select option:checked').text()).toBe('移动 APM')
    await wrapper.get('.app-switcher select').setValue('other-apm')
    expect(routerMock.push).toHaveBeenCalledWith({ name: 'crash-overview', params: { appId: 'other-apm' } })
  })

  it('从卡顿指标页切换应用时清空指标筛选', async () => {
    routeMock.name = 'jank-metrics'
    routeMock.query = { from: '2026-08-15T00:00:00Z', to: '2026-08-16T00:00:00Z', metric: 'suspension_rate', interval: 'hour', dimension: 'scene', scene: 'feed' }
    mockedAppApi.list.mockResolvedValue(appFixtures)
    const wrapper = mount(AppLayout, {
      props: { appId: 'mobile-apm' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
    })
    await flushPromises()
    await wrapper.get('.app-switcher select').setValue('other-apm')
    expect(routerMock.push).toHaveBeenCalledWith(expect.objectContaining({
      name: 'jank-suspension', params: { appId: 'other-apm' },
      query: {},
    }))
  })

  /** 版本来源不能跨应用延续。 */
  it.each([['anr-issue-events','anr-list'],['crash-issue-events','crash-overview']])('从 %s 切换应用清除版本快照', async (name,target) => {
    routeMock.name = name
    routeMock.query = {source:'versions',v_base:'B',v_target:'T',v_tracking:'unhandled',v_ip:'2',eventId:'old'}
    mockedAppApi.list.mockResolvedValue(appFixtures)
    // 使用真实切换器。
    const wrapper = mount(AppLayout, {props:{appId:'mobile-apm'},global:{stubs:{RouterLink:true}}})
    await flushPromises()
    await wrapper.get('.app-switcher select').setValue('other-apm')
    expect(routerMock.push).toHaveBeenCalledWith({name:target,params:{appId:'other-apm'}})
    wrapper.unmount()
  })

  /** ANR 详情切换应用后返回目标列表，不携带旧筛选、事件或游标。 */
  it('从 ANR 详情切换应用并清除旧筛选', async () => {
    routeMock.name = 'anr-event-detail'
    routeMock.query = { from: '2026-11-20T00:00:00Z', to: '2026-11-21T00:00:00Z', source: 'message_timeout', cursor: 'old' }
    mockedAppApi.list.mockResolvedValue(appFixtures)
    const wrapper = mount(AppLayout, { props: { appId: 'mobile-apm' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } } })
    await flushPromises()
    await wrapper.get('.app-switcher select').setValue('other-apm')
    const target = routerMock.push.mock.calls[0][0]
    expect(target.name).toBe('anr-list')
    expect(target.params).toEqual({ appId: 'other-apm' })
    expect(target.query).toBeUndefined()
  })

  it('从卡顿事件详情切换应用时回到问题列表并删除详情标识', async () => {
    routeMock.name = 'jank-event-detail'
    routeMock.query = { from: '2026-08-15T00:00:00Z', to: '2026-08-16T00:00:00Z', fingerprint: 'old-fingerprint', cursor: 'old-cursor', scene: 'feed' }
    mockedAppApi.list.mockResolvedValue(appFixtures)
    const wrapper = mount(AppLayout, {
      props: { appId: 'mobile-apm' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
    })
    await flushPromises()
    await wrapper.get('.app-switcher select').setValue('other-apm')
    const target = routerMock.push.mock.calls[0][0]
    expect(target.name).toBe('jank-issues')
    expect(target.params).toEqual({ appId: 'other-apm' })
    expect(target.query.fingerprint).toBeUndefined()
    expect(target.query.cursor).toBeUndefined()
    expect(target.query.scene).toBeUndefined()
  })

  it('在 Issue 深层页面选中卡顿问题子模块', () => {
    routeMock.name = 'jank-issue-events'
    mockedAppApi.list.mockResolvedValue(appFixtures)
    const wrapper = mount(AppLayout, {
      props: { appId: 'mobile-apm' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
    })
    const link = wrapper.findAll('#jank-navigation .nav-link').find((item) => item.text().includes('问题列表'))
    expect(link?.classes()).toContain('router-link-active')
  })

  it('默认收起两个分组，点击可独立展开和再次收起且不跳转页面', async () => {
    mockedAppApi.list.mockResolvedValue(appFixtures)
    /** 带应用上下文的侧栏。 */
    const wrapper = mount(AppLayout, {
      attachTo: document.body,
      props: { appId: 'mobile-apm' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
    })
    /** 卡顿分组按钮。 */
    const jankToggle = wrapper.get('[aria-controls="jank-navigation"]')
    /** 内存分组按钮。 */
    const memoryToggle = wrapper.get('[aria-controls="memory-navigation"]')
    expect(jankToggle.attributes('aria-expanded')).toBe('false')
    expect(memoryToggle.attributes('aria-expanded')).toBe('false')
    expect(wrapper.get('#jank-navigation').isVisible()).toBe(false)
    expect(wrapper.get('#memory-navigation').isVisible()).toBe(false)
    await jankToggle.trigger('click')
    await memoryToggle.trigger('click')
    /** 原生按钮支持回车与空格激活。 */
    const crashToggle = wrapper.get('button[aria-controls="crash-navigation"]')
    await crashToggle.trigger('click')
    expect(crashToggle.attributes('aria-expanded')).toBe('false')
    await flushPromises()
    expect(wrapper.get('#jank-navigation').isVisible()).toBe(true)
    expect(wrapper.get('#memory-navigation').isVisible()).toBe(true)
    expect(wrapper.get('#jank-navigation').text()).toContain('FPS 分析')
    expect(wrapper.get('#jank-navigation').text()).toContain('问题列表')
    expect(wrapper.get('#memory-navigation').text()).toContain('运行峰值')
    expect(wrapper.get('#memory-navigation').text()).toContain('泄漏问题')
    await jankToggle.trigger('click')
    expect(jankToggle.attributes('aria-expanded')).toBe('false')
    expect(wrapper.get('#jank-navigation').isVisible()).toBe(false)
    expect(wrapper.get('#memory-navigation').isVisible()).toBe(true)
    expect(routerMock.push).not.toHaveBeenCalled()
  })

  it.each([
    ['anr-list', 'anr-navigation', '概述'],
    ['anr-issues', 'anr-navigation', '问题列表'],
    ['anr-issue-events', 'anr-navigation', '问题列表'],
    ['anr-event-detail', 'anr-navigation', '问题列表'],
    ['crash-overview', 'crash-navigation', '概述'],
    ['crash-issues', 'crash-navigation', '问题列表'],
    ['crash-issue-events', 'crash-navigation', '问题列表'],
    ['crash-event-detail', 'crash-navigation', '问题列表'],
    ['jank-fps', 'jank-navigation', 'FPS 分析'],
    ['jank-suspension', 'jank-navigation', '挂起率分析'],
    ['jank-overview', 'jank-navigation', '概述'],
    ['jank-issues', 'jank-navigation', '问题列表'],
    ['jank-issue-events', 'jank-navigation', '问题列表'],
    ['jank-event-detail', 'jank-navigation', '问题列表'],
    ['memory-overview', 'memory-navigation', '概述'],
    ['memory-metrics', 'memory-navigation', '运行峰值'],
    ['memory-leaks', 'memory-navigation', '泄漏问题'],
    ['memory-leak-reports', 'memory-navigation', '全部报告'],
  ])('直接进入 %s 时展开所属分组并选中子菜单', (routeName, groupId, label) => {
    routeMock.name = routeName
    mockedAppApi.list.mockResolvedValue(appFixtures)
    /** 当前路由对应的侧栏。 */
    const wrapper = mount(AppLayout, {
      props: { appId: 'mobile-apm' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
    })
    expect(wrapper.get(`[aria-controls="${groupId}"]`).attributes('aria-expanded')).toBe('true')
    expect(wrapper.get(`#${groupId}`).isVisible()).toBe(true)
    expect(wrapper.get(`#${groupId} .router-link-active`).text()).toBe(label)
  })

  /** 旧事件链接首次选中其他上报会切换路由名称，后续仅更新事件参数。 */
  it('ANR 详情切换上报保持手动折叠，重新进入或切换应用时展开', async () => {
    mockedAppApi.list.mockResolvedValue(appFixtures)
    routeMock.name = 'anr-event-detail'
    /** 复用同一应用侧栏模拟详情内的路由替换。 */
    const wrapper = mount(AppLayout, { props: { appId: 'mobile-apm' } })
    /** ANR 导航开关。 */
    const toggle = wrapper.get('[aria-controls="anr-navigation"]')
    await toggle.trigger('click')
    expect(toggle.attributes('aria-expanded')).toBe('false')
    routeMock.name = 'anr-issue-events'
    routeMock.query = { eventId: 'second' }
    await flushPromises()
    expect(toggle.attributes('aria-expanded')).toBe('false')
    expect(wrapper.get('#anr-navigation .router-link-active').text()).toBe('问题列表')
    routeMock.query.eventId = 'third'
    await flushPromises()
    expect(wrapper.get('#anr-navigation').isVisible()).toBe(false)

    routeMock.name = 'crash-overview'
    await flushPromises()
    routeMock.name = 'anr-issue-events'
    await flushPromises()
    expect(toggle.attributes('aria-expanded')).toBe('true')
    await toggle.trigger('click')
    await wrapper.setProps({ appId: 'other-apm' })
    expect(toggle.attributes('aria-expanded')).toBe('true')
  })

  it.each([
    ['memory-overview','memory-overview'],['memory-metrics','memory-metrics'],
    ['memory-leak-issue-detail','memory-leaks'],['memory-leak-report-detail','memory-leak-reports'],
  ])('内存切应用时从 %s 返回对应入口并清除事件与筛选', async (name, target) => {
    routeMock.name = name
    routeMock.query = { eventId:'previous', appVersion:'01', reportPage:'3' }
    mockedAppApi.list.mockResolvedValue(appFixtures)
    const wrapper = mount(AppLayout, { props:{appId:'mobile-apm'},
      global:{stubs:{RouterLink:{template:'<a><slot /></a>'}}} })
    await flushPromises()
    await wrapper.get('.app-switcher select').setValue('other-apm')
    expect(routerMock.push).toHaveBeenCalledWith({name:target,params:{appId:'other-apm'}})
  })

  /** 报告详情根据来源分别高亮报告列表或泄漏问题。 */
  it('根据报告详情来源切换内存导航高亮', async () => {
    routeMock.name = 'memory-leak-report-detail'
    routeMock.query = { fromReportList: '1', signature: 'filter' }
    mockedAppApi.list.mockResolvedValue(appFixtures)
    /** 复用同一侧栏观察来源变化。 */
    const wrapper = mount(AppLayout, { props: { appId: 'mobile-apm' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } } })
    expect(wrapper.get('#memory-navigation .router-link-active').text()).toBe('全部报告')
    routeMock.query = { issueSignature: 'issue-a' }
    await flushPromises()
    expect(wrapper.get('#memory-navigation .router-link-active').text()).toBe('泄漏问题')
  })

  it('路由变化后重新展开所属分组，没有应用时不显示分析分组', async () => {
    mockedAppApi.list.mockResolvedValue(appFixtures)
    /** 响应路由变化的侧栏。 */
    const wrapper = mount(AppLayout, {
      attachTo: document.body,
      props: { appId: 'mobile-apm' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
    })
    routeMock.name = 'jank-metrics'
    await flushPromises()
    expect(wrapper.get('#jank-navigation').isVisible()).toBe(true)
    await wrapper.get('[aria-controls="jank-navigation"]').trigger('click')
    expect(wrapper.get('#jank-navigation').isVisible()).toBe(false)
    routeMock.name = 'jank-event-detail'
    await flushPromises()
    expect(wrapper.get('#jank-navigation').isVisible()).toBe(true)
    routeMock.name = 'memory-leaks'
    await flushPromises()
    expect(wrapper.get('#memory-navigation').isVisible()).toBe(true)
    await wrapper.setProps({ appId: undefined })
    expect(wrapper.find('.nav-group-toggle').exists()).toBe(false)
  })
  /** 应用切换不能将旧 Native 模块、版本或应用构建带入新应用。 */
  it('clears symbol upload identity when switching applications', async () => {
    routeMock.name = 'app-symbols'
    routeMock.query = { type: 'NATIVE_SO', appVersion: '2.0', targetAbi: 'arm64-v8a', targetElfBuildId: 'aabb', buildId: 'old-build' }
    mockedAppApi.list.mockResolvedValue(appFixtures)
    const wrapper = mount(AppLayout, { props: { appId: 'mobile-apm' }, global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } } })
    await flushPromises()
    await wrapper.get('.app-switcher select').setValue('other-apm')
    expect(routerMock.push).toHaveBeenCalledWith({ name: 'app-symbols', params: { appId: 'other-apm' } })
    wrapper.unmount()
  })

  /** 单版本详情和旧无版本页面高亮符号表侧栏，切换应用时统一回到目标应用符号总览。 */
  it('highlights symbols nav and returns to symbol versions overview on app switch', async () => {
    mockedAppApi.list.mockResolvedValue(appFixtures)
    for (const routeName of ['app-symbol-version', 'app-symbols-legacy']) {
      routerMock.push.mockClear()
      routeMock.name = routeName
      routeMock.query = { appVersion: '1.1' }
      const wrapper = mount(AppLayout, { props: { appId: 'mobile-apm' }, global: { stubs: { RouterLink: { template: '<a :class="$attrs.class"><slot /></a>' } } } })
      await flushPromises()
      const activeLinks = wrapper.findAll('.router-link-active').map(item => item.text())
      expect(activeLinks).toContain('符号表管理')
      await wrapper.get('.app-switcher select').setValue('other-apm')
      expect(routerMock.push).toHaveBeenCalledWith({ name: 'app-symbols', params: { appId: 'other-apm' } })
      wrapper.unmount()
    }
  })

  it('提供键盘可见的跳到主内容链接且不渲染写死的静态服务状态绿点', () => {
    mockedAppApi.list.mockResolvedValue(appFixtures)
    /** 渲染完整壳层以核查无障碍跳转与底部元信息。 */
    const wrapper = mount(AppLayout, {
      props: { appId: 'mobile-apm' },
      slots: { default: '<p>主区域内容</p>' },
      global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
    })
    const skipLink = wrapper.get('a.skip-link')
    expect(skipLink.attributes('href')).toBe('#main-content')
    expect(skipLink.text()).toBe('跳到主内容')
    expect(wrapper.get('#main-content').attributes('tabindex')).toBe('-1')
    expect(wrapper.find('.status-dot').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('服务运行正常')
    expect(wrapper.get('.sidebar-footer').text()).toContain('桌面控制台')
  })

})
