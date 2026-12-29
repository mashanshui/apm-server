import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import SymbolVersionsView from './SymbolVersionsView.vue'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import { symbolApi } from '../api/symbolApi'

const routeState = reactive({ params: { appId: 'app-1' }, query: {} as Record<string, string> })
const routerPush = vi.fn()
const routerReplace = vi.fn()

vi.mock('vue-router', () => ({
  useRoute: () => routeState,
  useRouter: () => ({ push: routerPush, replace: routerReplace }),
  RouterLink: { template: '<a><slot /></a>' },
}))

vi.mock('../api/symbolApi', () => ({
  symbolApi: {
    listVersions: vi.fn(),
    upload: vi.fn(),
    uploadNative: vi.fn(),
    replace: vi.fn(),
  },
}))

const mockedSymbolApi = vi.mocked(symbolApi)

const versionOne = {
  appVersion: '1.1',
  hasDefaultMapping: true,
  buildMappingCount: 1,
  mappingCount: 2,
  nativeSoCount: 5,
  nativeAbis: ['arm64-v8a'],
  latestUpdatedAt: '2026-11-14T13:57:00Z',
}

const versionTwo = {
  appVersion: '1.0',
  hasDefaultMapping: false,
  buildMappingCount: 0,
  mappingCount: 0,
  nativeSoCount: 3,
  nativeAbis: ['arm64-v8a', 'armeabi-v7a'],
  latestUpdatedAt: '2026-11-10T09:20:00Z',
}

describe('SymbolVersionsView', () => {
  const wrappers: Array<{ unmount: () => void }> = []
  afterEach(() => {
    while (wrappers.length > 0) wrappers.pop()?.unmount()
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
    routeState.query = {}
    vi.resetAllMocks()
    mockedSymbolApi.listVersions.mockResolvedValue({
      appId: 'app-1',
      items: [versionOne],
      legacyUnversionedCount: 2,
      nextCursor: 'cursor-1',
    })
  })

  /** 加载版本汇总、旧记录提示，并支持按版本/类型/ABI 筛选与翻页。 */
  it('renders version summaries, legacy banner, filters and pagination', async () => {
    mockedSymbolApi.listVersions
      .mockResolvedValueOnce({ appId: 'app-1', items: [versionOne], legacyUnversionedCount: 2, nextCursor: 'cursor-1' })
      .mockResolvedValueOnce({ appId: 'app-1', items: [versionTwo], legacyUnversionedCount: 2, nextCursor: null })
      .mockResolvedValueOnce({ appId: 'app-1', items: [versionOne], legacyUnversionedCount: 0, nextCursor: null })

    const wrapper = mount(SymbolVersionsView, {
      global: { stubs: { AppLayout: { template: '<div><slot /></div>' } } },
    })
    wrappers.push(wrapper)
    await flushPromises()

    expect(wrapper.text()).toContain('1.1')
    expect(wrapper.text()).toContain('默认 + 1 份专用')
    expect(wrapper.text()).toContain('5 份')
    expect(wrapper.text()).toContain('arm64-v8a')
    expect(wrapper.text()).toContain('2 份未登记版本的旧 mapping')

    await wrapper.get('.symbol-pagination').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('1.0')
    expect(mockedSymbolApi.listVersions).toHaveBeenNthCalledWith(
      2,
      'app-1',
      expect.objectContaining({ cursor: 'cursor-1' }),
      expect.any(AbortSignal),
    )

    await wrapper.get('#symbol-version-filter-version').setValue('1.1')
    await wrapper.get('select[aria-label="符号类型筛选"]').setValue('NATIVE_SO')
    await wrapper.get('select[aria-label="ABI 筛选"]').setValue('arm64-v8a')
    await wrapper.get('.symbol-filter-form').trigger('submit')
    await flushPromises()
    expect(mockedSymbolApi.listVersions).toHaveBeenLastCalledWith(
      'app-1',
      expect.objectContaining({ appVersion: '1.1', type: 'NATIVE_SO', abi: 'arm64-v8a' }),
      expect.any(AbortSignal),
    )

    await wrapper.get('.symbol-version-link').trigger('click')
    expect(routerPush).toHaveBeenCalledWith({
      name: 'app-symbol-version',
      params: { appId: 'app-1' },
      query: { appVersion: '1.1' },
    })
  })

  /** 兼容 Crash/Native 详情页携带 appVersion 的深链并自动重定向到单版本详情页。 */
  it('redirects deep links with appVersion query to version detail route', async () => {
    routeState.query = { type: 'NATIVE_SO', appVersion: '1.1', targetAbi: 'arm64-v8a', targetElfBuildId: 'aabb' }
    const wrapper = mount(SymbolVersionsView, {
      global: { stubs: { AppLayout: { template: '<div><slot /></div>' } } },
    })
    wrappers.push(wrapper)
    await flushPromises()
    expect(routerReplace).toHaveBeenCalledWith({
      name: 'app-symbol-version',
      params: { appId: 'app-1' },
      query: { appVersion: '1.1', type: 'NATIVE_SO', targetAbi: 'arm64-v8a', targetElfBuildId: 'aabb' },
    })
    expect(mockedSymbolApi.listVersions).not.toHaveBeenCalled()
  })

  /** 只读成员隐藏上传按钮，认证失效立即清空列表。 */
  it('hides upload button for viewer and clears state on auth expiration', async () => {
    const apps = useAppStore()
    apps.apps[0].role = 'VIEWER'
    const wrapper = mount(SymbolVersionsView, {
      global: { stubs: { AppLayout: { template: '<div><slot /></div>' } } },
    })
    wrappers.push(wrapper)
    await flushPromises()
    expect(wrapper.find('.symbol-upload-trigger').exists()).toBe(false)
    expect(wrapper.text()).toContain('只读权限')

    window.dispatchEvent(new Event('apm:auth-expired'))
    await flushPromises()
    expect(wrapper.text()).not.toContain('默认 + 1 份专用')
  })
})
