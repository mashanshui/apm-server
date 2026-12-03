import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import MemoryLeakIssueDetailView from './MemoryLeakIssueDetailView.vue'

/** 固定深链接包含原列表筛选与单独的报告页码。 */
const route = vi.hoisted(() => ({ params: { appId: 'app-1', signature: 'sig-a' },
  query: { from: '2026-01-01T00:00:00Z', to: '2026-01-02T00:00:00Z', page: '3', pageSize: '50', reportPage: '2', keyword: 'Widget' },
  fullPath: '/apps/app-1/memory-leaks/issues/sig-a?reportPage=2' }))
/** 记录导航与三个独立请求。 */
const router = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }))
const api = vi.hoisted(() => ({ issues: vi.fn(), trend: vi.fn(), reports: vi.fn() }))
vi.mock('vue-router', async (importOriginal) => ({ ...await importOriginal<typeof import('vue-router')>(), useRoute: () => route, useRouter: () => router }))
vi.mock('../api/memoryLeakApi', () => ({ memoryLeakApi: api }))
vi.mock('../stores/apps', () => ({ useAppStore: () => ({ apps: [{ appId: 'app-1', packageName: 'com.example' }] }) }))

/** 创建页面并用简单组件替代图表和应用壳层。 */
function render() {
  return mount(MemoryLeakIssueDetailView, { global: { stubs: {
    AppLayout: { template: '<main><slot /></main>' }, MemoryLeakFilterBar: { template: '<div />' },
    MemoryLeakTrendChart: { template: '<div>趋势图</div>' }, MemoryLeakPathChain: { template: '<div>引用链节点</div>' }, RouterLink: RouterLinkStub,
  } } })
}

describe('MemoryLeakIssueDetailView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    route.query.reportPage = '2'
    api.issues.mockResolvedValue({ items: [{ signature: 'sig-a', leakClass: 'com.example.Widget', leakReason: 'Activity Leak', gcRoot: 'Thread',
      path: [{ reference: 'com.example.Widget', referenceType: 'instance' }], lastOccurredAt: '2026-01-01T12:00:00Z',
      occurrences: 3, occurrenceRatio: 1, affectedDevices: 2, deviceRatio: 1, versions: ['1.0'] }], total: 1 })
    api.trend.mockRejectedValue(new Error('趋势请求失败'))
    api.reports.mockResolvedValue({ total: 60, page: 2, pageSize: 20, items: [{ eventId: 'event-1', occurredAt: '2026-01-01T12:00:00Z',
      appVersion: '1.0', deviceModel: 'Pixel', manufacturer: 'Example', sdkInt: 34, scene: 'Home', dumpReason: 'manual', processName: 'main' }] })
  })

  it('不显示签名筛选后的占比，趋势失败时仍显示报告并恢复 URL 查询', async () => {
    const wrapper = render()
    await flushPromises()
    expect(wrapper.text()).toContain('com.example.Widget')
    expect(wrapper.text()).toContain('3')
    expect(wrapper.text()).not.toContain('100%')
    expect(wrapper.text()).not.toContain('100.0%')
    expect(wrapper.get('[aria-label="问题趋势"]').find('.error-state').exists()).toBe(true)
    expect(wrapper.get('[aria-label="关联报告"]').text()).toContain('Pixel')
    expect(wrapper.text()).toContain('第 2 / 3 页')
    expect(api.issues).toHaveBeenCalledWith('app-1', expect.objectContaining({ signature: 'sig-a', page: 1, pageSize: 1, keyword: 'Widget' }), expect.any(AbortSignal))
    expect(api.reports).toHaveBeenCalledWith('app-1', 'sig-a', expect.objectContaining({ page: 2, pageSize: 20, keyword: 'Widget', from: route.query.from }), expect.any(AbortSignal))
    const back = wrapper.findAllComponents(RouterLinkStub).find((link) => link.text() === '返回问题列表')
    expect(back?.props('to')).toEqual(expect.objectContaining({ name: 'memory-leaks', query: expect.objectContaining({ page: '3', keyword: 'Widget' }) }))
    expect((back?.props('to') as { query: Record<string, string> }).query.reportPage).toBeUndefined()
    await wrapper.get('.report-row').trigger('click')
    expect(router.push).toHaveBeenCalledWith(expect.objectContaining({ name: 'memory-leak-report-detail', params: { appId: 'app-1', eventId: 'event-1' },
      query: expect.objectContaining({ reportPage: '2', issueSignature: 'sig-a', page: '3' }) }))
  })

  it('趋势重试独立恢复，不重置报告列表', async () => {
    api.trend.mockRejectedValueOnce(new Error('失败')).mockResolvedValueOnce({ status: 'ok', points: [{ bucketStart: '2026-01-01T00:00:00Z', occurrenceCount: 1, affectedDeviceCount: 1 }] })
    const wrapper = render()
    await flushPromises()
    await wrapper.get('[aria-label="问题趋势"] .error-state button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('趋势图')
    expect(wrapper.text()).toContain('Pixel')
    expect(api.reports).toHaveBeenCalledTimes(1)
  })

  it('报告页码超过末页时可返回最后一页', async () => {
    route.query.reportPage = '999'
    api.reports.mockResolvedValue({ total: 60, page: 999, pageSize: 20, items: [] })
    const wrapper = render()
    await flushPromises()
    await wrapper.get('[aria-label="关联报告"] .pagination-actions button').trigger('click')
    expect(router.push).toHaveBeenCalledWith(expect.objectContaining({ query: expect.objectContaining({ reportPage: '3' }) }))
  })
})
