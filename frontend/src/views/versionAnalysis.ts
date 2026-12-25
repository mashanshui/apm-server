import type { IssueAssignee, IssueStatus, IssueTracking } from '../types/issueTracking'
import { ref, shallowRef, onBeforeUnmount } from 'vue'
import { errorMessage, requestJson } from '../api/http'

/** 自然日长度。 */
export const day = 86400000
/** 显示上海日期。 */
export function date(ms: number) { return new Date(ms + 28800000).toISOString().slice(0,10) }
/** 上海日界。 */
export function midnight(value: string) { return Date.parse(value+'T00:00:00+08:00') }
/** 精确到分钟的发生时间。 */
export function time(ms: number) { return ms ? new Date(ms+28800000).toISOString().slice(0,16).replace('T',' ') : '未见' }
/** 保留空分母。 */
export function percent(n: number|null) { return n==null ? '—' : (n*100).toFixed(2)+'%' }
/** 模块名称。 */
export const modules = { crash:'综合 Crash', jvm:'JVM', native:'Native', anr:'ANR' }
/** 模块选择。 */
export type Module = keyof typeof modules
/** 分类标签。 */
export const categories = {new_in_window:'窗口内新增', resurfaced:'疑似复现', worsened:'影响扩大', persistent:'持续', insufficient:'证据不足', uncomparable:'不可跨版本'}
/** 分类依据。 */
export const reasons:Record<string,string> = {
  SAMPLE:'有效设备不足', COVERAGE:'覆盖率偏低', COVERAGE_GAP:'覆盖差距过大', GROUPING:'正式归组不足',
  UNMATCHED:'仅全量命中', ORDER:'版本顺序不明、跳版或日期逆序', TARGET_EARLIER:'目标版更早已出现',
  BASE_EARLIER:'基准版窗口外已出现', MASKED:'基准存在未归组事件', LATE_HISTORY:'旧版命中时间过晚',
  INTERVAL:'完整观察间隔不足', HISTORY_GAP:'较早版本观测或归组缺失',
  new_in_window:'可查低版本未见该组，基准观察充分',resurfaced:'较早版本出现，基准观察期未见',
  worsened:'人数、净增和相对增幅均达标',persistent:'两侧出现，未达到扩大门槛',uncomparable:'构建级或未正式归组'
}
/** 发生率。 */
export type Rate = { status:'ok'|'no_data'|'denominator_insufficient', numerator:number, denominator:number, value:number|null }
/** 单日或整段统计。 */
export type Bucket = {
  /** 发生区间。 */ from:number, to:number
  /** 主进程计数。 */ activeDevices:number, starts:number, startedDevices:number
  /** 模块口径。 */ metrics: Record<Module,{deviceRate:Rate,startRate:Rate,coverage:Rate,events:number,matchedEvents:number,unmatchedEvents:number}>
}
/** 名称合并的版本。 */
export type Version = {
  /** 构建范围。 */ appVersion:string,minCode:string,maxCode:string,versionCodeCount:number,buildCount:number
  /** 样本。 */ observedDays:number,summary:Bucket,crashFree:Rate
}
/** 分页结果。 */
export type Page<T> = {items:T[],page:number,total:number,generatedAt:number}
/** 差异。 */
export type Delta = { absolute:number|null,relative:number|null,reason:string }
/** 双方序列。 */
export type Pair = Record<'base'|'target',Version & {days:Bucket[]}> & {partial:boolean,generatedAt:number,changes:Record<string,Delta|boolean>}
/** 样本及影响。 */
type Impact = {
  /** 代表上报。 */ eventId:string,buildId:string,firstSeenAt:number,lastSeenAt:number
  /** 问题规模。 */ affected:number,events:number,rate:Rate,activeDevices:number,formalEvents:number,moduleEvents:number
}
/** 处理状态与分类独立展示。 */
export const statusLabels: Record<IssueStatus,string> = { OPEN:'待处理', IN_PROGRESS:'处理中', RESOLVED:'已解决', IGNORED:'已忽略' }
/** 摘要沿用详情字段，不携带备注和历史。 */
type Tracking = {trackable:false} | ({trackable:true; assignee:IssueAssignee|null} & Pick<IssueTracking,
  'fixVerification'|'tracked'|'status'|'fixedAppVersion'|'fixedVersionCode'|'fixedBuildId'|'resolvedAt'|'updatedAt'>)
/** 当前问题的修复锚点，可仅填写版本码。 */
export function fixedVersion(state: Tracking) {
  if (!state.trackable) return ''
  return [state.fixedAppVersion, state.fixedVersionCode == null ? null : '版本码 '+state.fixedVersionCode,
    state.fixedBuildId].filter(Boolean).join(' · ')
}
/** 单组结论。 */
export type Issue = {
  /** 当前应用的跟踪摘要。 */ tracking:Tracking
  /** 当前归组。 */ module:Module,category:keyof typeof categories,summary:string,fingerprint:string,fingerprintVersion:string
  /** 影响。 */ base:Impact,target:Impact,deltaPoints:number|null,relativeChange:number|null
  /** 历史证据。 */ reasons:string[],firstTarget:number,lastBase:number,lastOlder:number,olderName:string,olderCount:number,olderVersions:number,historyDays:number
  /** 间隔。 */ gapFrom:number,gapTo:number,ga:number,gd:number
}
/** 问题统计。 */
export type Issues = Page<Issue> & {uncomparableEvents:number,counts:Record<keyof typeof categories,number>,historyFrom:number,historyTo:number,rules:Record<string,number>}

/** 每块面板有独立的取消、重试和响应身份校验。 */
export function usePanel<T>(stage:string) {
  /** 上次成功结果。 */
  const data=shallowRef<T>()
  /** 当前错误提示。 */
  const error=ref('')
  /** 请求身份。 */
  let current:AbortController|undefined
  /** 冻结地址。 */
  let url=''
  /** 离开时清理。 */
  function clear() {
    current?.abort()
    current=undefined
    data.value=undefined
    error.value=''
    url=''
  }
  /** 地址不变时翻页不会再次请求其他面板。 */
  async function load(next:string,force=false) {
    if (!force && url===next) return
    clear()
    url=next
    /** 当前请求。 */
    const task=current=new AbortController()
    try {
      /** 完整响应。 */
      const result=await requestJson<T>(next,{signal:task.signal})
      if (current!==task) return
      data.value=result
      console.info('版本分析加载成功',stage)
    } catch(e) {
      if (current!==task) return
      error.value=errorMessage(e)
      console.warn('版本分析加载失败',stage)
    }
  }
  onBeforeUnmount(clear)
  return {data,error,load,clear,retry:()=>load(url,true)}
}
