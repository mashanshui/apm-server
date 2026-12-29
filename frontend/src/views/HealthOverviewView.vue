<script setup lang="ts">
import AppButton from '../components/common/AppButton.vue'
/** 可独立关闭版本分析入口。 */
const versionsEnabled = import.meta.env.VITE_VERSION_ANALYSIS !== 'false'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { isNavigationFailure, NavigationFailureType, useRoute, useRouter } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import HealthTrend from '../components/HealthTrend.vue'
import StatCard from '../components/StatCard.vue'
import TimeRangeBar from '../components/TimeRangeBar.vue'
import { errorMessage, requestJson } from '../api/http'
import { formatNumber } from '../utils/format'

/** 比例原始计数。 */
interface Rate {
  /** 分子。 */ numerator: number
  /** 分母。 */ denominator: number
  /** 有效比例。 */ value: number | null
  /** 缺失原因。 */ status: string
}
/** 页面模块顺序。 */
const modules = { crash:'综合 Crash', jvm:'JVM Crash', native:'Native Crash', anr:'ANR' }
/** 汇总和单日复用相同字段。 */
interface Bucket {
  /** 起点。 */ from: number
  /** 活跃安装数。 */ activeDevices: number
  /** 主进程启动。 */ starts: number
  /** 启动设备。 */ startedDevices: number
  /** 监控项。 */ metrics: Record<keyof typeof modules, {
    /** 设备率。 */ deviceRate: Rate
    /** 启动率。 */ startRate: Rate
    /** 覆盖率。 */ coverage: Rate
    /** 全部异常。 */ events: number
    /** 未匹配。 */ unmatchedEvents: number
    /** 状态分布。 */ states: Record<string, number>
  }>
}
/** 专项路由。 */
const links = { 'crash-overview':'崩溃', 'anr-list':'ANR', 'jank-overview':'卡顿', 'memory-metrics':'内存' }
/** 页面路由。 */
const route = useRoute()
/** 跳转入口。 */
const router = useRouter()
/** 当前应用。 */
const appId = computed(() => String(route.params.appId))
/** 每日毫秒。 */
const day = 86400000
/** 上海自然日。 */
function date(ms: number) { return new Date(ms + 28800000).toISOString().slice(0,10) }
/** 上海零点。 */
function midnight(value: string) { return Date.parse(value + 'T00:00:00+08:00') }
/** 排除无效日期及浏览器自动进位的日期。 */
function validDay(value: string) {
  // 转回上海日期必须与原始参数完全一致。
  const time = midnight(value)
  return /^\d{4}-\d{2}-\d{2}$/.test(value) && Number.isFinite(time) && date(time) === value
}
/** 初始窗口。 */
const start = ref(''), end = ref(''), version = ref('')
/** 已提交的数据。 */
interface Overview {
  /** 全区间汇总。 */ summary: Bucket
  /** 时间桶。 */ days: Bucket[]
  /** 开始。 */ from: number
  /** 结束。 */ to: number
}
/** 当前响应。 */
const result = ref<Overview>()
/** 卡片快照。 */
const summary = computed(() => result.value?.summary)
/** 日期序列。 */
const days = computed(() => result.value?.days ?? [])
/** 短日期。 */
const labels = computed(() => days.value.map(d => date(d.from).slice(5)))
/** 当前失败说明。 */
const error = ref('')
/** 取消旧请求，避免应用间串数据。 */
let current: AbortController | undefined
/** 百分比展示。 */
function percent(v: number | null) { return v === null ? '—' : (v * 100).toFixed(2) + '%' }
/** 趋势保留空值。 */
function trend(rate: Rate) { return rate.value === null ? null : +(rate.value * 100).toFixed(3) }
/** 可核对计数。 */
function caption(rate: Rate) {
  return rate.status === 'no_data' ? '暂无数据' : rate.denominator ? rate.numerator + ' / ' + rate.denominator : '有效分母不足'
}
/** 应用总览按北京时间自然日提供的快捷预设。 */
const healthPresets = [
  { key: '1', label: '今天', hours: 24 },
  { key: '7', label: '近 7 天', hours: 24 * 7 },
  { key: '30', label: '近 30 天', hours: 24 * 30 },
]
/** 当前日期范围匹配的快捷预设键。 */
const activePreset = computed<string | null>(() => {
  const today = date(Date.now())
  if (end.value !== today) return null
  if (start.value === today) return '1'
  if (start.value === date(Date.now() - 6 * day)) return '7'
  if (start.value === date(Date.now() - 29 * day)) return '30'
  return null
})
/** 刷新或提交筛选。 */
function apply(span?: number) {
  if (span) { start.value = date(Date.now() - (span-1)*day); end.value = date(Date.now()) }
  if (!start.value || !end.value || start.value > end.value) { error.value = '请检查起止日期'; return }
  void router.replace({query:{start:start.value,end:end.value,appVersion:version.value.trim() || undefined}})
    .then(failure => { if (isNavigationFailure(failure, NavigationFailureType.duplicated)) void load() })
}
/** 单次请求同时读取卡片和趋势。 */
async function load() {
  current?.abort()
  // 每个请求拥有独立身份。
  const task = current = new AbortController()
  result.value = undefined
  error.value = ''
  start.value = String(route.query.start || date(Date.now()-6*day))
  end.value = String(route.query.end || date(Date.now()))
  version.value = String(route.query.appVersion || '')
  if (!validDay(start.value) || !validDay(end.value) || start.value > end.value ||
      start.value < date(Date.now()-29*day) || end.value > date(Date.now())) {
    error.value = '请检查查询日期'
    return
  }
  // 当日截到当前时间。
  const query = new URLSearchParams({from:String(midnight(start.value)),to:String(Math.min(Date.now(),midnight(end.value)+day))})
  if (version.value) query.set('appVersion',version.value)
  try {
    // 成功后一次替换。
    const data = await requestJson<Overview>('/api/v1/apps/'+encodeURIComponent(appId.value)+'/health-overview?'+query,{signal:task.signal})
    if (task !== current || task.signal.aborted) return
    result.value = data
    console.info('[总览] 加载完成')
  } catch (cause) {
    if (!task.signal.aborted) { error.value = errorMessage(cause); console.warn('[总览] 请求失败') }
  }
}
/** 对比入口沿用已提交筛选，避免把尚未查询的输入当作总览结果。 */
const versionQuery = computed(() => {
  /** 只继承已校验的上海日期。 */
  const first = String(route.query.start || date(Date.now()-6*day))
  /** 完整日期的右端按页面约定包含当日。 */
  const last = String(route.query.end || date(Date.now()))
  /** 错误或过期的日期交给版本页使用默认范围。 */
  const valid = validDay(first) && validDay(last) && first<=last && first>=date(Date.now()-29*day) && last<=date(Date.now())
  return {start:valid ? first : undefined,end:valid ? last : undefined,target:route.query.appVersion || undefined}
})
/** 下钻使用已查询窗口。 */
const drill = computed(() => result.value ? {from:new Date(result.value.from).toISOString(),to:new Date(result.value.to).toISOString(),
  appVersion:route.query.appVersion || undefined} : {})
watch(() => route.fullPath, () => { if (route.name === 'health-overview') void load() }, {immediate:true})
onBeforeUnmount(() => current?.abort())
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header"><div><h1>应用总览</h1><p class="subtitle">北京时间 · 安装设备去重 · 当日数据仍在更新</p></div>
      <RouterLink v-if="versionsEnabled" class="button" :to="{name:'versions',params:{appId},query:versionQuery}">版本对比</RouterLink>
    </header>
    <form class="panel controls" @submit.prevent="apply()">
      <TimeRangeBar
        :presets="healthPresets"
        :active-preset="activePreset"
        aria-label="应用总览快捷日期"
        @select="apply(Number($event.key))"
      />
      <input v-model="start" type="date" aria-label="开始日期" :min="date(Date.now()-29*day)" :max="date(Date.now())" required />
      至 <input v-model="end" type="date" aria-label="结束日期" :min="start" :max="date(Date.now())" required />
      <input v-model="version" aria-label="应用版本" placeholder="全部版本" maxlength="128" />
      <AppButton variant="primary" type="submit">查询 / 刷新</AppButton>
    </form>
    <p v-if="error" class="panel" role="alert">{{ error }} <AppButton @click="load">重试</AppButton></p>
    <template v-else-if="summary">
      <p v-if="!summary.activeDevices" class="panel notice">暂无前台观测。请检查 SDK 接入与采集授权，后台启动和未匹配异常仍单独计数。</p>
      <div class="cards">
        <StatCard label="活跃设备" :value="formatNumber(summary.activeDevices)" footnote="区间内至少一次进入前台" />
        <StatCard label="主进程启动" :value="formatNumber(summary.starts)" :footnote="formatNumber(summary.startedDevices) + ' 台启动设备 · 含后台拉起'" />
        <StatCard
          v-for="m in (['crash','anr'] as const)"
          :key="m"
          :label="modules[m]+' 设备率'"
          :value="percent(summary.metrics[m].deviceRate.value)"
          :footnote="caption(summary.metrics[m].deviceRate)+' · 有效活跃设备'"
          :tone="m === 'crash' ? 'danger' : 'warning'"
        />
      </div>
      <div class="plots">
        <section class="panel"><h2>每日活跃与启动</h2>
          <p v-if="!summary.activeDevices && !summary.starts" class="missing">暂无启动或前台观测</p>
          <HealthTrend v-else :labels="labels" :series="[{name:'DAU',data:days.map(d => d.metrics.crash.coverage.status === 'no_data' ? null : d.activeDevices)},{name:'启动次数',data:days.map(d=>d.metrics.crash.coverage.status === 'no_data' ? null : d.starts)}]"/>
        </section>
        <section class="panel"><h2>活跃设备当日发生率</h2>
          <p v-if="!summary.metrics.crash.deviceRate.denominator && !summary.metrics.anr.deviceRate.denominator" class="missing">
            暂无可计算的发生率，请查看下方监控覆盖情况
          </p>
          <HealthTrend v-else percent :labels="labels" :series="[{name:'综合 Crash',data:days.map(d=>trend(d.metrics.crash.deviceRate))},{name:'ANR',data:days.map(d=>trend(d.metrics.anr.deviceRate))}]"/>
        </section>
      </div>
      <section class="panel coverage"><h2>监控覆盖与稳定性</h2>
        <p>综合 Crash 要求 JVM 和 Native 均生效。无崩溃活跃设备率 {{ percent(summary.metrics.crash.deviceRate.value === null ? null : 1-summary.metrics.crash.deviceRate.value) }}</p>
        <table><thead><tr><th>监控项</th><th>有效设备</th><th>覆盖率</th><th>设备发生率</th><th>启动发生率</th><th>全部异常</th><th>未匹配活跃</th></tr></thead>
          <tbody><tr v-for="(label,m) in modules" :key="m"><td>{{label}}</td>
            <td :title="'关闭 '+summary.metrics[m].states.disabled+' · 未采样 '+summary.metrics[m].states.sampled_out+' · 初始化失败 '+summary.metrics[m].states.failed">{{summary.metrics[m].coverage.numerator.toLocaleString()}}</td>
            <td v-for="key in (['coverage','deviceRate','startRate'] as const)" :key="key">{{ percent(summary.metrics[m][key].value) }}<small>{{caption(summary.metrics[m][key])}}</small></td>
            <td>{{ formatNumber(summary.metrics[m].events) }}</td><td>{{ formatNumber(summary.metrics[m].unmatchedEvents) }}</td></tr></tbody>
        </table>
        <p>仅统计同日同主进程观测后的异常，含随后转入后台的异常。跨日不重复计启动，临近午夜启动的观察时间较短。</p>
      </section>
      <nav class="panel controls">专项分析 · 全量事件
        <RouterLink v-for="(label,name) in links" :key="name" :to="{name,params:{appId},query:name === 'anr-list' ? drill : {...drill, interval:'day'}}">{{label}} →</RouterLink>
      </nav>
    </template>
    <p v-else role="status">正在加载应用总览…</p>
  </AppLayout>
</template>
<style scoped>
.controls,.cards,.plots,.coverage,.notice{margin-bottom:var(--space-16)}
.controls{display:flex;align-items:center;flex-wrap:wrap;gap:var(--space-10);padding:var(--space-14) var(--space-18)}
.controls a{margin-left:var(--space-14);color:var(--primary)}
.controls input{height:var(--control-md);border:1px solid var(--line-strong);border-radius:var(--radius-sm);padding:0 var(--space-10);width:148px;color:inherit}
.cards,.plots{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:var(--space-14)}
.plots{grid-template-columns:repeat(2,minmax(0,1fr))}
.plots section,.coverage,.notice{padding:var(--space-18);overflow:auto}
.missing{height:232px;margin:0;display:grid;place-items:center;color:var(--muted);font-size:var(--font-size-14)}
h2{font-size:var(--font-size-16);margin:0 0 var(--space-10)}
.coverage p,small,.notice{color:var(--muted-strong);font-size:var(--font-size-13)}
table{width:100%;border-collapse:collapse;font-variant-numeric:tabular-nums}
td,th{padding:var(--space-10);text-align:right;border-bottom:1px solid var(--line)}
td:first-child,th:first-child{text-align:left;font-weight:600}
small{display:block;font-size:var(--font-size-11);margin-top:var(--space-4)}
@media(max-width:1150px){.cards{grid-template-columns:repeat(2,minmax(0,1fr))}.plots{grid-template-columns:1fr}}
</style>
