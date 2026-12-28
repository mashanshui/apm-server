import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import SymbolUploadDialog from '../components/SymbolUploadDialog.vue'
import SymbolVersionDetailView from './SymbolVersionDetailView.vue'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import { symbolApi } from '../api/symbolApi'

const routeState = reactive({ params: { appId: 'app-1' }, query: { appVersion: '1.1' } as Record<string, string> })
const routerPush = vi.fn()

vi.mock('vue-router', () => ({
  useRoute: () => routeState,
  useRouter: () => ({ push: routerPush }),
  RouterLink: { template: '<a><slot /></a>' },
}))

vi.mock('../api/symbolApi', () => ({
  symbolApi: {
    listVersions: vi.fn(),
    versionProgress: vi.fn(),
    list: vi.fn(),
    remove: vi.fn(),
    upload: vi.fn(),
    uploadNative: vi.fn(),
    replace: vi.fn(),
  },
}))

const mockedSymbolApi = vi.mocked(symbolApi)

const soItem = {
  symbolId: 'so-1',
  appId: 'app-1',
  type: 'NATIVE_SO' as const,
  appVersion: '1.1',
  mappingScope: null,
  buildId: null,
  abi: 'arm64-v8a',
  elfBuildId: 'fd30b7a54b4ee946e50c4977ab738e1430c305bd',
  hasFunctionSymbols: true,
  hasDebugInfo: true,
  hasDebugLine: false,
  revision: 1,
  originalFilename: 'libnativelib.so',
  sizeBytes: 1_468_006,
  sha256: 'a'.repeat(64),
  uploadedBy: 'user-1',
  uploadSource: 'WEB' as const,
  uploadedAt: '2026-11-14T13:57:00Z',
  updatedAt: '2026-11-14T13:57:00Z',
}

const mappingItem = {
  symbolId: 'map-1',
  appId: 'app-1',
  type: 'MAPPING' as const,
  appVersion: '1.1',
  mappingScope: 'default' as const,
  buildId: null,
  abi: null,
  elfBuildId: null,
  hasFunctionSymbols: null,
  hasDebugInfo: null,
  hasDebugLine: null,
  revision: 1,
  originalFilename: 'mapping.txt',
  sizeBytes: 1024,
  sha256: 'b'.repeat(64),
  uploadedBy: 'user-1',
  uploadSource: 'WEB' as const,
  uploadedAt: '2026-11-14T13:57:00Z',
  updatedAt: '2026-11-14T13:57:00Z',
}

const activeProgress = {
  appVersion: '1.1',
  jvm: { state: 'idle' as const, succeededCount: 12, failedCount: 0, updatedAt: null, errorCategory: null },
  native: { crashKind: 'native' as const, state: 'running' as const, publishedCount: 8, failedUnitCount: 0, updatedAt: null, errorCategory: null },
}

const idleProgress = {
  appVersion: '1.1',
  jvm: { state: 'idle' as const, succeededCount: 12, failedCount: 0, updatedAt: null, errorCategory: null },
  native: { crashKind: 'native' as const, state: 'idle' as const, publishedCount: 9, failedUnitCount: 0, updatedAt: null, errorCategory: null },
}

describe('SymbolVersionDetailView', () => {
  const wrappers: Array<{ unmount: () => void }> = []
  afterEach(() => {
    while (wrappers.length > 0) wrappers.pop()?.unmount()
    vi.useRealTimers()
    vi.restoreAllMocks()
  })
  beforeEach(() => {
    Object.defineProperty(HTMLDialogElement.prototype, 'showModal', {
      configurable: true,
      value: function (this: HTMLDialogElement) { this.setAttribute('open', '') },
    })
    Object.defineProperty(HTMLDialogElement.prototype, 'close', {
      configurable: true,
      value: function (this: HTMLDialogElement) { this.removeAttribute('open') },
    })
    setActivePinia(createPinia())
    const apps = useAppStore()
    apps.apps = [{
      appId: 'app-1',
      name: '演示应用',
      description: null,
      packageName: 'com.example.demo',
      role: 'OWNER',
      createdAt: '2026-09-19T00:00:00Z',
      updatedAt: '2026-09-19T00:00:00Z',
    }]
    const session = useSessionStore()
    session.user = { id: 'u-1', email: 'a@example.com', platformAdmin: false, displayName: '管理员' }
    routeState.params.appId = 'app-1'
    routeState.query = { appVersion: '1.1' }
    vi.resetAllMocks()
    mockedSymbolApi.listVersions.mockResolvedValue({
      appId: 'app-1',
      items: [{
        appVersion: '1.1',
        hasDefaultMapping: true,
        buildMappingCount: 0,
        mappingCount: 1,
        nativeSoCount: 1,
        nativeAbis: ['arm64-v8a'],
        latestUpdatedAt: '2026-11-14T13:57:00Z',
      }],
      legacyUnversionedCount: 0,
      nextCursor: null,
    })
    mockedSymbolApi.versionProgress.mockResolvedValue(activeProgress)
    mockedSymbolApi.list.mockImplementation(async (_appId, opts) => ({
      appId: 'app-1',
      items: opts?.type === 'NATIVE_SO' ? [soItem] : [mappingItem],
      nextCursor: null,
    }))
    mockedSymbolApi.remove.mockResolvedValue(undefined)
  })

  /** 挂载详情页并登记卸载，避免轮询和全局监听跨用例残留。 */
  function mountDetail() {
    /** 仅替换应用外壳，保留真实进度和上传组件。 */
    const wrapper = mount(SymbolVersionDetailView, {
      global: { stubs: { RouterLink: true, AppLayout: { template: '<div><slot /></div>' } } },
    })
    wrappers.push(wrapper)
    return wrapper
  }

  /** 请求未完成或失败时不得把未知覆盖当作没有文件，重试只更新摘要。 */
  it('区分加载中、摘要失败和重试成功', async () => {
    mockedSymbolApi.listVersions.mockRejectedValueOnce(new Error('503'))
    /** 保留列表正常加载的场景。 */
    const wrapper = mountDetail()
    expect(wrapper.text()).toContain('正在加载覆盖摘要')
    await flushPromises()
    expect(wrapper.text()).toContain('mapping.txt')
    expect(wrapper.text()).toContain('覆盖情况未知')
    expect(wrapper.text()).not.toContain('尚未上传')
    await wrapper.get('.symbol-progress-panel .error-state button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('默认：已上传')
    expect(wrapper.text()).toContain('SO：1 份')
    expect(wrapper.text()).not.toContain('覆盖情况未知')
    expect(mockedSymbolApi.list).toHaveBeenCalledTimes(1)
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(1)
  })

  /** 成功返回空页时保留真实空态，边界版本按原值查询。 */
  it('接受 128 字符版本及内部空格、加号和斜杠', async () => {
    /** 精确达到服务端上限的合法版本。 */
    const version = 'a +/'.padEnd(128, 'b')
    routeState.query = { appVersion: version }
    mockedSymbolApi.listVersions.mockResolvedValueOnce({ appId: 'app-1', items: [], nextCursor: null, legacyUnversionedCount: 0 })
    /** 空版本详情。 */
    const wrapper = mountDetail()
    await flushPromises()
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledWith('app-1', version, expect.any(AbortSignal))
    expect(wrapper.text()).toContain('尚未上传本版本 mapping')
    expect(wrapper.text()).toContain('尚未上传本版本 SO')
  })

  /** 路由输入不合法时也不能通过深链打开上传框。 */
  it.each(['a'.repeat(129), 'a\nb', 'a\u0085b', ' a', 'a\u3000'])('拒绝非法版本 %j', async version => {
    routeState.query = { appVersion: version, type: 'MAPPING' }
    /** 无效路由页面。 */
    const wrapper = mountDetail()
    await flushPromises()
    expect(wrapper.find('.symbol-invalid-version').exists()).toBe(true)
    expect(wrapper.find('dialog').exists()).toBe(false)
    expect(mockedSymbolApi.listVersions).not.toHaveBeenCalled()
    expect(mockedSymbolApi.list).not.toHaveBeenCalled()
    expect(mockedSymbolApi.versionProgress).not.toHaveBeenCalled()
  })

  /** 上传成功后立即查进度，持续活跃也必须在五分钟内停止。 */
  it('上传触发轮询并在五分钟后停止', async () => {
    vi.useFakeTimers()
    /** 模拟上传组件完成登记。 */
    const wrapper = mountDetail()
    await flushPromises()
    wrapper.getComponent(SymbolUploadDialog).vm.$emit('uploaded', { type: 'MAPPING', appVersion: '1.1', message: '已登记' })
    await flushPromises()
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(299_999)
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(61)
    expect(wrapper.find('.symbol-polling-tag').exists()).toBe(true)
    await vi.advanceTimersByTimeAsync(1)
    expect(wrapper.find('.symbol-timeout-tag').exists()).toBe(true)
    await vi.advanceTimersByTimeAsync(30_000)
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(61)
  })

  /** 版本切换后中止在途请求，新版本的首次加载不继承旧轮询。 */
  it('切换版本时中止旧进度请求', async () => {
    vi.useFakeTimers()
    /** 已进入活跃轮询的详情页。 */
    const wrapper = mountDetail()
    await flushPromises()
    await wrapper.get('.symbol-progress-controls button').trigger('click')
    await flushPromises()
    mockedSymbolApi.versionProgress.mockReturnValueOnce(new Promise(() => {}))
    await vi.advanceTimersByTimeAsync(5_000)
    /** 等待响应的旧版本请求。 */
    const signal = mockedSymbolApi.versionProgress.mock.calls[2][2]
    expect(signal?.aborted).toBe(false)
    routeState.query = { appVersion: '2.0' }
    await flushPromises()
    expect(signal?.aborted).toBe(true)
    expect(mockedSymbolApi.versionProgress).toHaveBeenLastCalledWith('app-1', '2.0', expect.any(AbortSignal))
    await vi.advanceTimersByTimeAsync(310_000)
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(4)
    expect(wrapper.find('.symbol-timeout-tag').exists()).toBe(false)
  })

  /** 首次进入加载一次双进度但不自动轮询；点击刷新后在活跃状态启动 5 秒轮询并在空闲时停止。 */
  it('loads dual progress once on mount and polls boundedly only after explicit refresh', async () => {
    vi.useFakeTimers()
    mockedSymbolApi.versionProgress
      .mockResolvedValueOnce(activeProgress)
      .mockResolvedValueOnce(activeProgress)
      .mockResolvedValueOnce(idleProgress)

    /** 当前用例的详情页。 */
    const wrapper = mountDetail()
    await flushPromises()

    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('本轮成功确认 12')
    expect(wrapper.text()).toContain('状态更新 8 次')

    await vi.advanceTimersByTimeAsync(15_000)
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(1)

    await wrapper.get('.symbol-progress-controls .button').trigger('click')
    await flushPromises()
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('每 5 秒追踪中')

    await vi.advanceTimersByTimeAsync(5_000)
    await flushPromises()
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(3)
    expect(wrapper.text()).toContain('状态更新 9 次')
    expect(wrapper.text()).not.toContain('每 5 秒追踪中')

    await vi.advanceTimersByTimeAsync(15_000)
    expect(mockedSymbolApi.versionProgress).toHaveBeenCalledTimes(3)
  })

  /** SO 标签页支持紧凑能力徽章、单行省略与复制完整 ELF Build ID、展开详情与条件删除。 */
  it('switches to SO tab, copies full ELF Build ID, expands details and deletes conditionally', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })

    /** 当前用例的详情页。 */
    const wrapper = mountDetail()
    await flushPromises()

    await wrapper.get('#version-tab-NATIVE_SO').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('libnativelib.so')
    expect(wrapper.get('.symbol-elf-short.truncated-id').text()).toBe(soItem.elfBuildId)
    expect(wrapper.get('.symbol-elf-short.truncated-id').attributes('title')).toBeUndefined()
    expect(wrapper.findAll('.cap-chip.present').map(item => item.text())).toEqual(['函数', '调试'])

    const copyButton = wrapper.get('.symbol-copy-btn button.copy-icon-button')
    await copyButton.trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith(soItem.elfBuildId)
    expect(copyButton.classes()).toContain('is-copied')

    await wrapper.get('.symbol-inline-actions .link-button').trigger('click')
    expect(wrapper.text()).toContain(soItem.sha256)
    expect(wrapper.text()).toContain(soItem.elfBuildId)
    expect(wrapper.findAll('.symbol-expanded-dl .truncated-id')).toHaveLength(2)
    expect(wrapper.findAll('.symbol-expanded-dl .copy-icon-button')).toHaveLength(2)

    vi.spyOn(window, 'confirm').mockReturnValue(true)
    await wrapper.get('.symbol-delete').trigger('click')
    await flushPromises()
    expect(mockedSymbolApi.remove).toHaveBeenCalledWith('app-1', 'so-1', 1, expect.any(AbortSignal))
  })

  /** 剪贴板不可用时自动展开详情抽屉并提供可手动复制的完整 ELF Build ID。 */
  it('expands details drawer as manual copy fallback when clipboard fails', async () => {
    const writeText = vi.fn().mockRejectedValue(new Error('denied'))
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })

    const wrapper = mountDetail()
    await flushPromises()
    await wrapper.get('#version-tab-NATIVE_SO').trigger('click')
    await flushPromises()

    await wrapper.get('.symbol-copy-btn button.copy-icon-button').trigger('click')
    await flushPromises()
    expect(wrapper.find('.symbol-detail-drawer-row').exists()).toBe(true)
    expect(wrapper.get('.symbol-fallback-code').text()).toBe(soItem.elfBuildId)
    expect(wrapper.text()).toContain('剪贴板不可用，请手动复制上方完整标识')
  })

  /** 缺少有效 appVersion 参数时提示并返回总览，不发无效请求。 */
  it('shows invalid version notice when appVersion query is missing', async () => {
    routeState.query = {}
    /** 当前用例的详情页。 */
    const wrapper = mountDetail()
    await flushPromises()
    expect(wrapper.text()).toContain('缺少有效的应用版本参数')
    expect(mockedSymbolApi.versionProgress).not.toHaveBeenCalled()
    expect(mockedSymbolApi.list).not.toHaveBeenCalled()
  })

  /** 来自崩溃详情的深链自动切换类型并打开预填上传弹窗；会话失效清空页面。 */
  it('opens prefilled upload dialog from crash deep link and clears on auth expiration', async () => {
    routeState.query = { appVersion: '1.1', type: 'NATIVE_SO', targetAbi: 'arm64-v8a', targetElfBuildId: 'aabb' }
    /** 当前用例的详情页。 */
    const wrapper = mountDetail()
    await flushPromises()
    expect(wrapper.find('dialog[open]').exists()).toBe(true)
    expect(wrapper.text()).toContain('aabb')

    window.dispatchEvent(new Event('apm:auth-expired'))
    await flushPromises()
    expect(wrapper.text()).not.toContain('libnativelib.so')
  })

  /** BUILD_PLUGIN 记录在 mapping 与 SO 列表及详情抽屉均清晰展示“构建自动上传”而非空值，WEB 记录保留上传用户标识。 */
  it('renders BUILD_PLUGIN upload source clearly for mapping and native symbols without null placeholder', async () => {
    const pluginMapping = {
      ...mappingItem,
      symbolId: 'map-plugin',
      mappingScope: 'build' as const,
      buildId: '1.1-10-20261226-abcd1234',
      uploadedBy: null,
      uploadSource: 'BUILD_PLUGIN' as const,
    }
    const pluginSo = {
      ...soItem,
      symbolId: 'so-plugin',
      uploadedBy: null,
      uploadSource: 'BUILD_PLUGIN' as const,
    }
    mockedSymbolApi.list.mockImplementation(async (_appId, opts) => ({
      appId: 'app-1',
      items: opts?.type === 'NATIVE_SO' ? [pluginSo, soItem] : [pluginMapping, mappingItem],
      nextCursor: null,
    }))

    const wrapper = mountDetail()
    await flushPromises()

    expect(wrapper.text()).toContain('构建自动上传')
    expect(wrapper.text()).not.toContain('null')

    // 展开构建自动上传与网页上传两条 mapping 的详情抽屉，核对展示文本。
    const mapToggleButtons = wrapper.findAll('.symbol-inline-actions .link-button').filter(btn => btn.text() === '详情')
    await mapToggleButtons[0].trigger('click')
    await mapToggleButtons[1].trigger('click')
    expect(wrapper.text()).toContain('修订号 1 · 构建自动上传')
    expect(wrapper.text()).toContain('修订号 1 · user-1')

    // 切换到 SO 标签页，核对 BUILD_PLUGIN 与 WEB 记录均正常渲染。
    await wrapper.get('#version-tab-NATIVE_SO').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('构建自动上传')
    const soToggleButtons = wrapper.findAll('.symbol-inline-actions .link-button').filter(btn => btn.text() === '详情')
    await soToggleButtons[0].trigger('click')
    expect(wrapper.text()).toContain('修订号 1 · 构建自动上传')
    expect(wrapper.text()).not.toContain('修订号 1 · null')
  })
})
