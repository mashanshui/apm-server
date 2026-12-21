import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import { createDefaultMemoryMetricFilters } from '../utils/memoryQuery'
import MemoryRunsPanel from './MemoryRunsPanel.vue'

/** 路由只携带桶起点。 */
const route = reactive({query:{bucketStart:undefined as string|undefined}})
const router = { replace:vi.fn(), push:vi.fn() }
const api = vi.hoisted(() => ({runs:vi.fn()}))
vi.mock('../api/memoryApi', () => ({memoryApi:api}))
vi.mock('vue-router', () => ({useRoute:()=>route,useRouter:()=>router}))
enableAutoUnmount(afterEach)
/** 非整点首尾桶。 */
const filters = {...createDefaultMemoryMetricFilters(),from:'2026-01-01T10:15:00Z',to:'2026-01-01T11:15:00Z'}
const point = {bucketStart:'2026-01-01T10:00:00Z', bucketEnd:'2026-01-01T11:00:00Z',runCount:1,
  averageBytes:0,p50Bytes:0,p90Bytes:0,p95Bytes:0,p99Bytes:0,status:'ok'}
const trend = {appId:'a',from:filters.from,to:filters.to,metric:'pss' as const,interval:'hour' as const,
  points:[point],status:'ok',dataSource:'memory'}
describe('选桶运行列表',()=>{
  beforeEach(()=>{
    vi.resetAllMocks()
    route.query.bucketStart=point.bucketStart
    api.runs.mockResolvedValue({items:[]})
  })
  it('趋势不可用时保留桶，恢复后取交集，改变分位数不刷新列表',async()=>{
    const view=mount(MemoryRunsPanel,{props:{appId:'a',filters,trend:null,trendError:'timeout'}})
    expect(api.runs).not.toHaveBeenCalled()
    expect(view.text()).toContain('重试趋势')
    await view.setProps({trend,trendError:null})
    expect(api.runs.mock.calls[0][2]).toMatchObject({from:'2026-01-01T10:15:00.000Z',to:'2026-01-01T11:00:00.000Z'})
    await view.setProps({filters:{...filters,percentile:'p99'}})
    expect(api.runs).toHaveBeenCalledTimes(1)
    route.query.bucketStart=undefined
    await flushPromises()
    expect(api.runs.mock.calls[1][2]).toMatchObject({from:filters.from,to:filters.to})
  })
  it('空桶不可恢复',()=>{
    mount(MemoryRunsPanel,{props:{appId:'a',filters,trend:{...trend,points:[{...point,runCount:0}]},trendError:null}})
    expect(router.replace).toHaveBeenCalledTimes(1)
    expect(api.runs).not.toHaveBeenCalled()
  })
  it('切应用后丢弃旧响应',async()=>{
    let finish!: (data: unknown)=>void
    api.runs.mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
    const view=mount(MemoryRunsPanel,{props:{appId:'a',filters,trend,trendError:null}})
    await view.setProps({appId:'b'})
    finish({items:[{eventId:'old',appVersion:'old-version',bytes:0}]})
    await flushPromises()
    expect(view.text()).not.toContain('old-version')
    expect(view.text()).toContain('没有匹配')
  })
})
