import { reactive } from 'vue'
import { enableAutoUnmount, flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/http'
import MemoryLeakReportListView from './MemoryLeakReportListView.vue'

/** 含固定时间、分页和公共筛选的深链接。 */
const routeState = vi.hoisted(() => ({ params: { appId: 'app-1' }, query: {} as Record<string, string>, fullPath: '' }))
/** 路由变化需触发页面取消旧请求。 */
const route = reactive(routeState)
/** 收集页面导航操作。 */
const router = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }))
/** 可分别控制成功、失败和延迟响应。 */
const api = vi.hoisted(() => ({ allReports: vi.fn() }))
vi.mock('vue-router', async (importOriginal) => ({ ...await importOriginal<typeof import('vue-router')>(), useRoute: () => route, useRouter: () => router }))
vi.mock('../api/memoryLeakApi', () => ({ memoryLeakApi: api }))
enableAutoUnmount(afterEach)

/** 构造只含公开标量字段的报告。 */
function report(eventId: string, deviceModel: string | null) {
  return { eventId, occurredAt: '2026-01-01T12:00:00Z', appVersion: '1.0', versionCode: 1,
    deviceModel, manufacturer: null, sdkInt: 0, scene: 'com.example.Home', dumpReason: 'manual',
    processName: 'main', anonymousDeviceId: 'device-1' }
}

/** 构造可控的报告分页结果。 */
function page(items = [report('with-path', 'Pixel'), report('without-path', null)]) {
  return { appId: 'app-1', from: '2026-01-01T00:00:00Z', to: '2026-01-02T00:00:00Z',
    total: 60, page: 3, pageSize: 20, items, status: 'ok', dataSource: 'memory' }
}

/** 保留真实筛选栏与状态组件，仅隔离应用壳层和路由链接。 */
function render() {
  return mount(MemoryLeakReportListView, { global: { stubs: {
    AppLayout: { template: '<main><slot /></main>' }, RouterLink: RouterLinkStub,
  } } })
}

describe('MemoryLeakReportListView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    route.params.appId = 'app-1'
    route.query = { from: '2026-01-01T00:00:00Z', to: '2026-01-02T00:00:00Z', page: '3', pageSize: '20', dumpReason: 'manual' }
    route.fullPath = '/apps/app-1/memory-leaks/reports?page=3'
    api.allReports.mockResolvedValue(page())
  })

  /** 列表渲染报告标量并保留从列表进入详情的上下文。 */
  it('展示报告、缺失值和恢复分页所需的详情链接', async () => {
    /** 当前应用的报告列表。 */
    const wrapper = render()
    await flushPromises()
    expect(api.allReports).toHaveBeenCalledWith('app-1', expect.objectContaining({ page: 3, pageSize: 20, dumpReason: 'manual' }), expect.any(AbortSignal))
    expect(wrapper.findAll('tbody tr')).toHaveLength(2)
    expect(wrapper.find('td details').exists()).toBe(false)
    expect(wrapper.get('td span[title="com.example.Home"]').text()).toBe('Home')
    expect(wrapper.findAll('tbody tr')[0].text()).toContain('Pixel')
    expect(wrapper.findAll('tbody tr')[1].text()).toContain('—')
    expect(wrapper.findAll('tbody tr')[0].text()).toContain('0')
    expect(wrapper.findAll('th').map((header) => header.text())).toEqual(['发生时间', '版本', '设备信息', '页面 / 进程名', '触发原因', '操作'])
    expect(wrapper.get('label[for="memory-leak-device-id"]').text()).toBe('设备 ID')
    expect(wrapper.text()).toContain('第 3 / 3 页，共 60 份报告')
    await wrapper.findAll('tbody tr')[1].trigger('click')
    expect(router.push).toHaveBeenCalledWith(expect.objectContaining({ name: 'memory-leak-report-detail',
      params: { appId: 'app-1', eventId: 'without-path' }, query: expect.objectContaining({ page: '3', dumpReason: 'manual', fromReportList: '1' }) }))
  })

  it('复制完整设备摘要时不触发整行导航', async () => {
    /** 模拟剪贴板，避免实际写入用户环境。 */
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    try {
      /** 长摘要应缩略显示，但复制保留原值。 */
      const device = 'abc12345'.repeat(8)
      api.allReports.mockResolvedValueOnce(page([{ ...report('test', 'Pixel'), anonymousDeviceId: device }]))
      const view = render()
      await flushPromises()
      const copy = view.get('[aria-label="复制设备 ID"]')
      expect(copy.text()).not.toContain(device)
      await copy.trigger('click')
      expect(writeText).toHaveBeenCalledWith(device)
      expect(router.push).not.toHaveBeenCalled()
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('仅修改版本时不截断原窗口的秒和毫秒', async () => {
    /** 跨分钟边界的真实精度。 */
    const windowRange = { from: '2026-01-01T00:00:59.500Z', to: '2026-01-02T00:00:01.100Z' }
    Object.assign(route.query, windowRange)
    /** 复用列表实际表单和提交逻辑。 */
    const view = render()
    await flushPromises()
    await view.get('#memory-leak-version').setValue('1.2-demo')
    await view.get('form').trigger('submit')
    expect(router.push).toHaveBeenCalledWith(expect.objectContaining({
      query: expect.objectContaining({ ...windowRange, appVersion: '1.2-demo' }),
    }))
  })

  /** 修改筛选后更新 URL 并重置页码。 */
  it('提交触发原因和时间后回到第一页', async () => {
    route.query.signature = 'signature-a'
    /** 含真实筛选表单的报告列表。 */
    const wrapper = render()
    await flushPromises()
    await wrapper.get('#memory-leak-reason').setValue('thread_oom')
    await wrapper.get('#memory-leak-from').setValue('2026-01-01T10:00')
    await wrapper.get('form').trigger('submit')
    expect(router.push).toHaveBeenCalledWith(expect.objectContaining({ name: 'memory-leak-reports',
      query: expect.objectContaining({ page: '1', signature: 'signature-a', dumpReason: 'thread_oom',
        from: new Date('2026-01-01T10:00').toISOString() }) }))
  })

  /** 列表失败可重试，空结果不伪造报告。 */
  it('请求失败后重试并展示空状态', async () => {
    api.allReports.mockRejectedValueOnce(new ApiError({ status: 503, code: 'EVENT_STORE_UNAVAILABLE', message: '存储不可用' }))
      .mockResolvedValueOnce({ ...page([]), total: 0, status: 'no_data' })
    /** 请求先失败再返回空结果的页面。 */
    const wrapper = render()
    await flushPromises()
    expect(wrapper.get('.error-state').text()).toContain('存储不可用')
    await wrapper.get('.error-state button').trigger('click')
    await flushPromises()
    expect(wrapper.get('.empty-state').text()).toContain('没有报告')
    expect(wrapper.find('tbody tr').exists()).toBe(false)
    expect(api.allReports).toHaveBeenCalledTimes(2)
  })

  /** 切换应用后旧响应不能覆盖新应用的数据。 */
  it('切换应用时丢弃迟到的旧报告响应', async () => {
    /** 手动完成旧应用请求。 */
    let finishOld: (value: unknown) => void = () => {}
    api.allReports.mockImplementationOnce(() => new Promise((resolve) => { finishOld = resolve }))
      .mockResolvedValueOnce({ ...page([report('new-event', 'NewDevice')]), appId: 'app-2' })
    /** 首个请求保持加载，随后切换到另一个应用。 */
    const wrapper = render()
    expect(wrapper.get('.loading-state').text()).toContain('正在加载')
    route.params.appId = 'app-2'
    route.fullPath = '/apps/app-2/memory-leaks/reports?page=3'
    await flushPromises()
    finishOld(page([report('old-event', 'OldDevice')]))
    await flushPromises()
    expect(wrapper.text()).toContain('NewDevice')
    expect(wrapper.text()).not.toContain('OldDevice')
  })
})
