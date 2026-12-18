import { expect, it, vi, beforeEach } from 'vitest'
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { reactive } from 'vue'
import HealthOverviewView from './HealthOverviewView.vue'
import { requestJson } from '../api/http'

/** 可切换的路由快照。 */
const route = reactive({name:'health-overview',fullPath:'/a',params:{appId:'a'},query:{}})
vi.mock('vue-router', () => ({useRoute:()=>route,useRouter:()=>({replace:vi.fn()})}))
vi.mock('../api/http', () => ({requestJson:vi.fn(),errorMessage:()=> '请求失败'}))
/** 模拟总览响应，保留真实零值和缺失分母。 */
function overview(active: number) {
  // 各项比例。
  const rate = {value:active ? 0 : null, numerator:0, denominator:active, status:active?'ok':'no_data'}
  // 统一状态。
  const metric = {coverage:rate,deviceRate:rate,startRate:rate,events:0,unmatchedEvents:0,states:{}}
  // 页面所需字段。
  const summary = {from:1000,activeDevices:active,starts:active,startedDevices:active,metrics:{crash:metric,jvm:metric,native:metric,anr:metric}}
  return {summary,days:[summary],from:1000,to:2000}
}
/** 隔离图表和公共布局，仅验证页面行为。 */
function render() {
  return mount(HealthOverviewView,{global:{stubs:{AppLayout:{template:'<div><slot /></div>'},HealthTrend:true,RouterLink:RouterLinkStub}}})
}
beforeEach(()=>vi.clearAllMocks())
it('空数据不得显示成真实零发生率',async()=>{
  vi.mocked(requestJson).mockResolvedValueOnce(overview(0))
  const page = render()
  await flushPromises()
  expect(page.text()).toContain('暂无前台观测')
  expect(page.text()).not.toContain('0.00%')
  page.unmount()
})
it('请求失败后可恢复真实零发生率',async()=>{
  vi.mocked(requestJson).mockRejectedValueOnce(new Error()).mockResolvedValueOnce(overview(5))
  const page = render()
  await flushPromises()
  await page.get('[role=alert] button').trigger('click')
  await flushPromises()
  expect(page.text()).toContain('0.00%')
  expect(page.text()).toContain('0 / 5')
  page.unmount()
})
it('切应用取消旧请求并丢弃迟到的响应',async()=>{
  // 控制旧响应完成顺序。
  let finish!: (value:unknown)=>void
  vi.mocked(requestJson).mockReturnValueOnce(new Promise(resolve=>{finish=resolve})).mockResolvedValueOnce(overview(3))
  const page = render()
  route.params.appId='b'
  route.fullPath='/b'
  await flushPromises()
  finish(overview(7))
  await flushPromises()
  expect(vi.mocked(requestJson).mock.calls[0][1]?.signal?.aborted).toBe(true)
  expect(page.text()).toContain('0 / 3')
  expect(page.text()).not.toContain('0 / 7')
  page.unmount()
})

it('日期无效时不发送查询',async()=>{
  route.query = { start:'0000-invalid' }
  const page = render()
  await flushPromises()
  expect(page.get('[role=alert]').text()).toContain('请检查查询日期')
  expect(requestJson).not.toHaveBeenCalled()
  page.unmount()
  route.query = {}
})

it('版本筛选保留加号并传入专项链接',async()=>{
  route.query = { appVersion:'1.2+beta' }
  vi.mocked(requestJson).mockResolvedValueOnce(overview(2))
  const page = render()
  await flushPromises()
  expect(vi.mocked(requestJson).mock.calls[0][0]).toContain('appVersion=1.2%2Bbeta')
  // 修改输入但不提交时，入口仍应与总览结果一致。
  await page.get('[aria-label="应用版本"]').setValue('未提交')
  await page.get('[aria-label="开始日期"]').setValue('2000-01-01')
  // 各专项接收已提交的版本，ANR 自行决定粒度。
  const links = page.findAllComponents(RouterLinkStub).map(link => link.props('to'))
  expect(links).toContainEqual(expect.objectContaining({name:'versions',query:expect.objectContaining({target:'1.2+beta'})}))
  expect(links[0]).not.toMatchObject({query:{start:'2000-01-01'}})
  // 四个原专项链接仍独立检查。
  const targets = links.filter(link=>typeof link==='string' || !('name' in link) || link.name!=='versions')
  expect(targets).toHaveLength(4)
  for (const target of targets) expect(target).toMatchObject({query:{appVersion:'1.2+beta'}})
  expect(targets).toContainEqual(expect.objectContaining({name:'anr-list',query:expect.not.objectContaining({interval:expect.anything()})}))
  page.unmount()
  route.query = {}
})
