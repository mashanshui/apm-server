import { beforeEach,expect,it,vi } from 'vitest'
import { reactive } from 'vue'
import { flushPromises,mount,RouterLinkStub } from '@vue/test-utils'
import { parseVersionOrigin } from '../utils/versionReturn'
import VersionAnalysisView from './VersionAnalysisView.vue'
import {requestJson} from '../api/http'
import {date,day,midnight} from './versionAnalysis'

/** 每次模拟导航更新地址。 */
const route=reactive({name:'versions',fullPath:'',params:{appId:'a'},query:{} as Record<string,string>})
/** 记录提交。 */
const push=vi.fn()
vi.mock('vue-router',()=>({useRoute:()=>route,useRouter:()=>({push})}))
vi.mock('../api/http',()=>({requestJson:vi.fn(),errorMessage:()=> '查询失败'}))
/** 请求桩。 */
const api=vi.mocked(requestJson)
/** 上海昨日。 */
const from=midnight(date(Date.now()-day))
/** 特殊名称。 */
const selection={base:'B+1',target:'T & 2',baseFrom:String(from),targetFrom:String(from),baseTo:String(from+day),targetTo:String(from+day)}
/** 生成同名合并的一行。 */
function version(appVersion:string,code:number) {
  /** 空日。 */
  const rate={status:'no_data',value:null,numerator:0,denominator:0}
  /** 模块指标。 */
  const metric={deviceRate:rate,startRate:rate,coverage:rate,events:0,matchedEvents:0,unmatchedEvents:0}
  /** 统计行。 */
  const summary={from,to:from+day,activeDevices:0,startedDevices:0,starts:0,metrics:{crash:metric,jvm:metric,native:metric,anr:metric}}
  return {appVersion,minCode:String(code),maxCode:String(code+1),buildCount:2,versionCodeCount:2,observedDays:0,summary,days:[summary],crashFree:rate}
}
/** 只模拟请求层。 */
function render() {
  return mount(VersionAnalysisView,{global:{stubs:{AppLayout:{template:'<div><slot/></div>'},HealthTrend:true,RouterLink:RouterLinkStub}}})
}
beforeEach(()=>{
  api.mockReset()
  push.mockReset()
  route.query={}
  route.params.appId='a'
  route.fullPath='/a'
})
it('同名合并为一行，单版不请求比较，跨页保留目标',async()=>{
  api.mockResolvedValueOnce({items:[version('T',3)],page:1,total:1})
  const page=render()
  await flushPromises()
  expect(page.text()).toContain('仅一个版本')
  expect(page.get('tbody button[aria-pressed=true]').text()).toBe('目标版本')
  expect(page.get('tbody button[aria-pressed=false]').text()).toBe('设为基准')
  expect(page.findAll('tbody details')).toHaveLength(1)
  expect(api).toHaveBeenCalledTimes(1)
  api.mockResolvedValueOnce({items:[version('B',1)],page:2,total:21})
  route.query={lp:'2'}
  route.fullPath='/a?lp=2'
  await flushPromises()
  await page.get('tbody button').trigger('click')
  expect(page.get('tbody button[aria-pressed=true]').text()).toBe('基准版本')
  expect(page.get('tbody button[aria-pressed=false]').text()).toBe('设为目标')
  expect(page.text()).toContain('目标 · T')
  await page.get('.button-primary').trigger('click')
  expect(push).toHaveBeenCalledWith(expect.objectContaining({query:expect.objectContaining({base:'B',target:'T'})}))
  page.unmount()
})
it('两侧改选对方时互换，单版改选只移动角色',async()=>{
  api.mockResolvedValueOnce({items:[version('T',3),version('B',1)],page:1,total:2})
  const page=render()
  await flushPromises()
  /** 按版本行依次取基准和目标按钮。 */
  const buttons=page.findAll('tbody button')
  await buttons[0].trigger('click')
  expect(buttons.map(b=>b.text())).toEqual(['基准版本','设为目标','设为基准','目标版本'])
  expect(page.get('.button-primary').attributes('disabled')).toBeUndefined()
  await buttons[1].trigger('click')
  expect(buttons.map(b=>b.text())).toEqual(['设为基准','目标版本','基准版本','设为目标'])
  page.unmount()
  api.mockResolvedValueOnce({items:[version('T',3)],page:1,total:1})
  /** 单版时另一侧应保持待选。 */
  const single=render()
  await flushPromises()
  await single.get('tbody button').trigger('click')
  expect(single.text()).toContain('目标 · 待选')
  expect(single.findAll('tbody button[aria-pressed=true]')).toHaveLength(1)
  expect(single.get('.button-primary').attributes('disabled')).toBeDefined()
  single.unmount()
})
it('交换方向、异期等长校验和特殊字符编码',async()=>{
  route.query={...selection,separate:'1'}
  api.mockImplementation(()=>new Promise(()=>{}))
  const page=render()
  expect(api.mock.calls[1][0]).toContain('base=B%2B1&target=T+%26+2')
  await page.findAll('button').find(b=>b.text().includes('交换'))!.trigger('click')
  await page.get('[aria-label="基准开始"]').setValue(date(from-day))
  await page.get('.button-primary').trigger('click')
  expect(page.text()).toContain('等长')
  expect(push).not.toHaveBeenCalled()
  await page.get('[aria-label="目标开始"]').setValue(date(from-day))
  await page.get('.button-primary').trigger('click')
  expect(push.mock.calls[0][0].query).toMatchObject({base:'T & 2',target:'B+1'})
  page.unmount()
})
it('切应用取消三个请求，过期链接不读库',async()=>{
  route.query={...selection}
  api.mockImplementation(()=>new Promise(()=>{}))
  const page=render()
  const signals=api.mock.calls.map(call=>call[1]?.signal)
  expect(signals).toHaveLength(3)
  route.params.appId='b'
  route.query={}
  route.fullPath='/b'
  await flushPromises()
  expect(signals.every(s=>s?.aborted)).toBe(true)
  expect(api.mock.calls[3][0]).toContain('/apps/b/versions?')
  expect(page.text()).not.toContain('T & 2')
  route.query={start:'2000-01-01'}
  route.fullPath='/b?old'
  await flushPromises()
  expect(page.text()).toContain('链接日期已过期')
  expect(api).toHaveBeenCalledTimes(4)
  page.unmount()
})
it('断线、覆盖提示、独立重试和样本链接保留双侧日期',async()=>{
  route.query={...selection,ip:'2',metric:'anr',trend:'startRate'}
  /** 分母不足时所有变化为空。 */
  const changes=Object.fromEntries(['activeDevices','starts','startedDevices','crashFree',...['deviceRate','startRate','coverage','events','matchedEvents','unmatchedEvents'].map(k=>'anr.'+k)]
    .map(k=>[k,{absolute:null,relative:null,reason:'NO_DATA'}]))
  const base=version(selection.base,1),target=version(selection.target,3)
  api.mockResolvedValueOnce({items:[target,base],page:1,total:2}).mockResolvedValueOnce({base,target,changes:{...changes,'anr.warning':true}}).mockRejectedValueOnce(new Error())
  const page=render()
  await flushPromises()
  expect(page.text()).toContain('覆盖差距')
  expect(page.text()).toContain('暂无数据')
  expect(page.findAll('button').find(b=>b.text()==='ANR')!.attributes('aria-pressed')).toBe('true')
  expect((page.get('[aria-label="趋势指标"]').element as HTMLSelectElement).value).toBe('startRate')
  await page.get('[aria-label="趋势指标"]').setValue('coverage')
  expect(push).toHaveBeenCalledWith({query:{...route.query,trend:'coverage'}})
  expect(page.getComponent({name:'HealthTrend'}).props('series')[0].data).toEqual([null])
  expect(page.text()).toContain('重试问题')
  /** 合成代表事件。 */
  const impact={rate:base.crashFree,eventId:'sample',buildId:'build'}
  api.mockResolvedValueOnce({page:2,total:21,counts:{uncomparable:2},uncomparableEvents:7,rules:{},historyFrom:from,historyTo:from+day,
    items:[{tracking:{trackable:true,status:'IN_PROGRESS',assignee:{displayName:'小林',active:true,member:true},fixedAppVersion:'3.2'},category:'persistent',module:'anr',base:impact,target:impact,fingerprint:'a'.repeat(64),reasons:['persistent'],olderName:'A'}]})
  await page.findAll('button').find(b=>b.text()==='重试问题')!.trigger('click')
  await flushPromises()
  expect(api).toHaveBeenCalledTimes(4)
  expect(api.mock.calls[3][0]).toContain('page=2')
  expect(page.text()).toContain('第 2 页')
  expect(page.text()).toContain('最近 A')
  expect(page.text()).toContain('2 组、7 次异常不可跨版本')
  expect(page.text()).toContain('样本过期')
  expect(page.find('.basis-id.truncated-id').text()).toBe('a'.repeat(64))
  expect(page.find('.basis-build-id.truncated-id').text()).toBe('build')
  const links=page.findAllComponents(RouterLinkStub).map(l=>l.props('to'))
  expect(page.text()).toContain('处理中')
  expect(page.text()).toContain('小林')
  expect(page.text()).toContain('修复版本 3.2')
  expect(links[0]).toMatchObject({name:'anr-issue-events',query:{eventId:'sample',source:'versions',v_ip:'2',v_target:selection.target}})
  expect(links[1]).toMatchObject({name:'anr-event-detail',params:{eventId:'sample'},query:{appVersion:selection.base,from:new Date(from).toISOString()}})
  expect(links[4]).toMatchObject({name:'anr-issue-events',query:{appVersion:selection.target,to:new Date(from+day).toISOString()}})
  for (const link of links) expect(link).toMatchObject({query:{source:'versions',v_ip:'2'}})
  await page.get('[aria-label="处理状态"]').setValue('unhandled')
  expect(push).toHaveBeenLastCalledWith({query:{...route.query,tracking:'unhandled',ip:undefined}})
  /** 仅重载问题区，已缩减页允许恢复。 */
  const empty={items:[],page:2,total:1,counts:{},rules:{},historyFrom:from,historyTo:from+day}
  api.mockResolvedValueOnce(empty)
  route.query={...route.query,tracking:'unhandled'}
  route.fullPath='/a?tracking=unhandled&ip=2'
  await flushPromises()
  expect(api).toHaveBeenCalledTimes(5)
  expect(api.mock.calls[4][0]).toContain('trackingStatus=unhandled')
  await page.findAll('button').find(b=>b.text()==='回到第 1 页')!.trigger('click')
  expect(push.mock.calls.at(-1)![0].query.ip).toBeUndefined()
  api.mockResolvedValueOnce({...empty,total:0,page:1})
  route.query={...selection,metric:'anr',tracking:'unhandled',category:'uncomparable'}
  route.fullPath='/a?category=uncomparable&tracking=unhandled'
  await flushPromises()
  expect(page.text()).toContain('切回全部状态查看样本')
  api.mockResolvedValueOnce({...empty,total:1,page:1,items:[{category:'uncomparable',tracking:{trackable:false},
    module:'native',base:impact,target:impact,fingerprint:'a'.repeat(64),reasons:['uncomparable']}]})
  route.query={...selection,metric:'anr',category:'uncomparable'}
  route.fullPath='/a?category=uncomparable'
  await flushPromises()
  expect(page.text()).toContain('不可跨版本跟踪')
  expect(page.text()).not.toContain('进入处理')
  expect(page.text()).not.toContain('同组上报')
  expect(page.findComponent(RouterLinkStub).props('to')).toMatchObject({name:'crash-event-detail',query:{source:'versions'}})
  page.unmount()
})

it('只有异常的旧版显示分母不足，空版本与零命中分开显示',async()=>{
  /** 保留异常且没有对应监控快照。 */
  const legacy=version('旧版',1)
  Object.assign(legacy.summary.metrics.crash.deviceRate,{status:'denominator_insufficient'})
  legacy.summary.metrics.crash.events=3
  api.mockResolvedValueOnce({items:[legacy],page:1,total:1})
  const page=render()
  await flushPromises()
  expect(page.text()).toContain('有效分母不足')
  expect(page.text()).toContain('全量 3')
  expect(page.text()).not.toContain('0/0')
  page.unmount()
})

it('异期搜索版本保留已填日期，不提前提交比较',async()=>{
  route.query={separate:'1',target:'T',bs:date(from-2*day),be:date(from-day)}
  api.mockResolvedValueOnce({items:[version('T',3)],page:1,total:1})
  const page=render()
  await flushPromises()
  expect(page.find('[aria-label="列表开始"]').exists()).toBe(false)
  expect((page.get('[aria-label="基准开始"]').element as HTMLInputElement).value).toBe(date(from-2*day))
  await page.get('[aria-label="精确版本名"]').setValue('B+1')
  await page.get('form').trigger('submit')
  expect(push.mock.calls[0][0].query).toMatchObject({search:'B+1',bs:date(from-2*day),be:date(from-day),baseFrom:undefined})
  expect(api).toHaveBeenCalledTimes(1)
  page.unmount()
})

/** 超限后允许清除状态条件，不必重复提交同一批过滤键。 */
it('问题筛选失败时可切回全部状态并保留版本和分类', async () => {
  route.query={...selection,tracking:'OPEN',ip:'2',category:'regression'}
  api.mockResolvedValueOnce({items:[],page:1,total:0}).mockImplementationOnce(()=>new Promise(()=>{}))
    .mockRejectedValueOnce(new Error('问题跟踪查询超过数量限制'))
  /** 保持趋势请求在途，问题区仍能独立恢复。 */
  const page=render()
  await flushPromises()
  await page.findAll('button').find(b=>b.text()==='切回全部状态')!.trigger('click')
  expect(push).toHaveBeenCalledWith({query:{...route.query,tracking:undefined,ip:undefined}})
  page.unmount()
})

/** 目标样本独立于统计代表事件，返回时恢复筛选和分页。 */
it.each([['reoccurred','修复后再现','查看再现样本'], ['needs_verification','修复待核实','查看待核实样本']] as const)(
  '按核验结论筛选并返回 %s', async (tracking,label,link) => {
    route.query={...selection,ip:'2',metric:'anr',tracking,category:'persistent',is:'events'}
    // 同一统计分类与人工状态。
    const base=version(selection.base,1),target=version(selection.target,3)
    const changes=Object.fromEntries(['activeDevices','starts','startedDevices','crashFree',...['deviceRate','startRate','coverage','events','matchedEvents','unmatchedEvents'].map(k=>'anr.'+k)]
      .map(k=>[k,{absolute:null,relative:null,reason:'NO_DATA'}]))
    // 普通代表事件与核验样本不同。
    const impact={rate:base.crashFree,eventId:'ordinary',buildId:'build'}
    api.mockResolvedValueOnce({items:[target,base],page:1,total:2}).mockResolvedValueOnce({base,target,changes})
      .mockResolvedValueOnce({page:2,total:21,counts:{persistent:21},rules:{},historyFrom:from,historyTo:from+day,
        items:[{tracking:{trackable:true,status:'RESOLVED',fixVerification:{status:tracking.toUpperCase(),sample:{eventId:'hit'}}},
          category:'persistent',module:'anr',base:impact,target:impact,fingerprint:'a'.repeat(64),reasons:['persistent']}]})
    // 完整页面主行。
    const page=render()
    await flushPromises()
    expect(api.mock.calls[2][0]).toContain('trackingStatus='+tracking)
    expect(page.get('article').text()).toContain('持续')
    expect(page.get('article .state').text()).toBe('已解决')
    expect(page.get('article .verification').text()).toBe(label)
    const to=page.findAllComponents(RouterLinkStub).find(l=>l.text()===link)!.props('to')
    expect(to).toMatchObject({name:'anr-event-detail',params:{eventId:'hit'},query:{appVersion:selection.target,from:new Date(from).toISOString()}})
    if (typeof to === 'string') throw new Error('样本必须使用具名路由')
    expect(parseVersionOrigin(to.query,'a')?.query).toEqual(route.query)
    await page.get('[aria-label="处理状态"]').setValue('OPEN')
    await page.get('[aria-label="处理状态"]').setValue(tracking)
    expect(push).toHaveBeenLastCalledWith({query:{...route.query,ip:undefined}})
    page.unmount()
  })
