import { reactive, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { jankApi } from '../api/jankApi'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import JankMetricsView from './JankMetricsView.vue'

const routerMock = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }))
const routeMock = vi.hoisted(() => ({
  name: 'jank-fps',
  params: { appId: 'demo' },
  query: {},
  fullPath: '/apps/demo/jank-metrics',
}))
const composableMock = vi.hoisted(() => ({ use: vi.fn() }))
vi.mock('vue-router', () => ({
  useRoute: () => reactive(routeMock),
  useRouter: () => routerMock,
  RouterLink: { template: '<a><slot /></a>' },
}))
vi.mock('../composables/useJankMetrics', () => ({ useJankMetrics: composableMock.use }))

function state() {
  return {
    summary: ref({ appId: 'demo', from: '', to: '', status: 'no_valid_data', dataSource: 'memory', metrics: [] }),
    summaryLoading: ref(false),
    summaryError: ref(null),
    trend: ref(null),
    trendLoading: ref(false),
    trendError: ref('趋势查询失败'),
    dimensions: ref({
      appId: 'demo',
      from: '',
      to: '',
      metric: 'fps',
      dimension: 'scene',
      points: [],
      status: 'no_data',
      dataSource: 'memory',
    }),
    dimensionsLoading: ref(false),
    dimensionsError: ref(null),
    loading: ref(false),
    reset: vi.fn(),
    load: vi.fn(),
    loadSummary: vi.fn(),
    loadTrend: vi.fn(),
    loadDimensions: vi.fn(),
    cancel: vi.fn(),
  }
}

describe('JankMetricsView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    Object.assign(routeMock, { name: 'jank-fps', params: { appId: 'demo' }, query: {}, fullPath: '/apps/demo/jank-metrics' })
    composableMock.use.mockReturnValue(state())
  })

  it('保留成功区域并由路由决定指标', async () => {
    const wrapper = mount(JankMetricsView, {
      global: {
        stubs: {
          AppLayout: { template: '<div><slot /></div>' },
          JankMetricFilterBar: { template: '<div />' },
          JankMetricTrendChart: { template: '<div />' },
          RouterLink: { template: '<a><slot /></a>' },
        },
      },
    })
    expect(wrapper.text()).toContain('趋势查询失败')
    expect(wrapper.text()).toContain('没有有效 FPS 记录')
    expect(wrapper.text()).toContain('分位数从高到低')
    routeMock.name = 'jank-suspension'
    // 独立入口覆盖错误的指标参数。
    const other = mount(JankMetricsView, { global: { stubs: { AppLayout: { template: '<div><slot/></div>' } } } })
    expect(other.text()).toContain('UTC 日')
    wrapper.unmount()
    other.unmount()
    expect(composableMock.use.mock.calls[1][1].value).toMatchObject({
      metric: 'suspension_rate',
      interval: 'day',
      dimension: 'deviceModel',
    })
  })

  it('切应用补齐窗口前清空三块结果并忽略迟到响应', async () => {
    // 使用真实请求状态，仅替换网络边界。
    const actual = await vi.importActual<typeof import('../composables/useJankMetrics')>('../composables/useJankMetrics')
    composableMock.use.mockImplementation(actual.useJankMetrics)
    // 首次加载已有绝对窗口。
    const route = reactive(routeMock)
    const range = { from: '2026-12-01T00:00:00Z', to: '2026-12-02T00:00:00Z' }
    route.query = range
    // 上一应用加载成功后再发起一次延迟刷新。
    const old = {
      ...range, appId: 'demo', status: 'no_data' as const, points: [], metrics: [], dataSource: 'memory' as const,
      metric: 'fps' as const, interval: 'hour' as const, dimension: 'scene' as const,
    }
    // 三个接口共享同一应用和时间窗。
    const fps = vi.spyOn(jankApi, 'fps').mockResolvedValue(old)
    vi.spyOn(jankApi, 'metricTrend').mockResolvedValue(old)
    vi.spyOn(jankApi, 'dimensions').mockResolvedValue(old)
    // 挂载真实页面并等待第一轮完成。
    const wrapper = mount(JankMetricsView, {
      global: { stubs: { AppLayout: { template: '<div><slot/></div>' }, JankMetricFilterBar: true, JankMetricTrendChart: true } },
    })
    await flushPromises()
    // 三个区域先确认均有旧数据。
    const query = composableMock.use.mock.results[0].value as ReturnType<typeof actual.useJankMetrics>
    expect([query.summary.value, query.trend.value, query.dimensions.value]).toEqual([old, old, old])
    // 刻意让旧响应忽略取消信号。
    let finish!: () => void
    fps.mockImplementationOnce(() => new Promise(resolve => {
      finish = () => resolve(old)
    }))
    // 切应用时保留未返回的刷新请求。
    const pending = query.loadSummary()
    Object.assign(route, { params: { appId: 'other' }, query: {}, fullPath: '/apps/other/jank-metrics/fps' })
    await flushPromises()
    expect(routerMock.replace).toHaveBeenCalledOnce()
    expect(fps.mock.calls[1][2]?.aborted).toBe(true)
    finish()
    await pending
    expect([query.summary.value, query.trend.value, query.dimensions.value]).toEqual([null, null, null])
    wrapper.unmount()
    vi.restoreAllMocks()
  })
})
