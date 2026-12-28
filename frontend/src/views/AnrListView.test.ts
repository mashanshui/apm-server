import { createPinia, setActivePinia } from 'pinia'
import { reactive } from 'vue'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { anrApi } from '../api/anrApi'
import AnrListView from './AnrListView.vue'

/** 已固定时间范围。 */
const range = { from: '2026-11-20T00:00:00.123Z', to: '2026-11-21T00:00:00.456Z' }
/** 响应式模拟导航。 */
const route = reactive({ name: 'anr-list', params: { appId: 'app-1' }, query: { ...range } as Record<string, string>, fullPath: '/' })
/** 捕获已提交状态。 */
const router = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }))
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => router }))
vi.mock('../api/anrApi', () => ({ anrApi: { overview: vi.fn(), issues: vi.fn(), trend: vi.fn() } }))
enableAutoUnmount(afterEach)

/** 生成带全局分母的合成问题。 */
function page(size: number) {
  return { issueCount: size, eventCount: 10, deviceCount: 3, issues: Array.from({ length: size }, (_, i) => ({
    group: { fingerprint: String(i).padStart(64, '0'), fingerprintVersion: 'anr-v1', summary: 'demo.run' + i, status: 'formal' as const },
    lastSeenAt: range.from, eventCount: 6, affectedDeviceCount: 2,
  })) }
}

/** 只替换外层导航和图表。 */
function render() {
  return mount(AnrListView, { global: { stubs: { AppLayout: { template: '<div><slot /></div>' },
    RouterLink: { template: '<a><slot /></a>' }, AnrTrendChart: true } } })
}

describe('ANR 工作区', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    Object.assign(route, { name: 'anr-list', query: { ...range }, fullPath: '/' })
    vi.mocked(anrApi.overview).mockResolvedValue({ appId: 'app-1', ...range, eventCount: 0, issueCount: 0, deviceCount: 0 })
    vi.mocked(anrApi.trend).mockResolvedValue({ granularity: 'hour', points: [] })
    vi.mocked(anrApi.issues).mockResolvedValue(page(25))
  })

  it('固定绝对窗口，草稿隔离，排行榜从 20 缩减到 3', async () => {
    /** 工作区。 */
    const wrapper = render()
    await flushPromises()
    expect(wrapper.findAll('tbody tr')).toHaveLength(20)
    expect(wrapper.get('tbody .fingerprint').attributes('title')).toBeUndefined()
    expect(wrapper.find('tbody .copy-icon-button').exists()).toBe(true)
    expect(anrApi.issues).toHaveBeenCalledWith('app-1', expect.anything(), { sortBy: 'eventCount', order: 'desc', page: 1 }, expect.anything())
    await wrapper.get('#anr-model').setValue('A+B')
    expect(anrApi.issues).toHaveBeenCalledTimes(1)
    await wrapper.get('form').trigger('submit')
    expect(router.push).toHaveBeenCalledWith(expect.objectContaining({ query: { ...range, deviceModel: 'A+B' } }))
    vi.mocked(anrApi.issues).mockResolvedValue(page(3))
    route.query.deviceModel = 'A+B'
    route.fullPath = '/new'
    await flushPromises()
    expect(wrapper.findAll('tbody tr')).toHaveLength(3)
    await wrapper.get('#anr-from').setValue('2025-01-01T00:00')
    await wrapper.get('form').trigger('submit')
    expect(wrapper.get('[role="alert"]').text()).toContain('30 天')
  })

  it('榜单独立重试并显示空窗口', async () => {
    vi.mocked(anrApi.issues).mockRejectedValueOnce(new Error()).mockResolvedValue(page(0))
    /** 故障区域。 */
    const wrapper = render()
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '重试')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('没有 ANR 事件')
    expect(wrapper.text()).toContain('暂无趋势数据')
    expect(anrApi.overview).toHaveBeenCalledTimes(1)
    expect(anrApi.trend).toHaveBeenCalledTimes(1)
  })

  it('使用全局分母，排序回首页，校验跳页和越界恢复', async () => {
    route.name = 'anr-issues'
    route.query.page = '3'
    vi.mocked(anrApi.issues).mockResolvedValue({ ...page(20), issueCount: 126 })
    /** 分页表格。 */
    const wrapper = render()
    await flushPromises()
    expect(wrapper.text()).toContain('6（60%）')
    expect(wrapper.text()).toContain('2（66.67%）')
    await wrapper.findAll('th button')[2].trigger('click')
    expect(router.push).toHaveBeenCalledWith(expect.objectContaining({ query: { ...range, page: 1, sortBy: 'affectedDeviceCount', order: 'desc' } }))
    await wrapper.get('.pagination-bar input').setValue('7.1')
    await wrapper.get('.pagination-bar').trigger('submit')
    expect(wrapper.text()).toContain('有效页码')
    await wrapper.get('.pagination-bar input').setValue('7')
    await wrapper.get('.pagination-bar').trigger('submit')
    expect(router.push).toHaveBeenLastCalledWith(expect.objectContaining({ query: expect.objectContaining({ page: 7 }) }))
    vi.mocked(anrApi.issues).mockResolvedValue(page(3))
    route.fullPath = '/changed'
    await flushPromises()
    expect(wrapper.text()).toContain('返回第 1 页')
  })

  it('切换时取消旧请求，登录失效后清空全部区域', async () => {
    /** 可控迟到请求。 */
    let finish!: (value: ReturnType<typeof page>) => void
    vi.mocked(anrApi.issues).mockImplementationOnce(() => new Promise(resolve => { finish = resolve })).mockResolvedValue(page(3))
    /** 待切换工作区。 */
    const wrapper = render()
    route.fullPath = '/next'
    await flushPromises()
    expect(vi.mocked(anrApi.issues).mock.calls[0][3]?.aborted).toBe(true)
    finish(page(25))
    await flushPromises()
    expect(wrapper.findAll('tbody tr')).toHaveLength(3)
    window.dispatchEvent(new Event('apm:auth-expired'))
    await flushPromises()
    expect(wrapper.text()).not.toContain('demo.run')
  })
})
