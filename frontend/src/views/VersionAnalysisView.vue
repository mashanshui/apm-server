<script setup lang="ts">
import AppBadge from '../components/common/AppBadge.vue'
import AppButton from '../components/common/AppButton.vue'
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import FixVerificationBadge from '../components/FixVerificationBadge.vue'
import AppLayout from '../components/AppLayout.vue'
import AppSelect from '../components/AppSelect.vue'
import HealthTrend from '../components/HealthTrend.vue'
import TruncatedId from '../components/TruncatedId.vue'
import { versionOrigin } from '../utils/versionReturn'
import { formatNumber } from '../utils/format'
import { categories, fixedVersion, statusLabels, date, day, midnight, modules, percent, reasons, time, usePanel,
  type Bucket,type Delta,type Issue,type Issues,type Module,type Page,type Pair,type Rate,type Version } from './versionAnalysis'

/** 路由快照。 */
const route=useRoute()
/** 历史导航。 */
const router=useRouter()
/** 当前应用。 */
const appId=computed(()=>String(route.params.appId))
/** 双版角色。 */
const roles={base:'基准',target:'目标'}
/** 趋势指标。 */
const rates={deviceRate:'设备率',startRate:'启动率',coverage:'覆盖率'}
/** 列表排序下拉选项。 */
const listSortOptions=[{value:'maxCode',label:'最高版本码'},{value:'activeDevices',label:'活跃设备'}]
/** 趋势指标下拉选项。 */
const trendRateOptions=Object.entries(rates).map(([value,label])=>({value,label}))
/** 问题模块筛选下拉选项。 */
const issueModuleOptions=[{value:'',label:'全部模块'},{value:'jvm',label:'JVM'},{value:'anr',label:'ANR'},{value:'native',label:'Native'}]
/** 问题处理状态筛选下拉选项。 */
const issueTrackingOptions=[
  {value:'',label:'全部处理状态'},
  {value:'unhandled',label:'未处理（待处理及处理中）'},
  {value:'reoccurred',label:'修复后再现'},
  {value:'needs_verification',label:'修复待核实'},
  ...Object.entries(statusLabels).map(([value,label])=>({value,label})),
]
/** 问题排序下拉选项。 */
const issueSortOptions=[{value:'',label:'有效影响设备'},{value:'events',label:'目标事件数'},{value:'lastSeenAt',label:'最近发生'}]
/** 从专项返回时沿用原模块，仅接受已知的指标名。 */
const moduleKey=computed<Module>(()=>Object.hasOwn(modules,get('metric'))?get('metric') as Module:'crash')
/** 趋势切换只改变展示，保留已冻结的窗口。 */
const rateKey=computed<keyof typeof rates>(()=>Object.hasOwn(rates,get('trend'))?get('trend') as keyof typeof rates:'deviceRate')
/** 名称列表。 */
const listing=usePanel<Page<Version> & {missingName:number}>('列表')
/** 双版汇总。 */
const comparison=usePanel<Pair>('对比')
/** 分类明细。 */
const problems=usePanel<Issues>('问题')
/** 模板顶层引用。 */
const list=listing.data,pair=comparison.data,issues=problems.data
/** 请求失败独立展示。 */
const listError=listing.error,pairError=comparison.error,issueError=problems.error
/** 用户尚未提交的筛选。 */
const draft=reactive({start:'',end:'',search:'',base:'',target:'',separate:false,bs:'',be:'',ts:'',te:''})
/** 当前选择与查询结果分开。 */
const submitted=ref('')
/** 日期提示。 */
const warning=ref('')
/** 按需展开监控覆盖明细的版本名集合，默认收起以保持版本表紧凑单行。 */
const expandedVersions = ref<Set<string>>(new Set())
/** 切换指定版本的覆盖明细子行展开状态。 */
function toggleVersionDetail(appVersion: string) {
  const next = new Set(expandedVersions.value)
  if (next.has(appVersion)) next.delete(appVersion)
  else next.add(appVersion)
  expandedVersions.value = next
}
/** 回归分类对应的语义徽章类名。 */
function categoryBadgeTone(category: string) {
  if (category === 'worsened' || category === 'resurfaced') return 'danger'
  if (category === 'new_in_window') return 'warning'
  if (category === 'persistent') return 'primary'
  return undefined
}
/** 避免同一应用翻页清空待选项。 */
let context=''
/** 列表截至时间。 */
let cutoff=0
/** 提取字符串，禁止隐式数组转换。 */
function get(key:string,fallback='') { return typeof route.query[key]==='string' ? String(route.query[key]) : fallback }
/** 日期窗口选择快照。 */
function signature() {
  return JSON.stringify([draft.base,draft.target,draft.separate,...(draft.separate?[draft.bs,draft.be,draft.ts,draft.te]:[draft.start,draft.end])])
}
/** 草稿更改时隐藏旧结果。 */
const pending=computed(()=>submitted.value!==signature())
/** 更新一组 URL 参数。 */
function navigate(values:Record<string,string|undefined>) {
  void router.push({query:{...route.query,...values}})
}
/** 缩小结果后回到第一页。 */
function filter(key:string,value:string) { navigate({[key]:value||undefined,ip:undefined}) }
/** 确认日期在保留范围内。 */
function valid(start:string,end:string,complete=false) {
  return [start,end].every(v=>Number.isFinite(midnight(v)) && date(midnight(v))===v)
    && start<=end && start>=date(Date.now()-29*day) && end<=date(Date.now()-(complete?day:0))
}
/** 提交双版，日期以毫秒冻结。 */
function compare() {
  /** 选择的上海自然日。 */
  const [bs,be,ts,te]=draft.separate?[draft.bs,draft.be,draft.ts,draft.te]:[draft.start,draft.end,draft.start,draft.end]
  if (!valid(bs,be,draft.separate)||!valid(ts,te,draft.separate)||midnight(be)-midnight(bs)!==midnight(te)-midnight(ts)) {
    warning.value='请在近 30 天内选择等长窗口，分别选日期时不含今天'
    return
  }
  /** 双方共用同一时刻。 */
  const now=Date.now()
  // 再次提交时重新读取归组并保留已经选择的分类。
  navigate({base:draft.base,target:draft.target,baseFrom:String(midnight(bs)),baseTo:String(Math.min(now,midnight(be)+day)),
    targetFrom:String(midnight(ts)),targetTo:String(Math.min(now,midnight(te)+day)),ip:undefined,
    start:draft.start,end:draft.end,separate:draft.separate?'1':undefined,at:String(now),
    bs:undefined,be:undefined,ts:undefined,te:undefined})
}
/** 调整列表范围或搜索。 */
function search() {
  if (draft.separate && !valid(draft.start,draft.end)) {
    draft.start=date(Date.now()-29*day)
    draft.end=date(Date.now())
  }
  if (!valid(draft.start,draft.end)) {warning.value='请重选近 30 天内的日期';return}
  navigate({start:draft.start,end:draft.end,search:draft.search||undefined,lp:undefined,at:String(Date.now()),
    base:draft.base||undefined,target:draft.target||undefined,separate:draft.separate?'1':undefined,
    baseFrom:undefined,baseTo:undefined,targetFrom:undefined,targetTo:undefined,ip:undefined,
    // 搜索另一版本时保留尚未提交的异期选择，不据此发起比较。
    bs:draft.separate?draft.bs:undefined,be:draft.separate?draft.be:undefined,
    ts:draft.separate?draft.ts:undefined,te:draft.separate?draft.te:undefined})
}
/** 已选版本改任另一角色时，连同对应日期一起交换。 */
function selectVersion(role:keyof typeof roles, version:string) {
  if (draft[role]===version) return
  if (draft[role==='base'?'target':'base']===version) {
    swap()
    return
  }
  draft[role]=version
}
/** 互换观察方向。 */
function swap() {
  ;[draft.base,draft.target]=[draft.target,draft.base]
  ;[draft.bs,draft.ts]=[draft.ts,draft.bs]
  ;[draft.be,draft.te]=[draft.te,draft.be]
}
/** 应用或地址变化后恢复对应查询。 */
function restore() {
  if (route.name!=='versions') return
  /** 列表独立于问题分页。 */
  const key=JSON.stringify([appId.value,get('at'),get('start'),get('end'),get('base'),get('target'),get('baseFrom'),get('baseTo'),get('targetFrom'),get('targetTo'),get('separate')])
  warning.value=''
  if (context!==key) {
    context=key
    cutoff=Number(get('at'))||Date.now()
    Object.assign(draft,{start:get('start',date(Date.now()-6*day)),end:get('end',date(Date.now())),search:get('search'),
      base:get('base'),target:get('target'),separate:get('separate')==='1',bs:get('bs'),be:get('be'),ts:get('ts'),te:get('te')})
    submitted.value=''
    comparison.clear()
    problems.clear()
    listing.clear()
  }
  draft.search=get('search')
  if ((!draft.separate && !valid(draft.start,draft.end)) || !Number.isFinite(cutoff) || cutoff<midnight(draft.separate?date(Date.now()-29*day):draft.start)) {
    warning.value='链接日期已过期，请重选近 30 天';return
  }
  /** 列表异期时检索完整保留期。 */
  const root='/api/v1/apps/'+encodeURIComponent(appId.value)+'/versions'
  /** 按提交时刻冻结翻页范围。 */
  const query=new URLSearchParams({from:String(midnight(draft.separate?date(Date.now()-29*day):draft.start)),
    to:String(draft.separate?cutoff:Math.min(cutoff,midnight(draft.end)+day)),page:get('lp','1'),sortBy:get('ls','maxCode'),order:get('lo','desc')})
  if (get('search')) query.set('appVersion',get('search'))
  void listing.load(root+'?'+query)
  if (!get('baseFrom')) return
  /** 保留双版的绝对时间，不随翻页推进。 */
  const args=new URLSearchParams()
  for (const k of ['base','target','baseFrom','baseTo','targetFrom','targetTo']) args.set(k,get(k))
  if (!submitted.value) {
    /** 链接中的日期可能已超出可查范围。 */
    const values=['baseFrom','baseTo','targetFrom','targetTo'].map(k=>Number(get(k)))
    if (values.some(n=>!Number.isSafeInteger(n)||n<midnight(date(Date.now()-29*day))||n>Date.now())) {
      warning.value='对比链接已过期，请重新选择日期';return
    }
    ;[draft.bs,draft.be,draft.ts,draft.te]=values.map((n,i)=>date(n-i%2))
    submitted.value=signature()
  }
  void comparison.load(root+'/compare?'+args)
  for (const [k,v] of Object.entries({module:'module',category:'category',trackingStatus:'tracking',page:'ip',sortBy:'is',order:'io'}))
    if (get(v)) args.set(k,get(v))
  void problems.load(root+'/compare/issues?'+args)
}
watch(()=>route.fullPath,restore,{immediate:true})
watch(list,result=>{
  if (!result || submitted.value || get('search') || result.page!==1 || get('ls','maxCode')!=='maxCode' || get('lo','desc')!=='desc') return
  draft.target ||= result.items[0]?.appVersion||''
  /** 只推荐码明确较低的相邻版。 */
  const target=result.items.find(v=>v.appVersion===draft.target)
  if (target) draft.base ||= result.items.find(v=>BigInt(v.maxCode)<BigInt(target.minCode))?.appVersion||''
})
/** 区分没有任何记录、有异常但缺分母、真实零命中。 */
function ratio(r:Rate,compact=false) {
  if (r.status==='no_data') return '暂无数据'
  if (!r.denominator) return '有效分母不足'
  return percent(r.value)+(compact?'':' · '+r.numerator+'/'+r.denominator)
}
/** 带方向的变化。 */
function signed(n:number|null,unit='') { return n==null?'—':(n>0?'+':'')+n.toFixed(unit?2:0)+unit }
/** 根据指标极性与变化方向计算语义色调（退化红、改善绿、持平或中性默认）。 */
function deltaTone(value: number | null, polarity: 'lower-better' | 'higher-better' | 'neutral'): 'danger' | 'success' | 'neutral' {
  if (value == null || value === 0 || polarity === 'neutral') return 'neutral'
  if (polarity === 'lower-better') return value > 0 ? 'danger' : 'success'
  return value > 0 ? 'success' : 'danger'
}
/** 表格行与服务端变化值一一对应。 */
const rows=computed(()=>{
  if (!pair.value) return []
  /** 双版数据。 */
  const data=pair.value
  /** 构建单个指标，附带极性与方向语义。 */
  function row(label:string,key:string,format:(s:Bucket)=>string,rate=false,polarity:'lower-better'|'higher-better'|'neutral'='neutral') {
    /** 差异字段（兼容测试局部 mock 省略部分 key 的场景）。 */
    const delta=data.changes?.[key] as Delta | undefined
    const abs = delta?.absolute ?? null
    const rel = delta?.relative ?? null
    const arrow = abs == null || abs === 0 ? '' : abs > 0 ? ' ↑' : ' ↓'
    return {
      label,
      b:data.base.crashFree.status==='no_data'?'暂无数据':format(data.base.summary),
      t:data.target.crashFree.status==='no_data'?'暂无数据':format(data.target.summary),
      absolute: abs == null ? '—' : `${signed(abs,rate?' 个百分点':'')}${arrow}`,
      relative:delta?.reason==='ZERO_BASE'?'基准为零':signed(rel==null?null:rel*100,'%'),
      tone: deltaTone(abs, polarity),
    }
  }
  /** 当前模块。 */
  const m=moduleKey.value
  return [
    row('活跃设备','activeDevices',s=>formatNumber(s.activeDevices),false,'neutral'),
    row('启动设备','startedDevices',s=>formatNumber(s.startedDevices),false,'neutral'),
    row('主进程启动','starts',s=>formatNumber(s.starts),false,'neutral'),
    ...Object.entries(rates).map(([k,label])=>row(label,m+'.'+k,s=>ratio(s.metrics[m][k as keyof typeof rates]),true,k==='coverage'?'higher-better':'lower-better')),
    ...(m==='crash'?[row('无崩溃设备率','crashFree',s=>ratio(s===data.base.summary?data.base.crashFree:data.target.crashFree),true,'higher-better')]:[]),
    row('全部异常',m+'.events',s=>formatNumber(s.metrics[m].events),false,'lower-better'),
    row('匹配异常',m+'.matchedEvents',s=>formatNumber(s.metrics[m].matchedEvents),false,'lower-better'),
    row('未匹配异常',m+'.unmatchedEvents',s=>formatNumber(s.metrics[m].unmatchedEvents),false,'lower-better'),
  ]
})
/** 双方按日序号对齐，空日断线。 */
const series=computed(()=>[pair.value?.base,pair.value?.target].map((v,i)=>({
  name:(i?'目标 · ':'基准 · ')+(v?.appVersion||''),data:v?.days.map(d=>{
    /** 缺分母的日桶保持空值。 */
    const value=d.metrics[moduleKey.value][rateKey.value].value
    return value===null?null:Number((value*100).toFixed(4))
  })||[]
})))
/** 样本和同组列表使用该侧窗口。 */
function detail(issue:Issue,side:'base'|'target',group=false,eventId=issue[side].eventId) {
  /** 版本及区间。 */
  const v=pair.value![side]
  return {name:(issue.module==='anr'?'anr':'crash')+(group?'-issue-events':'-event-detail'),
    params:{appId:appId.value,...(group?{fingerprint:issue.fingerprint}:{eventId})},
    query:{...versionOrigin(route.query),...(group?{eventId}:{}),
      appVersion:v.appVersion,from:new Date(v.summary.from).toISOString(),to:new Date(v.summary.to).toISOString()}}
}
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header"><div><h1>版本分析</h1><p class="subtitle">北京时间 · 按版本名合并构建 · 同一安装可出现在多个版本，活跃数不可相加</p></div></header>
    <section class="panel">
      <form class="line" @submit.prevent="search">
        <strong v-if="draft.separate">近 30 天全部版本</strong>
        <template v-else>
        <AppButton v-for="n in [7,30]" :key="n" type="button" @click="draft.start=date(Date.now()-(n-1)*day); draft.end=date(Date.now()); search()">近 {{n}} 天</AppButton>
        <input type="date" v-model="draft.start" aria-label="列表开始"/> 至 <input type="date" v-model="draft.end" aria-label="列表结束"/>
        </template>
        <input v-model="draft.search" placeholder="精确版本名" maxlength="256" aria-label="精确版本名"/>
        <AppButton type="submit">查询 / 刷新</AppButton>
        <span class="inline-select">
          <AppSelect aria-label="列表排序" size="md" :model-value="get('ls','maxCode')" :options="listSortOptions" @change="navigate({ls:String($event),lp:undefined})" />
        </span>
        <AppButton type="button" @click="navigate({lo:get('lo')==='asc'?'desc':'asc',lp:undefined})">{{get('lo')==='asc'?'升序 ↑':'降序 ↓'}}</AppButton>
      </form>
      <p v-if="listError" role="alert">{{listError}} <AppButton @click="listing.retry">重试列表</AppButton></p>
      <template v-else-if="list">
        <p v-if="list.total>10000">仅支持前 500 页，请缩小范围或按名称查找。</p>
        <p v-if="list.missingName">缺少版本名的记录 {{list.missingName}} 条</p>
        <p v-if="!list.total">当前范围暂无版本数据</p>
        <div v-else class="scroll"><table>
          <thead><tr><th>版本 / 版本码</th><th>构建</th><th>活跃设备</th><th>启动</th><th>综合 Crash 设备率</th><th>ANR 设备率</th><th>选择</th></tr></thead>
          <tbody><tr v-for="v in list.items" :key="v.appVersion">
            <td>
              <div class="version-cell-main"><strong>{{v.appVersion}}</strong> · {{v.versionCodeCount>1?v.minCode+'–'+v.maxCode+'（同名合并）':v.maxCode}}</div>
              <details class="version-inline-details"><summary>覆盖明细 · {{v.versionCodeCount}} 个版本码</summary>
                <div class="version-coverage-grid">
                  <p v-for="(label,k) in modules" :key="k"><strong>{{label}}</strong> · 覆盖 {{ratio(v.summary.metrics[k].coverage)}} · 全量 {{formatNumber(v.summary.metrics[k].events)}} · 未匹配 {{formatNumber(v.summary.metrics[k].unmatchedEvents)}}</p>
                </div>
              </details>
            </td>
            <td>{{v.buildCount}}</td><td>{{formatNumber(v.summary.activeDevices)}} · {{v.observedDays}} 天</td><td>{{formatNumber(v.summary.starts)}}</td>
            <td>{{ratio(v.summary.metrics.crash.deviceRate,true)}}</td><td>{{ratio(v.summary.metrics.anr.deviceRate,true)}}</td>
            <td><div class="version-actions" role="group" :aria-label="v.appVersion+' 对比角色'">
              <AppButton v-for="(label,k) in roles" :key="k" type="button"
                :aria-pressed="draft[k]===v.appVersion" @click="selectVersion(k,v.appVersion)">
                {{draft[k]===v.appVersion ? label+'版本' : '设为'+label}}
              </AppButton>
            </div></td>
          </tr></tbody>
        </table></div>
        <div class="line"><small>共 {{list.total}} 个版本 · 第 {{list.page}} 页</small>
          <AppButton :disabled="list.page<=1" @click="navigate({lp:String(list.page-1)})">上一页</AppButton>
          <AppButton :disabled="list.page>=500 || list.page*20>=list.total" @click="navigate({lp:String(list.page+1)})">下一页</AppButton>
          <span v-if="list.total===1 && !get('search')">仅一个版本，请扩大日期范围</span></div>
      </template>
      <p v-else-if="!warning">正在读取版本…</p>
    </section>
    <section class="panel">
      <div class="line">
        <strong>基准 · {{draft.base||'待选'}}</strong><AppButton @click="swap">⇄ 交换</AppButton><strong>目标 · {{draft.target||'待选'}}</strong>
        <label><input type="checkbox" v-model="draft.separate" @change="search"/> 分别选日期</label>
        <AppButton variant="primary" :disabled="!draft.base || !draft.target || draft.base===draft.target" @click="compare">{{pending?'开始对比':'刷新对比'}}</AppButton>
        <small>{{pending?'待应用 · 默认按版本码推荐':'已应用'}}</small>
      </div>
      <div v-if="draft.separate" class="line">基准 <input type="date" aria-label="基准开始" v-model="draft.bs"/>至<input type="date" aria-label="基准结束" v-model="draft.be"/>
        目标 <input type="date" aria-label="目标开始" v-model="draft.ts"/>至<input type="date" aria-label="目标结束" v-model="draft.te"/>
        <small>列表搜索近 30 天 · 双方须等长且不含今天</small></div>
      <p v-if="warning" role="alert">{{warning}}</p>
    </section>
    <template v-if="!pending">
      <p v-if="pairError" role="alert" class="panel">{{pairError}} <AppButton @click="comparison.retry">重试对比</AppButton></p>
      <section v-else-if="pair" class="panel">
        <div class="line"><h2>目标相对基准</h2><small>截至 {{time(pair.target.summary.to)}} · {{pair.partial?'今日未完结，分类暂定':'完整自然日'}}</small></div>
        <p v-for="(label,k) in roles" :key="k">{{label}} {{pair[k].appVersion}} · {{date(pair[k].summary.from)}} 至 {{date(pair[k].summary.to-1)}} · 版本码 {{pair[k].minCode || '—'}}{{pair[k].versionCodeCount>1?'–'+pair[k].maxCode+'（同名合并）':''}} · 前台观测 {{pair[k].observedDays}} / {{pair[k].days.length}} 天 · {{pair[k].buildCount}} 个构建
          <span v-if="!pair[k].observedDays">暂无前台观测</span></p>
        <div class="line"><AppButton v-for="(label,k) in modules" :key="k" :aria-pressed="moduleKey===k" @click="navigate({metric:k})">{{label}}</AppButton></div>
        <p v-if="pair.changes[moduleKey+'.warning']" class="notice notice-warning">有效设备不足、覆盖率偏低或覆盖差距过大，请审慎比较。</p>
        <p v-if="pair.target.summary.metrics[moduleKey].coverage.value!=null && pair.base.summary.metrics[moduleKey].coverage.value!=null && pair.target.summary.metrics[moduleKey].coverage.value! < pair.base.summary.metrics[moduleKey].coverage.value!" class="notice notice-warning">目标覆盖下降 ↓</p>
        <div class="scroll"><table><thead><tr><th>指标</th><th>基准</th><th>目标</th><th>绝对变化</th><th>相对变化</th></tr></thead>
          <tbody><tr v-for="row in rows" :key="row.label"><td>{{row.label}}</td><td>{{row.b}}</td><td>{{row.t}}</td><td class="delta-cell" :class="`delta-${row.tone}`">{{row.absolute}}</td><td class="delta-cell" :class="`delta-${row.tone}`">{{row.relative}}</td></tr></tbody></table></div>
        <div class="line"><h3>每日趋势</h3><span class="inline-select"><AppSelect aria-label="趋势指标" size="md" :model-value="rateKey" :options="trendRateOptions" @change="navigate({trend:String($event)})" /></span><small>按日序对齐 · 缺少分母时断线</small></div>
        <HealthTrend :labels="pair.base.days.map((d,i)=>date(d.from).slice(5)+(d.from===pair!.target.days[i].from?'':' / '+date(pair!.target.days[i].from).slice(5)))" :series="series" percent/>
      </section>
      <p v-else class="panel">正在加载对比…</p>
      <p v-if="issueError" role="alert" class="panel">
        {{issueError}}
        <AppButton @click="problems.retry">重试问题</AppButton>
        <AppButton v-if="get('tracking') && get('tracking')!=='all'" @click="filter('tracking','')">切回全部状态</AppButton>
      </p>
      <section v-else-if="issues && pair" class="panel">
        <div class="line"><h2>问题变化</h2><small>历史 {{date(issues.historyFrom)}} 至 {{time(issues.historyTo)}} · 计算于 {{time(issues.generatedAt)}} · 补传及还原后可能变化</small></div>
        <details><summary>判定规则与限制</summary>
          <p>双方有效设备 ≥ {{issues.rules.devices}}，覆盖 ≥ {{percent(issues.rules.coverage)}}，差距 ≤ {{issues.rules.coverageGap*100}} 个百分点，有事件时正式归组 ≥ {{percent(issues.rules.formal)}}。</p>
          <p>影响扩大要求目标至少 {{issues.rules.affected}} 台，净增 ≥ {{issues.rules.points}} 个百分点，相对增幅 ≥ {{percent(issues.rules.relative)}}。Native 仅按构建展示。疑似复现不代表曾经修复。</p>
        </details>
        <div class="line">
          <AppButton :aria-pressed="!get('category')" @click="filter('category','')">全部</AppButton>
          <AppButton v-for="(label,k) in categories" :key="k" :aria-pressed="get('category')===k" @click="filter('category',k)">{{label}} {{issues.counts[k]}}</AppButton>
          <AppButton :aria-pressed="get('category')==='regression'" @click="filter('category','regression')">回归 {{issues.counts.resurfaced+issues.counts.worsened}}</AppButton>
        </div>
        <div class="line">
          <span class="inline-select"><AppSelect aria-label="问题模块" size="md" :model-value="get('module')" :options="issueModuleOptions" @change="filter('module',String($event))" /></span>
          <span class="inline-select inline-select-wide"><AppSelect aria-label="处理状态" size="md" :model-value="get('tracking')==='all'?'':get('tracking')" :options="issueTrackingOptions" @change="filter('tracking',String($event))" /></span>
          <span class="inline-select"><AppSelect aria-label="问题排序" size="md" :model-value="get('is')" :options="issueSortOptions" @change="filter('is',String($event))" /></span>
          <AppButton @click="filter('io',get('io')==='asc'?'desc':'asc')">{{get('io')==='asc'?'升序 ↑':'降序 ↓'}}</AppButton>
        </div>
        <p v-if="issues.total>10000">仅支持前 500 页，请缩小范围或筛选分类。</p>
        <p v-if="issues.counts.uncomparable">共 {{issues.counts.uncomparable}} 组、{{issues.uncomparableEvents}} 次异常不可跨版本。Native、未还原或临时归组仅展示当前构建的影响，不参与跨版本判断。</p>
        <p v-if="issues.total && !issues.items.length && issues.page>1" class="notice">
          筛选结果已变化，当前页已无问题。<AppButton @click="navigate({ip:undefined})">回到第 1 页</AppButton>
        </p>
        <p v-else-if="!issues.total && get('tracking') && get('tracking')!=='all'">
          {{get('category')==='uncomparable'||get('module')==='native'?'不可跨版本问题没有处理状态，切回全部状态查看样本。':'没有符合处理状态的问题。'}}
          <AppButton @click="filter('tracking','')">全部状态</AppButton>
        </p>
        <p v-else-if="!issues.total">{{get('category')?'该分类暂无问题':'目标窗口没有相关异常'}}</p>
        <p v-else-if="!issues.counts.persistent && !issues.counts.worsened && !issues.counts.new_in_window && !issues.counts.resurfaced">暂无可自动判定的问题</p>
        <article v-for="i in issues.items" :key="i.module+i.target.eventId" class="issue-change-card">
          <div class="issue-row-head">
            <div class="issue-row-title">
              <AppBadge :tone="categoryBadgeTone(i.category)">{{categories[i.category]}}</AppBadge>
              <AppBadge>{{modules[i.module]}}</AppBadge>
              <strong class="issue-summary-text">{{i.summary||'未归组'}}</strong>
            </div>
            <div class="issue-row-metrics">
              <span class="issue-compare-pill">基准 {{i.category==='uncomparable'?'—':ratio(i.base.rate)}} → 目标 {{ratio(i.target.rate)}}</span>
              <small class="issue-last-seen">{{time(i.target.lastSeenAt)}} {{i.target.rate.numerator===1?'· 单设备':''}}</small>
            </div>
          </div>
          <div class="line tracking">
            <template v-if="i.category!=='uncomparable' && i.tracking.trackable">
              <span class="state" :class="i.tracking.status">{{statusLabels[i.tracking.status]}}</span>
              <FixVerificationBadge v-if="i.tracking.status==='RESOLVED'" :result="i.tracking.fixVerification" />
              <span v-if="i.tracking.assignee">{{i.tracking.assignee.displayName || '原负责人'}}
                <small v-if="!i.tracking.assignee.member">（已退出）</small>
                <small v-else-if="!i.tracking.assignee.active">（已禁用）</small>
              </span>
              <small v-else>未分配</small>
              <span v-if="fixedVersion(i.tracking)">修复版本 {{fixedVersion(i.tracking)}}</span>
              <RouterLink v-if="i.tracking.status==='RESOLVED' && i.tracking.fixVerification?.sample"
                :to="detail(i,'target',false,i.tracking.fixVerification.sample.eventId)">
                {{i.tracking.fixVerification.status==='REOCCURRED'?'查看再现样本':'查看待核实样本'}}
              </RouterLink>
              <RouterLink :to="detail(i,'target',true)">进入处理</RouterLink>
            </template>
            <template v-else>
              <small>不可跨版本跟踪</small>
              <RouterLink :to="detail(i,'target')">查看样本</RouterLink>
            </template>
          </div>
          <details><summary>查看依据 · {{i.reasons.map(r=>reasons[r]||r).join('、')}}</summary>
            <p>基准 {{date(pair.base.summary.from)}} 至 {{date(pair.base.summary.to-1)}} · 目标 {{date(pair.target.summary.from)}} 至 {{date(pair.target.summary.to-1)}}</p>
            <p class="basis-id-line"><span class="basis-meta-text">{{i.fingerprintVersion}} ·</span><TruncatedId :value="i.fingerprint" class="basis-id" /><span class="basis-meta-text">· {{signed(i.deltaPoints,' 个百分点')}} · 相对 {{percent(i.relativeChange)}}</span></p>
            <p>回看观测 {{i.historyDays}} 天 · 较早版本 {{i.olderCount}} / {{i.olderVersions}} 命中 · 最近 {{i.olderName}} {{time(i.lastOlder)}} · 基准最近 {{time(i.lastBase)}} · 目标最早 {{time(i.firstTarget)}}</p>
            <p v-if="!i.base.events && i.gapFrom<i.gapTo">基准观察间隔 {{date(i.gapFrom)}} 至 {{date(i.gapTo-1)}} · 有效 {{i.gd}} / {{i.ga}} 台</p>
            <div v-for="(label,k) in roles" :key="k" v-show="k==='target' || i.category!=='uncomparable'" class="line">
              <strong>{{label}} · {{pair[k].appVersion}}</strong>
              <span>{{i[k].events?time(i[k].firstSeenAt)+' 至 '+time(i[k].lastSeenAt):'窗口内未见'}}</span>
              <span>全量 {{i[k].events}} 次 / {{i[k].affected}} 台</span>
              <span>有效覆盖 {{i[k].rate.denominator}} / {{i[k].activeDevices}} 台</span>
              <span>模块正式归组 {{i[k].moduleEvents?percent(i[k].formalEvents/i[k].moduleEvents)+' · '+i[k].formalEvents+'/'+i[k].moduleEvents:'无事件'}}</span>
              <template v-if="i[k].eventId"><RouterLink class="sample-build-link" :to="detail(i,k)"><span>上报样本 ·</span><TruncatedId :focusable="false" :value="i[k].buildId" class="basis-build-id" /></RouterLink>
                <RouterLink v-if="i.category!=='uncomparable' && i.tracking.trackable && /^[0-9a-f]{64}$/.test(i.fingerprint)" :to="detail(i,k,true)">同组上报</RouterLink></template>
            </div><small>专项含未匹配观测的上报。样本过期或归组迁移后请返回刷新。</small>
          </details>
        </article>
        <div class="line">第 {{issues.page}} 页 · 共 {{issues.total}} 组
          <AppButton :disabled="issues.page<=1" @click="navigate({ip:String(issues.page-1)})">上一页</AppButton>
          <AppButton :disabled="issues.page>=500 || issues.page*20>=issues.total" @click="navigate({ip:String(issues.page+1)})">下一页</AppButton>
        </div>
      </section>
      <p v-else-if="pair" class="panel">正在核对历史问题…</p>
    </template>
  </AppLayout>
</template>

<style scoped>
.panel{padding:var(--space-20);margin-bottom:var(--space-16);min-width:0;overflow-wrap:break-word}
.line{display:flex;flex-wrap:wrap;align-items:center;gap:var(--space-10);margin:var(--space-10) 0}
.tracking a{font-weight:600}.tracking a:first-of-type{margin-left:auto}
.state{font-size:var(--font-size-12);font-weight:600;color:var(--warning);background:var(--warning-soft);border:1px solid var(--warning-border);padding:var(--space-2) var(--space-8);border-radius:var(--radius-5)}
.IN_PROGRESS{color:var(--primary);background:var(--primary-soft);border-color:var(--primary-border)}
.RESOLVED{color:var(--success);background:var(--success-soft);border-color:var(--success-border)}
.IGNORED{color:var(--muted-strong);background:var(--surface-muted);border-color:var(--line)}
.scroll{overflow:auto}
table{width:100%;border-collapse:collapse;text-align:left;white-space:nowrap;font-variant-numeric:tabular-nums}
th,td{padding:var(--space-10) var(--space-12);border-bottom:1px solid var(--line)}
th{background:var(--surface-soft);color:var(--muted-strong);font-size:var(--font-size-12);font-weight:600}
td.sub{padding:var(--space-10) var(--space-14);font-size:var(--font-size-12-5);background:var(--surface-soft)}
.version-cell-main{display:flex;align-items:baseline;gap:var(--space-4)}
.version-inline-details{margin-top:var(--space-3);font-size:var(--font-size-11-5);color:var(--muted)}
.version-inline-details summary{color:var(--muted);font-weight:500}
.version-inline-details summary:hover{color:var(--primary)}
.version-coverage-grid{display:grid;grid-template-columns:1fr;gap:var(--space-4);margin-top:var(--space-6);padding:var(--space-8) var(--space-10);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface-soft);white-space:normal}
.version-coverage-grid p{margin:0;color:var(--muted-strong);font-size:var(--font-size-12)}
.delta-cell{font-weight:600;font-variant-numeric:tabular-nums}
.delta-danger{color:var(--danger)}
.delta-success{color:var(--success)}
.delta-neutral{color:var(--muted-strong)}
input:not([type=checkbox]){height:var(--control-md);padding:var(--space-7) var(--space-10);border:1px solid var(--line-strong);border-radius:var(--radius-sm);background-color:var(--surface);color:inherit;line-height:var(--leading-20px)}
.inline-select{display:inline-flex;min-width:132px}
.inline-select-wide{min-width:196px}
.version-actions{display:flex;align-items:center;gap:var(--space-8)}
.version-actions .button{padding-inline:10px}
.version-detail-toggle{font-size:var(--font-size-12)}
button[aria-pressed=true]{background:var(--primary-soft);color:var(--primary);border-color:var(--version-selected)}
small,.sub{color:var(--muted)}
summary,a{cursor:pointer;color:var(--primary)}
article{padding:var(--space-12) 0;border-bottom:1px solid var(--line)}
.issue-row-head{display:grid;grid-template-columns:minmax(0,1fr) auto;align-items:start;gap:var(--space-12) var(--space-18);margin-bottom:var(--space-8)}
.issue-row-title{display:flex;align-items:center;flex-wrap:wrap;gap:var(--space-6) var(--space-8);min-width:0}
.issue-summary-text{color:var(--text-strong);font-size:var(--font-size-13-5);overflow-wrap:break-word}
.issue-row-metrics{display:flex;flex-direction:column;align-items:flex-end;gap:var(--space-3);flex-shrink:0;text-align:right;font-variant-numeric:tabular-nums}
.issue-compare-pill{padding:var(--space-3) var(--space-9);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface-soft);color:var(--text-strong);font-size:var(--font-size-12);font-weight:600;white-space:nowrap}
.issue-last-seen{font-size:var(--font-size-11-5);color:var(--muted);white-space:nowrap}
.notice,[role=alert]{color:var(--warning)}
.basis-id-line{display:flex;flex-wrap:wrap;align-items:center;gap:var(--space-6);min-width:0}
.basis-meta-text{flex-shrink:0}
.basis-id{flex:0 1 auto;min-width:0;max-width:320px;font-size:var(--font-size-12)}
.sample-build-link{display:inline-flex;align-items:center;gap:var(--space-4);min-width:0;max-width:260px}
.sample-build-link>span{flex-shrink:0}
.basis-build-id{flex:0 1 auto;min-width:0;font-size:var(--font-size-12)}
h2,h3{margin:0;font-size:var(--font-size-16)}
@media(max-width:960px){.issue-row-head{grid-template-columns:1fr}.issue-row-metrics{align-items:flex-start;text-align:left}.version-coverage-grid{grid-template-columns:1fr}}
</style>
