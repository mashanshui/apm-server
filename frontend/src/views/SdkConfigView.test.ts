import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'
import SdkConfigView from './SdkConfigView.vue'
import { sdkConfigApi } from '../api/sdkConfig'
import { createDefaultSdkConfig, createTestSdkConfig } from '../config/sdkConfigSchema'
import type { AppSdkConfigView } from '../types/sdkConfig'

vi.mock('../api/sdkConfig', () => ({
  sdkConfigApi: {
    get: vi.fn(),
    update: vi.fn(),
    reset: vi.fn(),
  },
}))

/** 构造包含应用 SDK 配置路由的测试路由器。 */
async function mountSdkConfigView() {
  setActivePinia(createPinia())
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/login', name: 'login', component: { template: '<div />' } },
      { path: '/apps', name: 'apps', component: { template: '<div />' } },
      { path: '/apps/new', name: 'app-create', component: { template: '<div />' } },
      { path: '/apps/:appId/settings', name: 'app-settings', component: { template: '<div />' } },
      { path: '/apps/:appId/sdk-config', name: 'app-sdk-config', component: SdkConfigView },
      { path: '/apps/:appId/symbols', name: 'app-symbols', component: { template: '<div />' } },
      { path: '/apps/:appId/crashes', name: 'crash-overview', component: { template: '<div />' } },
      { path: '/apps/:appId/anrs', name: 'anr-list', component: { template: '<div />' } },
      { path: '/apps/:appId/jank-metrics', name: 'jank-metrics', component: { template: '<div />' } },
      { path: '/apps/:appId/janks', name: 'jank-issues', component: { template: '<div />' } },
      { path: '/apps/:appId/memory-metrics', name: 'memory-metrics', component: { template: '<div />' } },
      { path: '/apps/:appId/memory-leaks', name: 'memory-leaks', component: { template: '<div />' } },
      { path: '/apps/:appId/memory-leaks/reports', name: 'memory-leak-reports', component: { template: '<div />' } },
    ],
  })
  await router.push('/apps/app-1/sdk-config')
  await router.isReady()

  const wrapper = mount(SdkConfigView, {
    global: {
      plugins: [router],
      stubs: {
        AppLayout: { template: '<div><slot /></div>' },
      },
    },
  })
  await flushPromises()
  return wrapper
}

describe('SdkConfigView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('renders 6 modules, supports mutually exclusive help popovers, validates and saves', async () => {
    const defaults = createDefaultSdkConfig()
    vi.mocked(sdkConfigApi.get).mockResolvedValue({
      appId: 'app-1',
      version: 0,
      customized: false,
      config: defaults,
      updatedBy: null,
      updatedAt: null,
      canEdit: true,
    })
    vi.mocked(sdkConfigApi.update).mockResolvedValue({
      appId: 'app-1',
      version: 1,
      customized: true,
      config: defaults,
      updatedBy: 'user-1',
      updatedAt: '2026-12-06T08:00:00Z',
      canEdit: true,
    })

    const wrapper = await mountSdkConfigView()
    expect(wrapper.findAll('.config-card')).toHaveLength(6)
    expect(wrapper.findAll('button.help-trigger')).toHaveLength(42)

    // 点击第一个问号展开，点击第二个问号时第一个自动关闭（互斥）
    const triggers = wrapper.findAll('button.help-trigger')
    await triggers[0].trigger('click')
    expect(wrapper.findAll('[role="dialog"]')).toHaveLength(1)
    expect(wrapper.find('[role="dialog"]').text()).toContain('建议取值')

    await triggers[1].trigger('click')
    expect(wrapper.findAll('[role="dialog"]')).toHaveLength(1)

    // 输入越界批次大小，点击保存应阻止提交并提示错误
    const batchInput = wrapper.find('#field-crash\\.batchSize')
    await batchInput.setValue('100')
    await wrapper.find('button.btn-primary').trigger('click')
    expect(sdkConfigApi.update).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('不能大于 50')

    // 修正后正常发布并更新版本号
    await batchInput.setValue('25')
    await wrapper.find('button.btn-primary').trigger('click')
    await flushPromises()
    expect(sdkConfigApi.update).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('v1')
    expect(wrapper.text()).toContain('拉取成功后的下一次冷启动生效')
    expect(wrapper.text()).toContain('正在运行的客户端通常需要两次冷启动')
  })

  it('disables editing controls for read-only members while keeping help popovers clickable', async () => {
    vi.mocked(sdkConfigApi.get).mockResolvedValue({
      appId: 'app-1',
      version: 3,
      customized: true,
      config: createDefaultSdkConfig(),
      updatedBy: 'user-1',
      updatedAt: '2026-12-06T08:00:00Z',
      canEdit: false,
    })

    const wrapper = await mountSdkConfigView()
    expect(wrapper.find('button.btn-primary').exists()).toBe(false)
    expect(wrapper.find('button.btn-secondary').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('测试配置')
    expect(wrapper.text()).toContain('只读模式')
    expect((wrapper.find('#field-crash\\.batchSize').element as HTMLInputElement).disabled).toBe(true)

    // 只读成员仍可点击问号查看说明
    await wrapper.find('button.help-trigger').trigger('click')
    expect(wrapper.find('[role="dialog"]').exists()).toBe(true)
  })

  it('fills every test setting locally and publishes the edited draft only on save', async () => {
    /** 已发布配置包含自定义开关，KOOM 阈值跟随客户端。 */
    const published = createDefaultSdkConfig()
    published.jank.enableJniHook = true
    delete published.memoryLeak.heapThreshold
    delete published.memoryLeak.threadThreshold
    vi.mocked(sdkConfigApi.get).mockResolvedValue({
      appId: 'app-1', version: 3, customized: true, config: published,
      updatedBy: 'user-1', updatedAt: '2026-12-06T08:00:00Z', canEdit: true,
    })
    vi.mocked(sdkConfigApi.update).mockImplementationOnce(async (appId, config) => ({
      appId, version: 4, customized: true, config,
      updatedBy: 'user-1', updatedAt: '2026-12-06T09:00:00Z', canEdit: true,
    }))

    /** 已加载自定义配置的页面。 */
    const wrapper = await mountSdkConfigView()
    /** 填入预设前显示的已发布元信息。 */
    const publishedMetadata = wrapper.get('.meta-bar').text()
    /** 模拟用户输入未保存的非法批次大小。 */
    const batchInput = wrapper.get<HTMLInputElement>('[id="field-crash.batchSize"]')
    await batchInput.setValue('100')
    expect(wrapper.get('[role="alert"]').text()).toContain('不能大于 50')
    /** 在顶部操作区按按钮文字查找填表操作。 */
    const presetButton = wrapper.findAll('button').find((button) => button.text() === '测试配置')!
    await presetButton.trigger('click')
    await flushPromises()

    /** 检查已确认的预设在页面上的所有开关和数值。 */
    const preset = createTestSdkConfig()
    for (const [moduleName, fields] of Object.entries(preset)) {
      for (const [fieldName, value] of Object.entries(fields)) {
        /** 与配置路径对应的真实表单控件。 */
        const input = wrapper.get<HTMLInputElement>(`[id="field-${moduleName}.${fieldName}"]`).element
        if (typeof value === 'boolean') {
          expect(input.checked).toBe(value)
        } else {
          expect(input.value).toBe(String(value))
        }
      }
    }
    expect(wrapper.get('[role="status"]').text()).toBe('已填入测试配置，尚未发布')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    expect(wrapper.get('.meta-bar').text()).toBe(publishedMetadata)
    expect(sdkConfigApi.get).toHaveBeenCalledTimes(1)
    expect(sdkConfigApi.update).not.toHaveBeenCalled()
    expect(sdkConfigApi.reset).not.toHaveBeenCalled()

    await batchInput.setValue('25')
    await wrapper.get('button.btn-primary').trigger('click')
    await flushPromises()
    expect(sdkConfigApi.update).toHaveBeenCalledTimes(1)
    expect(sdkConfigApi.update).toHaveBeenCalledWith('app-1', {
      ...preset,
      crash: { ...preset.crash, batchSize: 25 },
    })
    expect(wrapper.get('.meta-bar').text()).toContain('当前版本：v4')
    expect(wrapper.get('[role="status"]').text()).toContain('拉取成功后的下一次冷启动生效')
    wrapper.unmount()
  })

  it('discards the unpublished test draft when switching applications', async () => {
    /** 两个应用拥有不同的已发布上报间隔。 */
    vi.mocked(sdkConfigApi.get).mockImplementation(async (appId) => {
      /** 当前应用的已发布配置。 */
      const config = createDefaultSdkConfig()
      config.crash.uploadIntervalMillis = appId === 'app-1' ? 12_000 : 18_000
      return {
        appId, version: 1, customized: true, config,
        updatedBy: 'user-1', updatedAt: null, canEdit: true,
      }
    })
    /** 当前应用 A 的页面。 */
    const wrapper = await mountSdkConfigView()
    /** 应用 A 可用的测试配置按钮。 */
    const presetButton = wrapper.findAll('button').find((button) => button.text() === '测试配置')!
    await presetButton.trigger('click')
    expect(wrapper.get<HTMLInputElement>('[id="field-crash.uploadIntervalMillis"]').element.value).toBe('3000')

    await wrapper.vm.$router.push('/apps/app-2/sdk-config')
    await flushPromises()
    expect(wrapper.get<HTMLInputElement>('[id="field-crash.uploadIntervalMillis"]').element.value).toBe('18000')
    expect(wrapper.find('[role="status"]').exists()).toBe(false)

    await wrapper.vm.$router.push('/apps/app-1/sdk-config')
    await flushPromises()
    expect(wrapper.get<HTMLInputElement>('[id="field-crash.uploadIntervalMillis"]').element.value).toBe('12000')
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
    expect(sdkConfigApi.get).toHaveBeenNthCalledWith(3, 'app-1', expect.any(AbortSignal))
    expect(sdkConfigApi.update).not.toHaveBeenCalled()
    expect(sdkConfigApi.reset).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  /** 切换到另一应用后，旧应用的保存和恢复默认响应都不能改变当前权限或表单。 */
  it.each(['update', 'reset'] as const)('ignores an old %s response after switching applications', async (operation) => {
    /** 两个应用返回不同的版本和编辑权限。 */
    const config = createDefaultSdkConfig()
    vi.mocked(sdkConfigApi.get).mockImplementation(async (appId) => ({
      appId, version: appId === 'app-1' ? 1 : 2, customized: true, config,
      updatedBy: null, updatedAt: null, canEdit: appId === 'app-1',
    }))
    /** 暂缓应用 A 的写入响应，直到应用 B 已加载。 */
    let complete!: (value: AppSdkConfigView) => void
    vi.mocked(sdkConfigApi[operation]).mockReturnValueOnce(new Promise((resolve) => { complete = resolve }))
    /** 允许测试通过恢复默认的确认弹窗。 */
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true)
    try {
      /** 当前视图和它复用的应用路由。 */
      const wrapper = await mountSdkConfigView()
      await wrapper.get(operation === 'update' ? '.btn-primary' : '.btn-secondary').trigger('click')
      await wrapper.vm.$router.push('/apps/app-2/sdk-config')
      await flushPromises()
      complete({ appId: 'app-1', version: 8, customized: true, config, updatedBy: null, updatedAt: null, canEdit: true })
      await flushPromises()

      expect(wrapper.text()).toContain('当前版本：v2')
      expect(wrapper.text()).not.toContain('v8')
      expect(wrapper.find('.btn-primary').exists()).toBe(false)
      expect(wrapper.find('.btn-secondary').exists()).toBe(false)
      wrapper.unmount()
    } finally {
      confirm.mockRestore()
    }
  })

  it('displays automatic KOOM thresholds and permits clearing explicit overrides', async () => {
    /** 默认响应模拟服务端省略未设置的堆和线程阈值。 */
    const config = createDefaultSdkConfig()
    delete config.memoryLeak.heapThreshold
    delete config.memoryLeak.threadThreshold
    vi.mocked(sdkConfigApi.get).mockResolvedValue({
      appId: 'app-1', version: 0, customized: false, config,
      updatedBy: null, updatedAt: null, canEdit: true,
    })
    vi.mocked(sdkConfigApi.update).mockResolvedValue({
      appId: 'app-1', version: 1, customized: true, config,
      updatedBy: 'user-1', updatedAt: '2026-12-06T08:00:00Z', canEdit: true,
    })

    /** 已加载默认配置的页面与可选阈值输入框。 */
    const wrapper = await mountSdkConfigView()
    const heap = wrapper.find('#field-memoryLeak\\.heapThreshold')
    const threads = wrapper.find('#field-memoryLeak\\.threadThreshold')
    expect(heap.attributes('placeholder')).toBe('跟随客户端')
    expect(threads.attributes('placeholder')).toBe('跟随客户端')
    expect((wrapper.find('#field-memoryLeak\\.fdThreshold').element as HTMLInputElement).value).toBe('300')

    // 输入后清空堆阈值可回到自动值，线程阈值仍可单独覆盖。
    await heap.setValue('0.85')
    await heap.setValue('')
    await threads.setValue('600')
    await wrapper.find('button.btn-primary').trigger('click')
    await flushPromises()
    expect(sdkConfigApi.update).toHaveBeenCalledWith('app-1', expect.objectContaining({
      memoryLeak: expect.objectContaining({ heapThreshold: null, threadThreshold: 600 }),
    }))
  })

  it('explains that reset takes effect after the client fetches and restarts', async () => {
    /** 当前已发布的测试配置。 */
    const config = createDefaultSdkConfig()
    vi.mocked(sdkConfigApi.get).mockResolvedValue({
      appId: 'app-1', version: 3, customized: true, config,
      updatedBy: 'user-1', updatedAt: '2026-12-06T08:00:00Z', canEdit: true,
    })
    vi.mocked(sdkConfigApi.reset).mockResolvedValue({
      appId: 'app-1', version: 4, customized: false, config,
      updatedBy: 'user-1', updatedAt: '2026-12-06T08:01:00Z', canEdit: true,
    })
    /** 使用确认测试替身，避免浏览器弹窗阻断测试。 */
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true)
    try {
      /** 已加载测试应用配置的页面。 */
      const wrapper = await mountSdkConfigView()
      await wrapper.find('button.btn-secondary').trigger('click')
      await flushPromises()
      expect(confirm).toHaveBeenCalledWith(expect.stringContaining('拉取成功后的下一次冷启动'))
      expect(sdkConfigApi.reset).toHaveBeenCalledWith('app-1')
      expect(wrapper.text()).toContain('拉取成功后的下一次冷启动回落到宿主本地配置')
      expect(wrapper.text()).toContain('正在运行的客户端通常需要两次冷启动')
    } finally {
      confirm.mockRestore()
    }
  })
})
