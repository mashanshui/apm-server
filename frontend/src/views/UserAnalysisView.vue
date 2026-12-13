<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'
import { errorMessage, requestJson } from '../api/http'
import { takeTarget } from '../api/userAnalysis'

/** 固定顺序也是默认选择的前六类。 */
const labels = { app_start: '应用启动', java_crash: 'Java Crash', native_crash: 'Native Crash',
  anr: 'ANR', jank: '卡顿', memory_leak: '内存泄漏', fps: 'FPS', suspension: '前台挂起汇总', memory_peak: '内存峰值' }
/** 已有事件详情路由。 */
const links: Record<string, string> = { java_crash: 'crash-event-detail', native_crash: 'crash-event-detail',
  anr: 'anr-event-detail', jank: 'jank-event-detail', memory_leak: 'memory-leak-report-detail' }
/** 单条查询摘要。 */
interface Item {
  /** 事件标识。 */ eventId: string
  /** 监控类型。 */ type: keyof typeof labels
  /** 设备摘要。 */ deviceId: string
  /** 启动身份。 */ sessionId: string
  /** 进程身份。 */ processId: string
  /** 事件时间。 */ occurredAt: number
  /** 接收时间。 */ receivedAt: number
  /** 摘要信息。 */ summary: string
  /** 版本。 */ appVersion: string
  /** 机型。 */ deviceModel: string
}
/** 当前应用。 */
const route = useRoute()
/** 路由应用边界。 */
const appId = computed(() => String(route.params.appId))
/** 日期窗口。 */
const day = 86400000
/** 按本地时区展示输入值。 */
function local(ms: number) {
  return new Date(ms - new Date(ms).getTimezoneOffset() * 60000).toISOString().slice(0, 19)
}
/** 生成新的默认查询。 */
function defaults() {
  /** 对齐秒边界，包含当前秒。 */
  const end = Math.floor(Date.now() / 1000) * 1000 + 1000
  return { from: local(end - 7 * day), to: local(end), timeField: 'receivedAt',
    deviceId: '', sessionId: '', processId: '', types: Object.keys(labels).slice(0, 6) }
}
/** 编辑中的筛选。 */
const form = ref(defaults())
/** 已提交筛选。 */
let submitted = defaults()
/** 当前标签。 */
const timeline = ref(false)
/** 结果。 */
const rows = ref<Item[]>([])
/** 续页标识。 */
const cursor = ref<string | null>(null)
/** 请求状态。 */
const loading = ref(false)
/** 提示文案。 */
const notice = ref('')
/** 取消迟到请求。 */
let active: AbortController | undefined
/** 分组保留查询原有顺序。 */
const groups = computed(() => {
  /** 设备和启动的组合键。 */
  const map = new Map<string, Item[]>()
  for (const row of rows.value) {
    /** 使用数组编码避免标识分隔符冲突。 */
    const key = JSON.stringify([row.deviceId, row.sessionId])
    if (!map.has(key)) map.set(key, [])
    map.get(key)!.push(row)
  }
  return map
})
/** 加载新查询或使用相同筛选继续。 */
async function load(more = false) {
  active?.abort()
  loading.value = false
  notice.value = ''
  if (!more) {
    rows.value = []
    cursor.value = null
    submitted = { ...form.value, types: [...form.value.types] }
  }
  if (timeline.value && ![submitted.deviceId, submitted.sessionId, submitted.processId].some(id => id.trim())) {
    notice.value = '请输入设备 ID、启动 ID 或进程启动 ID，查看事件时间线。'
    return
  }
  /** 转换本地时间。 */
  const from = Date.parse(submitted.from)
  /** 右边界不包含在窗口中。 */
  const to = Date.parse(submitted.to)
  if (!(to > from && to - from <= 31 * day) || !submitted.types.length) {
    notice.value = '请选择至少一种监控类型和不超过 31 天的有效时间范围。'
    return
  }
  /** 本次请求独立持有取消信号。 */
  const controller = new AbortController()
  active = controller
  loading.value = true
  try {
    /** 返回当前批次。 */
    const page = await requestJson<{ items: Item[], nextCursor: string | null }>(
      '/api/v1/apps/' + encodeURIComponent(appId.value) + '/user-analysis/query', {
        method: 'POST', signal: controller.signal,
        body: JSON.stringify({ ...submitted, from, to, view: timeline.value ? 'timeline' : 'list', cursor: cursor.value }),
      })
    if (controller.signal.aborted) return
    rows.value.push(...page.items)
    cursor.value = page.nextCursor
    console.info('[用户分析] 查询成功', page.items.length)
  } catch (error) {
    if (!controller.signal.aborted) {
      notice.value = errorMessage(error)
      console.warn('[用户分析] 查询失败')
    }
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}
/** 切换标签时清空旧游标。 */
function selectTab(value: boolean) {
  timeline.value = value
  void load()
}
/** 初始化或重置，跳转时只使用点击的字段。 */
function reset() {
  form.value = defaults()
  /** 同一应用的一次性预填。 */
  const target = takeTarget(appId.value)
  if (target) {
    /** 发生时刻前后各一天。 */
    const anchor = Date.parse(target.occurredAt)
    form.value[target.field] = target.value
    form.value.timeField = 'occurredAt'
    form.value.from = local(anchor - day)
    form.value.to = local(anchor + day)
  }
  selectTab(!!target)
}
watch(appId, reset, { immediate: true })
onBeforeUnmount(() => active?.abort())
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header"><h1>用户分析</h1></header>
    <form class="panel ua-form" @submit.prevent="load()">
      <label>开始时间<input v-model="form.from" type="datetime-local" step="1" required></label>
      <label>结束时间（不含）<input v-model="form.to" type="datetime-local" step="1" required></label>
      <label>时间类型<select v-model="form.timeField"><option value="receivedAt">上报时间</option><option value="occurredAt">发生时间</option></select></label>
      <details class="types"><summary>监控类型 · 已选 {{ form.types.length }}/9</summary>
        <div><label v-for="(title,key) in labels" :key="key"><input type="checkbox" v-model="form.types" :value="key">{{ title }}</label></div>
      </details>
      <label class="device">设备 ID<input v-model.trim="form.deviceId" placeholder="请输入 64 位十六进制摘要" pattern="[0-9a-fA-F]{64}"></label>
      <label>启动 ID<input v-model.trim="form.sessionId" placeholder="精确匹配"></label>
      <label>进程启动 ID<input v-model.trim="form.processId" placeholder="精确匹配"></label>
      <footer><button class="button" type="button" @click="reset">重置</button><button class="button button-primary" :disabled="loading">查询</button></footer>
    </form>
    <section class="panel ua-results">
      <nav><button :aria-pressed="!timeline" @click="selectTab(false)">列表</button>
        <button :aria-pressed="timeline" @click="selectTab(true)">时间线</button></nav>
      <p v-if="notice" role="alert">{{ notice }}</p>
      <p v-else-if="!loading && !rows.length" class="empty">暂无数据</p>
      <table v-if="rows.length && !timeline">
        <thead><tr><th>发生时间</th><th>上报时间</th><th>监控类型</th><th>事件摘要</th><th>应用版本</th><th>设备型号</th><th>操作</th></tr></thead>
        <tbody><tr v-for="row in rows" :key="row.type + row.eventId">
          <td>{{ local(row.occurredAt).replace('T',' ') }}</td><td>{{ local(row.receivedAt).replace('T',' ') }}</td>
          <td>{{ labels[row.type] }}</td><td>{{ row.summary || '—' }}</td><td>{{ row.appVersion || '—' }}</td><td>{{ row.deviceModel || '—' }}</td>
          <td><RouterLink v-if="links[row.type]" :to="{ name: links[row.type], params: { appId, eventId: row.eventId } }">详情</RouterLink><span v-else>—</span></td>
        </tr></tbody>
      </table>
      <template v-if="timeline">
        <details v-for="[key,events] in groups" :key="key" open class="run">
          <summary>设备 {{ events[0]?.deviceId || '未知' }} · 启动 {{ events[0]?.sessionId || '未知' }}</summary>
          <article v-for="row in events" :key="row.type + row.eventId">
            <time>{{ local(row.occurredAt).replace('T',' ') }}</time><strong>{{ labels[row.type] }}</strong>
            <span>{{ row.summary || '—' }}<small>进程 {{ row.processId || '未知' }}</small></span>
            <RouterLink v-if="links[row.type]" :to="{ name: links[row.type], params: { appId, eventId: row.eventId } }">详情</RouterLink>
          </article>
        </details>
      </template>
      <p v-if="loading" role="status">正在查询…</p>
      <button v-else-if="cursor" class="button" @click="load(true)">加载更多</button>
    </section>
  </AppLayout>
</template>

<style scoped>
.ua-form,.ua-results { padding: 22px; margin-bottom: 20px; }
.ua-form { display:grid; grid-template-columns:repeat(2,minmax(220px,1.2fr)) minmax(135px,.8fr) minmax(170px,1fr); gap:18px 16px; align-items:end; overflow:visible }
.ua-form .device { grid-column:span 2 }
.ua-form>label { display:grid; gap:8px; min-width:0; font-size:13px; font-weight:500 }
.ua-form input:not([type=checkbox]),.ua-form select,.types summary { width:100%; min-width:0; height:38px; padding:8px; border:1px solid #dce3ed; border-radius:6px; background:#f7f9fc; font:14px system-ui; color:#22334d }
summary { cursor:pointer }
.types { position:relative }
.types>div { position:absolute; top:42px; right:0; z-index:4; background:white; padding:14px; display:grid; gap:10px; width:210px; box-shadow:0 4px 24px #13284724; border-radius:8px }
.types label,footer,nav { display:flex; gap:10px; align-items:center }
footer { grid-column:1/-1; justify-content:flex-end }
nav { border-bottom:1px solid #e4e9f1; margin-bottom:16px; gap:24px }
nav button { font-size:16px; cursor:pointer; color:#5a6980; background:none; border:0; border-bottom:3px solid transparent; padding:0 0 14px }
nav button[aria-pressed=true] { color:#1559bf; border-color:currentColor; font-weight:600 }
table { width:100%; table-layout:fixed }
td,th { overflow-wrap:anywhere; white-space:normal; text-align:left; padding:12px 8px }
th:nth-child(4) { width:24% }
th:last-child { width:64px }
.run { padding:14px 0; border-bottom:1px solid #e4e9f1; overflow-wrap:anywhere; font-size:13px }
article { display:grid; grid-template-columns:160px 120px 1fr 52px; gap:12px; margin-left:6px; padding:18px 16px; border-left:2px solid #dbe7fb; position:relative }
article:before { content:''; width:10px; height:10px; border-radius:50%; background:#246ae0; position:absolute; left:-6px; top:22px }
small { display:block; margin-top:6px; color:#64748b }
.empty { text-align:center; padding:70px; color:#64748b }
</style>
