import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import QueryTokenPanel from './QueryTokenPanel.vue'
import { analysisApi } from '../api/analysisApi'
import { queryTokenApi } from '../api/queryTokenApi'
import { ApiError } from '../api/http'
import type { QueryTokenCreated, QueryTokenMetadata } from '../types/queryToken'

vi.mock('../api/queryTokenApi', () => ({
  queryTokenApi: { list: vi.fn(), create: vi.fn(), revoke: vi.fn() },
}))

vi.mock('../api/analysisApi', () => ({
  analysisApi: { list: vi.fn(), downloadCrashAnalyzeSkill: vi.fn() },
}))

/** 管理列表只使用无完整秘密的元数据。 */
const metadata: QueryTokenMetadata = {
  id: 'token-a', name: '值班分析', displayPrefix: 'apm_qt_abcdef', scope: 'apm:read',
  createdBy: 'user-a', createdAt: '2026-09-28T00:00:00Z',
  expiresAt: '2026-12-27T00:00:00Z', revokedAt: null, status: 'ACTIVE',
}
/** 完整值只存在模拟创建响应内。 */
const created: QueryTokenCreated = { metadata, token: 'apm_qt_created_secret' }
/** 测试每个应用的空列表初始状态。 */
const emptyPage = { items: [], page: 0, size: 20, totalItems: 0, totalPages: 0 }
/** 强类型化模拟 API 调用。 */
const api = vi.mocked(queryTokenApi)
/** 强类型化模拟分析 Skill 下载 API 调用。 */
const skillApi = vi.mocked(analysisApi)

/** 创建一个可手动完成的响应，验证迟到结果隔离。 */
function deferred<T>() {
  /** Promise 成功回调，由测试控制时机。 */
  let resolve!: (value: T) => void
  /** 待完成的模拟网络请求。 */
  const promise = new Promise<T>((complete) => { resolve = complete })
  return { promise, resolve }
}

describe('QueryTokenPanel', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    api.list.mockResolvedValue(emptyPage)
    localStorage.clear()
    sessionStorage.clear()
  })

  it('shows loading, empty and retryable list failure without management controls for ordinary members', async () => {
    /** 初始请求由测试手动完成。 */
    const pending = deferred<typeof emptyPage>()
    api.list.mockReturnValueOnce(pending.promise)
    const wrapper = mount(QueryTokenPanel, { props: { appId: 'app-a', canManage: true } })
    expect(wrapper.text()).toContain('正在加载 Token')
    pending.resolve(emptyPage)
    await flushPromises()
    expect(wrapper.text()).toContain('暂无 Agent Token')
    expect(wrapper.text()).toContain('已有和新建的有效 Token')
    api.list.mockRejectedValueOnce(new Error('offline'))
    await wrapper.get('.query-token-list-header button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('请求失败')
    await wrapper.setProps({ canManage: false })
    expect(wrapper.find('.query-token-panel').exists()).toBe(false)
    wrapper.unmount()
  })

  it('creates only once, copies once-visible secret, and clears it on close', async () => {
    /** 双击期间保持创建请求在途。 */
    const pending = deferred<QueryTokenCreated>()
    api.create.mockReturnValueOnce(pending.promise)
    const writeText = vi.fn().mockRejectedValue(new Error('clipboard blocked'))
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    const wrapper = mount(QueryTokenPanel, { props: { appId: 'app-a', canManage: true } })
    await flushPromises()
    await wrapper.get('#query-token-name').setValue('值班分析')
    await wrapper.get('select[aria-label="有效期"]').setValue('30')
    await wrapper.get('.query-token-create').trigger('submit')
    await wrapper.get('.query-token-create').trigger('submit')
    expect(api.create).toHaveBeenCalledTimes(1)
    expect(api.create).toHaveBeenCalledWith('app-a', { name: '值班分析', expiresInDays: 30 }, expect.any(AbortSignal))
    pending.resolve(created)
    await flushPromises()
    expect(wrapper.text()).toContain(created.token)
    expect(JSON.stringify(localStorage)).not.toContain(created.token)
    expect(JSON.stringify(sessionStorage)).not.toContain(created.token)
    expect(wrapper.find('.query-token-result .button-primary svg.copy-icon-svg').exists()).toBe(true)
    await wrapper.get('.query-token-result .button-primary').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('复制失败')
    await wrapper.get('.query-token-result .button:not(.button-primary)').trigger('click')
    expect(wrapper.text()).not.toContain(created.token)
    wrapper.unmount()
  })

  it('does not show an old app create response after switching apps or session expiry', async () => {
    /** 应用 A 的请求刻意在切换到 B 后完成。 */
    const oldResponse = deferred<QueryTokenCreated>()
    api.create.mockReturnValueOnce(oldResponse.promise)
    const wrapper = mount(QueryTokenPanel, { props: { appId: 'app-a', canManage: true } })
    await flushPromises()
    await wrapper.get('#query-token-name').setValue('A')
    await wrapper.get('.query-token-create').trigger('submit')
    await wrapper.setProps({ appId: 'app-b' })
    oldResponse.resolve(created)
    await flushPromises()
    expect(wrapper.text()).not.toContain(created.token)
    expect(api.list).toHaveBeenCalledWith('app-b', 0, 20, expect.any(AbortSignal))

    api.create.mockResolvedValueOnce(created)
    await wrapper.get('#query-token-name').setValue('B')
    await wrapper.get('.query-token-create').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain(created.token)
    window.dispatchEvent(new CustomEvent('apm:auth-expired'))
    await wrapper.vm.$nextTick()
    expect(wrapper.text()).not.toContain(created.token)
    wrapper.unmount()
  })

  it('warns that a lost creation response cannot be recovered and confirms revocation', async () => {
    api.list.mockResolvedValue({ items: [metadata], page: 0, size: 20, totalItems: 1, totalPages: 1 })
    api.create.mockRejectedValueOnce(new ApiError({ status: 0, message: 'offline' }))
    api.revoke.mockResolvedValueOnce(undefined)
    const wrapper = mount(QueryTokenPanel, { props: { appId: 'app-a', canManage: true } })
    await flushPromises()
    await wrapper.get('#query-token-name').setValue('值班分析')
    await wrapper.get('.query-token-create').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain('创建结果不确定')
    expect(wrapper.get('.query-token-create button[type="submit"]').classes()).toContain('button-primary')
    const revokeTrigger = wrapper.get('.query-token-list tbody button')
    expect(revokeTrigger.classes()).toContain('query-token-revoke-button')
    await revokeTrigger.trigger('click')
    const confirmRevoke = wrapper.get('.query-token-list tbody button')
    expect(confirmRevoke.classes()).toContain('button-danger')
    await confirmRevoke.trigger('click')
    await flushPromises()
    expect(api.revoke).toHaveBeenCalledWith('app-a', 'token-a', expect.any(AbortSignal))
    expect(wrapper.text()).not.toContain('apm_qt_created_secret')
    wrapper.unmount()
  })

  it('drops a pending creation response after unmount', async () => {
    /** 服务端可能完成创建，但卸载后的页面不能重新持有完整值。 */
    const lateResponse = deferred<QueryTokenCreated>()
    api.create.mockReturnValueOnce(lateResponse.promise)
    const wrapper = mount(QueryTokenPanel, { props: { appId: 'app-a', canManage: true } })
    await flushPromises()
    await wrapper.get('#query-token-name').setValue('late')
    await wrapper.get('.query-token-create').trigger('submit')
    wrapper.unmount()
    lateResponse.resolve(created)
    await flushPromises()
    expect(wrapper.text()).not.toContain(created.token)
  })

  it('downloads crash analyze skill package with current platformUrl and handles error and reset', async () => {
    /** 受控异步下载响应，用于验证防重复点击。 */
    const pending = deferred<{ blob: Blob; fileName: string }>()
    skillApi.downloadCrashAnalyzeSkill.mockReturnValueOnce(pending.promise)
    /** 模拟浏览器对象地址生成与回收。 */
    const createObjectURL = vi.fn().mockReturnValue('blob:skill-package')
    const revokeObjectURL = vi.fn()
    const anchorClick = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    Object.defineProperty(URL, 'createObjectURL', { configurable: true, value: createObjectURL })
    Object.defineProperty(URL, 'revokeObjectURL', { configurable: true, value: revokeObjectURL })

    try {
      const wrapper = mount(QueryTokenPanel, { props: { appId: 'app-a', canManage: true } })
      await flushPromises()

      /** 面板头部右侧的下载按钮。 */
      const downloadButton = wrapper.get('.query-token-header-actions button')
      expect(downloadButton.text()).toBe('下载 Crash 分析 Skill')
      await downloadButton.trigger('click')
      await downloadButton.trigger('click')

      expect(skillApi.downloadCrashAnalyzeSkill).toHaveBeenCalledTimes(1)
      expect(skillApi.downloadCrashAnalyzeSkill).toHaveBeenCalledWith(window.location.origin, expect.any(AbortSignal))
      expect(downloadButton.text()).toBe('正在下载…')

      pending.resolve({ blob: new Blob(['zip'], { type: 'application/zip' }), fileName: 'apm-crash-analyze-0.6.0.zip' })
      await flushPromises()

      expect(createObjectURL).toHaveBeenCalledTimes(1)
      expect(anchorClick).toHaveBeenCalledTimes(1)
      expect(revokeObjectURL).toHaveBeenCalledWith('blob:skill-package')
      expect(wrapper.text()).toContain('已开始下载 apm-crash-analyze-0.6.0.zip')
      expect(wrapper.text()).toContain(window.location.origin)

      // 切换应用时清除下载提示并取消在途请求。
      await wrapper.setProps({ appId: 'app-b' })
      await flushPromises()
      expect(wrapper.text()).not.toContain('已开始下载 apm-crash-analyze-0.6.0.zip')

      // 下载失败时在面板内展示错误信息。
      skillApi.downloadCrashAnalyzeSkill.mockRejectedValueOnce(new ApiError({
        status: 400,
        code: 'INVALID_PLATFORM_URL',
        message: 'platformUrl 主机与当前访问站点不一致',
      }))
      await wrapper.get('.query-token-header-actions button').trigger('click')
      await flushPromises()
      expect(wrapper.text()).toContain('platformUrl 主机与当前访问站点不一致')

      // 会话失效时立即清理下载错误提示。
      window.dispatchEvent(new CustomEvent('apm:auth-expired'))
      await wrapper.vm.$nextTick()
      expect(wrapper.text()).not.toContain('platformUrl 主机与当前访问站点不一致')
      wrapper.unmount()
    } finally {
      anchorClick.mockRestore()
    }
  })
})
