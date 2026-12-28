import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import SymbolLegacyView from './SymbolLegacyView.vue'
import { useAppStore } from '../stores/apps'
import { useSessionStore } from '../stores/session'
import { symbolApi } from '../api/symbolApi'

const routeState = reactive({ params: { appId: 'app-1' }, query: {} as Record<string, string> })

vi.mock('vue-router', () => ({
  useRoute: () => routeState,
  useRouter: () => ({ push: vi.fn() }),
  RouterLink: { template: '<a><slot /></a>' },
}))

vi.mock('../api/symbolApi', () => ({
  symbolApi: {
    list: vi.fn(),
    remove: vi.fn(),
  },
}))

const mockedSymbolApi = vi.mocked(symbolApi)

const legacyItem = {
  symbolId: 'legacy-1',
  appId: 'app-1',
  type: 'MAPPING' as const,
  appVersion: null,
  mappingScope: null,
  buildId: 'old-build-1',
  abi: null,
  elfBuildId: null,
  hasFunctionSymbols: null,
  hasDebugInfo: null,
  hasDebugLine: null,
  revision: 2,
  originalFilename: 'mapping.txt',
  sizeBytes: 512,
  sha256: 'c'.repeat(64),
  uploadedBy: 'user-1',
  uploadSource: 'WEB' as const,
  uploadedAt: '2026-09-19T00:00:00Z',
  updatedAt: '2026-09-19T00:00:00Z',
}

describe('SymbolLegacyView', () => {
  const wrappers: Array<{ unmount: () => void }> = []
  afterEach(() => {
    while (wrappers.length > 0) wrappers.pop()?.unmount()
    vi.restoreAllMocks()
  })
  beforeEach(() => {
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
    vi.resetAllMocks()
    mockedSymbolApi.list.mockResolvedValue({ appId: 'app-1', items: [legacyItem], nextCursor: 'legacy-cursor' })
    mockedSymbolApi.remove.mockResolvedValue(undefined)
  })

  /** 通过 unversioned=true 加载旧无版本记录，支持分页与条件删除且无进度按钮。 */
  it('loads unversioned mappings, paginates and deletes conditionally', async () => {
    mockedSymbolApi.list
      .mockResolvedValueOnce({ appId: 'app-1', items: [legacyItem], nextCursor: 'legacy-cursor' })
      .mockResolvedValueOnce({ appId: 'app-1', items: [{ ...legacyItem, symbolId: 'legacy-2', buildId: 'old-build-2' }], nextCursor: null })
      .mockResolvedValueOnce({ appId: 'app-1', items: [], nextCursor: null })

    const wrapper = mount(SymbolLegacyView, {
      global: { stubs: { AppLayout: { template: '<div><slot /></div>' } } },
    })
    wrappers.push(wrapper)
    await flushPromises()

    expect(mockedSymbolApi.list).toHaveBeenCalledWith('app-1', expect.objectContaining({ unversioned: true }), expect.any(AbortSignal))
    expect(wrapper.text()).toContain('old-build-1')
    expect(wrapper.text()).not.toContain('查看进度')

    await wrapper.get('.symbol-pagination').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('old-build-2')

    vi.spyOn(window, 'confirm').mockReturnValue(true)
    await wrapper.get('.symbol-delete').trigger('click')
    await flushPromises()
    expect(mockedSymbolApi.remove).toHaveBeenCalledWith('app-1', 'legacy-1', 2, expect.any(AbortSignal))
    expect(wrapper.text()).toContain('当前没有未登记版本的旧记录')
  })

  /** 兼容 uploadedBy 为空或 uploadSource 为 BUILD_PLUGIN 的记录展示。 */
  it('renders BUILD_PLUGIN and WEB upload sources cleanly in legacy details drawer', async () => {
    const buildLegacyItem = {
      ...legacyItem,
      symbolId: 'legacy-build',
      buildId: 'old-plugin-build',
      uploadedBy: null,
      uploadSource: 'BUILD_PLUGIN' as const,
    }
    mockedSymbolApi.list.mockResolvedValueOnce({
      appId: 'app-1',
      items: [buildLegacyItem, legacyItem],
      nextCursor: null,
    })

    const wrapper = mount(SymbolLegacyView, {
      global: { stubs: { AppLayout: { template: '<div><slot /></div>' } } },
    })
    wrappers.push(wrapper)
    await flushPromises()

    expect(wrapper.text()).toContain('构建自动上传')
    expect(wrapper.find('.symbol-build.truncated-id').text()).toBe('old-plugin-build')
    expect(wrapper.find('tbody .copy-icon-button').exists()).toBe(true)
    const detailButtons = wrapper.findAll('.symbol-inline-actions .link-button').filter(btn => btn.text() === '详情')
    await detailButtons[0].trigger('click')
    await detailButtons[1].trigger('click')
    expect(wrapper.findAll('.symbol-expanded-dl .truncated-id').length).toBeGreaterThanOrEqual(2)
    expect(wrapper.findAll('.symbol-expanded-dl .copy-icon-button').length).toBeGreaterThanOrEqual(2)
    expect(wrapper.text()).toContain('修订号 2 · 构建自动上传')
    expect(wrapper.text()).toContain('修订号 2 · user-1')
    expect(wrapper.text()).not.toContain('null')
  })
})
