import { mount, flushPromises, RouterLinkStub, enableAutoUnmount } from '@vue/test-utils'
import { reactive } from 'vue'
import { describe, expect, it, beforeEach, afterEach, vi } from 'vitest'
import MemoryOverviewView from './MemoryOverviewView.vue'

/** 非整点窗口和含前导零的数字版本。 */
const common = { from:'2026-12-01T10:15:00Z', to:'2026-12-02T10:15:00Z', appVersion:'00202612191230' }
const route = reactive({ params: { appId:'app' }, query:{ ...common, metric:'pss' }, fullPath:'overview' })
const api = vi.hoisted(() => ({ summary: vi.fn(), trend: vi.fn(), issues: vi.fn(), leaks: vi.fn() }))
vi.mock('vue-router', async original => ({ ...await original<typeof import('vue-router')>(),
  useRoute: () => route, useRouter: () => ({ push:vi.fn(), replace:vi.fn() }) }))
vi.mock('../api/memoryApi', () => ({ memoryApi:api }))
vi.mock('../api/memoryLeakApi', () => ({ memoryLeakApi:{ issues:api.issues, trend:api.leaks } }))
enableAutoUnmount(afterEach)
/** 保留真实请求调度，隔离外层布局和图表。 */
function render() {
  return mount(MemoryOverviewView, {global:{stubs:{
    AppLayout:{template:'<main><slot/></main>'}, MemoryMetricTrendChart:true, MemoryLeakTrendChart:true, RouterLink:RouterLinkStub,
  }}})
}

describe('内存概述', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    route.query = { ...common, metric:'pss' }
    route.fullPath = 'overview'
    api.summary.mockResolvedValue({pss:{runCount:1,p95Bytes:0}})
    api.trend.mockResolvedValue({points:[]})
    api.issues.mockResolvedValue({total:2,totalOccurrences:4,totalAffectedDevices:1,items:[]})
    api.leaks.mockResolvedValue({points:[]})
  })
  it('长 VSS 数值与分位标签成组展示，P95 保持突出', async () => {
    /** 复现五位数 VSS 峰值。 */
    const mib = 1024 * 1024
    api.summary.mockResolvedValue({ vss: {
      runCount: 4, p50Bytes: 6121.70 * mib, p95Bytes: 15224.57 * mib, p99Bytes: 16509.50 * mib,
    } })
    /** 第二张卡片为 VSS。 */
    const view = render()
    await flushPromises()
    const card = view.findAll('.cards button')[1]
    expect(card.findAll('.percentiles > span').map(item => item.text())).toEqual([
      'P50 6121.70', 'P95 15224.57', 'P99 16509.50',
    ])
    expect(card.get('.primary-percentile').text()).toBe('P95 15224.57')
  })

  it('共用四路窗口，切换指标只重读峰值趋势，保留零值和去重影响设备', async () => {
    route.query.appVersion = '  '+common.appVersion+' '
    const view = render()
    await flushPromises()
    expect(view.text()).toContain('仅统计 Activity Leak 和 Fragment Leak')
    expect(view.text()).toContain('「全部报告」')
    for (const request of [api.summary,api.issues,api.leaks,api.trend]) {
      expect(request).toHaveBeenCalledTimes(1)
      expect(request.mock.calls[0].at(-2)).toMatchObject(common)
    }
    expect(api.issues.mock.calls[0][1]).toMatchObject({sort:'affectedDevices',order:'desc',pageSize:5})
    expect(view.text()).toContain('P95 0.00')
    expect(view.text()).toContain('影响 1 台')
    expect(view.text()).toContain('历史已脱敏')
    route.query.metric = 'java_heap'
    route.fullPath = 'heap'
    await flushPromises()
    expect(api.trend).toHaveBeenCalledTimes(2)
    expect(api.trend.mock.calls[1].slice(1,3)).toEqual(['java_heap','hour'])
    expect(api.summary).toHaveBeenCalledTimes(1)
    expect(api.leaks).toHaveBeenCalledTimes(1)
    expect(api.issues).toHaveBeenCalledTimes(1)
  })
  it.each(['x'.repeat(129),'[phone]','a\tb'])('无效公共条件停止四项查询并允许报告专项入口',async value => {
    route.query.appVersion=value
    const view=render()
    await flushPromises()
    expect(view.find('[role=alert]').exists()).toBe(true)
    for (const request of Object.values(api)) expect(request).not.toHaveBeenCalled()
    expect(view.getComponent(RouterLinkStub).props('to')).toMatchObject({query:{appVersion:value}})
  })
  it('趋势失败只重试本区',async () => {
    api.trend.mockRejectedValueOnce(new Error())
    const view=render()
    await flushPromises()
    await view.get('.error-state button').trigger('click')
    await flushPromises()
    expect(api.trend).toHaveBeenCalledTimes(2)
    expect(api.summary).toHaveBeenCalledTimes(1)
    expect(view.text()).toContain('影响 1 台')
  })
})
