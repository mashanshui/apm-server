<script setup lang="ts">
import AppButton from '../components/common/AppButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useLocalRange } from '../utils/localRange'
import CopyableValue from '../components/CopyableValue.vue'
import TruncatedId from '../components/TruncatedId.vue'
import AppLayout from '../components/AppLayout.vue'
import AppSelect from '../components/AppSelect.vue'
import { ApiError, errorMessage, requestJson } from '../api/http'
import { isAnrJankTarget, isMemoryTarget, takeTarget, type AnrJankTarget, type MemoryTarget } from '../api/userAnalysis'

/** 筛选时间字段选项。 */
const timeFieldOptions = [
  { value: 'receivedAt', label: '接收时间' },
  { value: 'occurredAt', label: '发生时间' },
]

/** 固定顺序也是默认选择的前六类。 */
const labels = { app_start: '应用启动', java_crash: 'Java Crash', native_crash: 'Native Crash',
  anr: 'ANR', jank: '卡顿', memory_leak: '内存泄漏', fps: 'FPS', suspension: '前台挂起汇总', memory_peak: '内存峰值' }
/** 已有事件详情路由。 */
const links: Record<string, string> = { java_crash: 'crash-event-detail', native_crash: 'crash-event-detail',
  anr: 'anr-event-detail', jank: 'jank-event-detail', memory_leak: 'memory-leak-report-detail' }
/** 九类监控事件对应的语义色标分类（用于时间线圆点与类型徽章）。 */
const typeTones: Record<keyof typeof labels, 'danger' | 'warning' | 'memory' | 'info' | 'success'> = {
  app_start: 'success',
  java_crash: 'danger',
  native_crash: 'danger',
  anr: 'warning',
  jank: 'warning',
  memory_leak: 'memory',
  memory_peak: 'memory',
  fps: 'info',
  suspension: 'info',
}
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
  return new Date(ms - new Date(ms).getTimezoneOffset() * 60000).toISOString().replace(/Z$/, '').replace(/\.000$/, '')
}
/** 上次提交的绝对窗口，续页和非时间编辑不重新解释本地时间。 */
let original = { from: '', to: '' }
/** 输入精度保留到毫秒。 */
const { readRange, rangeError } = useLocalRange(31, true)
/** 当前时间表单。 */
const queryForm = ref<HTMLFormElement>()
/** 同步来自默认窗口或一次性入口的原始时刻。 */
function windowInputs(from: number, to: number) {
  original = { from: new Date(from).toISOString(), to: new Date(to).toISOString() }
  return { from: local(from), to: local(to) }
}
/** 生成新的默认查询。 */
function defaults() {
  /** 对齐秒边界，包含当前秒。 */
  const end = Math.floor(Date.now() / 1000) * 1000 + 1000
  return { ...windowInputs(end - 7 * day, end), timeField: 'receivedAt',
    deviceId: '', sessionId: '', processId: '', types: Object.keys(labels).slice(0, 6) }
}
/** 编辑中的筛选。 */
const form = ref(defaults())
/** 已提交筛选。 */
let submitted = { ...form.value }
/** 当前标签。 */
const timeline = ref(false)
/** 仅在提交时更新结果区的筛选口径。 */
const appliedTime = ref('receivedAt')
/** 当前失败是否支持从首页重试。 */
const retry = ref(false)
/** 结果。 */
const rows = ref<Item[]>([])
/** 续页标识。 */
const cursor = ref<string | null>(null)
/** 请求状态。 */
const loading = ref(false)
/** 提示文案。 */
const notice = ref('')
/** 组合入口仅在身份、类型和时间口径一致时展示解释。 */
const context = ref<MemoryTarget>()
/** ANR 前序卡顿时间线入口上下文，用于控制缺省字段裁剪与 404 存储提示。 */
const anrContext = ref<AnrJankTarget>()
/** 完整读完才判断另一类是否缺失，草稿变动后不沿用结论。 */
const conclusion = computed(() => {
  const target = context.value
  if (!target || !timeline.value || loading.value || notice.value || cursor.value
    || JSON.stringify(form.value) !== JSON.stringify(submitted) || submitted.deviceId !== target.deviceId
    || submitted.processId !== target.processId || submitted.sessionId || submitted.timeField !== 'occurredAt'
    || submitted.types.slice().sort().join() !== 'memory_leak,memory_peak') return ''
  const missing = submitted.types.filter(type => !rows.value.some(row => row.type === type))
  return missing.length ? '未查到' + missing.map(type => type === 'memory_peak' ? '运行峰值' : '泄漏报告').join('和')
    + '。可能与监控开关、独立采样、运行未结束、延迟补报、采集失败、查询窗口或保留期限有关。可调整时间复查。' : ''
})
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
async function load(more = false, mode = timeline.value, initializing = false) {
  // 标签和重试按钮在表单外。初始化时可能仍显示上一应用的草稿，续页只用已提交条件。
  if (!more && !initializing && queryForm.value && !queryForm.value.reportValidity()) return
  // 重新提交后旧来源不再适用。单纯前进、后退则保留原条目。
  if (!initializing && !more && history.state?.analysisQuery) clearSource()
  timeline.value = mode
  if (more && (!cursor.value || loading.value)) return
  active?.abort()
  loading.value = false
  notice.value = ''
  retry.value = false
  if (!more) {
    rows.value = []
    cursor.value = null
    submitted = { ...form.value, types: [...form.value.types] }
    appliedTime.value = submitted.timeField
  }
  if (timeline.value && ![submitted.deviceId, submitted.sessionId, submitted.processId].some(id => id.trim())) {
    queryForm.value?.querySelector<HTMLInputElement>('.device input')?.focus()
    notice.value = '请输入设备 ID、启动 ID 或进程启动 ID，查看事件时间线。'
    return
  }
  /** 以提交时的瞬时值续页。 */
  const range = readRange(submitted, original, queryForm.value)
  if (!range) {
    notice.value = rangeError.value
    return
  }
  original = range
  /** 转换本地时间。 */
  const from = Date.parse(original.from)
  /** 右边界不包含在窗口中。 */
  const to = Date.parse(original.to)
  if (!submitted.types.length) {
    /** 展开后定位第一个监控类型。 */
    const panel = queryForm.value?.querySelector('details')
    if (panel) {
      panel.open = true
      panel.querySelector('input')?.focus()
    }
    notice.value = '请选择至少一种监控类型。'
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
        body: JSON.stringify({
          ...submitted,
          sessionId: (context.value || anrContext.value) && !submitted.sessionId ? undefined : submitted.sessionId,
          processId: anrContext.value && !submitted.processId ? undefined : submitted.processId,
          from,
          to,
          view: timeline.value ? 'timeline' : 'list',
          cursor: cursor.value,
        }),
      })
    if (controller.signal.aborted) return
    rows.value.push(...page.items)
    cursor.value = page.nextCursor
    console.info('[用户分析] 查询成功', page.items.length)
  } catch (error) {
    if (!controller.signal.aborted) {
      if (error instanceof ApiError && (error.status === 401 || error.status === 403 || error.code === 'APP_NOT_FOUND')) {
        rows.value = []
        cursor.value = null
        context.value = undefined
        anrContext.value = undefined
        form.value = defaults()
        submitted = { ...form.value }
        notice.value = '无权访问当前应用，请检查登录状态及应用权限。'
        return
      }
      if (more && error instanceof ApiError && error.code === 'INVALID_USER_ANALYSIS') {
        cursor.value = null
        notice.value = '续页游标已失效，结果不完整，请重新查询。'
        retry.value = true
        return
      }
      retry.value = !more
      notice.value = (context.value || anrContext.value) && error instanceof ApiError && error.status === 404 && error.code !== 'APP_NOT_FOUND'
        ? (context.value ? '当前存储模式不支持同进程时间线' : '当前存储模式不支持前序卡顿时间线')
        : errorMessage(error)
      if (more) notice.value += ' 续页失败，当前结果不完整。'
      console.warn('[用户分析] 查询失败')
    }
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}
/** 切换标签时清空旧游标。 */
function selectTab(value: boolean) {
  void load(false, value)
}
/** 在当前历史条目只保存已提交的非身份条件，不保存游标或草稿。 */
function rememberQuery(event: MouseEvent) {
  if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey || event.button !== 0) return
  history.replaceState({ ...history.state, analysisQuery: {
    appId: appId.value, from: original.from, to: original.to, timeField: submitted.timeField,
    types: [...submitted.types], timeline: timeline.value,
    needsIdentity: !!(submitted.deviceId || submitted.sessionId || submitted.processId),
  } }, '')
}

/** 清除当前条目的筛选，保留 Vue Router 的历史导航信息。 */
function clearSource() {
  history.replaceState({ ...history.state, analysisQuery: null }, '')
}

/** 初始化或重置，显式身份跳转优先于返回快照。 */
function reset(restore = false) {
  form.value = defaults()
  /** 同一应用的一次性预填。 */
  const target = takeTarget(appId.value)
  context.value = isMemoryTarget(target) ? target : undefined
  anrContext.value = isAnrJankTarget(target) ? target : undefined
  /** 只恢复同应用的原始历史条目。 */
  const saved = history.state?.analysisQuery
  if (saved && (!restore || target || saved.appId !== appId.value)) clearSource()
  if (restore && !target && saved?.appId === appId.value) {
    Object.assign(form.value, windowInputs(Date.parse(saved.from), Date.parse(saved.to)),
      { timeField: saved.timeField, types: [...saved.types] })
    if (saved.needsIdentity || saved.timeline) {
      // 身份缺失时不自动扩大查询范围。
      active?.abort()
      loading.value = retry.value = false
      rows.value = []
      cursor.value = null
      submitted = { ...form.value }
      timeline.value = saved.timeline
      appliedTime.value = saved.timeField
      notice.value = '已恢复筛选，请重新输入原身份条件后查询。'
      return
    }
    console.debug('[用户分析] 已恢复详情来源筛选')
  }
  if (target) {
    if (isAnrJankTarget(target)) {
      // ANR 前序卡顿入口自带精确发生时间窗口与当前身份范围，不附加启动 ID。
      Object.assign(form.value, {
        deviceId: target.deviceId,
        processId: target.processId ?? '',
        sessionId: '',
        timeField: 'occurredAt',
        types: ['anr', 'jank'],
      }, windowInputs(Math.max(0, target.fromMs), target.toMs))
      console.info('[用户分析] 已应用 ANR 前序卡顿时间线预填', { hasProcessId: Boolean(target.processId) })
    } else {
      /** 发生时刻前后各一天。 */
      const anchor = Date.parse(target.occurredAt)
      if ('field' in target) form.value[target.field] = target.value
      else Object.assign(form.value, { deviceId: target.deviceId, processId: target.processId,
        types: ['memory_peak', 'memory_leak'] })
      form.value.timeField = 'occurredAt'
      Object.assign(form.value, windowInputs(Math.max(0, anchor - day), anchor + day))
    }
  }
  void load(false, !!target, true)
}
watch(appId, () => reset(true), { immediate: true })
onBeforeUnmount(() => active?.abort())
</script>

<template>
  <AppLayout :app-id="appId">
    <header class="page-header">
      <div>
        <h1>用户分析</h1>
        <p class="subtitle">按设备、启动会话或进程追踪跨监控模块的完整事件列表与发生时间线。</p>
      </div>
    </header>
    <form ref="queryForm" class="panel ua-form" @submit.prevent="load()">
      <label>开始时间（本地）<input v-model="form.from" type="datetime-local" step="0.001" required></label>
      <label>结束时间（本地，不含）<input v-model="form.to" type="datetime-local" step="0.001" required></label>
      <label>筛选依据<AppSelect v-model="form.timeField" :options="timeFieldOptions" aria-label="筛选依据" /></label>
      <details class="types">
        <summary>
          <span>监控类型 · 已选 {{ form.types.length }}/9</span>
          <svg class="types-chevron" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m6 9 6 6 6-6" /></svg>
        </summary>
        <div class="types-popover"><label v-for="(title,key) in labels" :key="key"><input type="checkbox" v-model="form.types" :value="key">{{ title }}</label></div>
      </details>
      <label class="device">设备 ID<input v-model.trim="form.deviceId" placeholder="请输入 64 位十六进制摘要" pattern="[0-9a-fA-F]{64}"></label>
      <label>启动 ID<input v-model.trim="form.sessionId" placeholder="精确匹配"></label>
      <label>进程启动 ID<input v-model.trim="form.processId" placeholder="精确匹配"></label>
      <footer><AppButton type="button" @click="reset()">重置</AppButton><AppButton variant="primary" type="submit" :disabled="loading">查询</AppButton></footer>
    </form>
    <section class="panel ua-results">
      <nav><button :aria-pressed="!timeline" @click="selectTab(false)">列表</button>
        <button :aria-pressed="timeline" @click="selectTab(true)">时间线</button></nav>
      <p class="subtitle">按{{ appliedTime === 'receivedAt' ? '接收时间' : '发生时间' }}筛选 · {{ timeline ? '按发生时间升序' : appliedTime === 'receivedAt' ? '按接收时间降序' : '按发生时间降序' }} · 本地时间</p>
      <p class="subtitle">身份条件只用于本次查询，刷新或离开后需重新输入。</p>
      <p v-if="context?.historical && form.deviceId === context.deviceId && form.processId === context.processId">历史堆重分析，当前仅定位报告接收进程，原转储进程未知。</p>
      <p v-if="conclusion" role="status">{{ conclusion }}</p>
      <p v-if="notice" role="alert">{{ notice }}</p>
      <p v-else-if="!conclusion && !loading && !rows.length" class="empty">暂无数据</p>
      <table v-if="rows.length && !timeline">
        <thead><tr><th>发生时间</th><th>接收时间</th><th>监控类型</th><th>事件摘要</th><th>应用版本</th><th>设备型号</th><th>操作</th></tr></thead>
        <tbody><tr v-for="row in rows" :key="row.type + row.eventId">
          <td>{{ local(row.occurredAt).replace('T',' ') }}</td><td>{{ local(row.receivedAt).replace('T',' ') }}</td>
          <td><span class="event-type-chip" :class="`tone-${typeTones[row.type]}`">{{ labels[row.type] }}</span></td><td>{{ row.summary || '—' }}</td><td>{{ row.appVersion || '—' }}</td><td>{{ row.deviceModel || '—' }}</td>
          <td><RouterLink v-if="links[row.type]" class="link-button" @click.capture="rememberQuery" :to="{ name: links[row.type], params: { appId, eventId: row.eventId } }">详情</RouterLink><span v-else>—</span></td>
        </tr></tbody>
      </table>
      <template v-if="timeline">
        <details v-for="[key,events] in groups" :key="key" open class="run">
          <summary class="run-summary">
            <span class="run-summary-item">
              <span class="run-summary-label">设备 </span>
              <TruncatedId :value="events[0]?.deviceId" placeholder="未知" class="run-id" />
              <CopyableValue button-only label="设备 ID" :value="events[0]?.deviceId" />
            </span>
            <span class="run-summary-sep">·</span>
            <span class="run-summary-item">
              <span class="run-summary-label">启动 </span>
              <TruncatedId :value="events[0]?.sessionId" placeholder="未知" class="run-id" />
              <CopyableValue button-only label="启动 ID" :value="events[0]?.sessionId" />
            </span>
          </summary>
          <article v-for="row in events" :key="row.type + row.eventId" :class="`timeline-item tone-${typeTones[row.type]}`">
            <time>发生 {{ local(row.occurredAt).replace('T',' ') }}<small>接收 {{ local(row.receivedAt).replace('T',' ') }}</small></time>
            <strong class="timeline-type"><span class="event-type-chip" :class="`tone-${typeTones[row.type]}`">{{ labels[row.type] }}</span></strong>
            <span class="timeline-summary">{{ row.summary || '—' }}<small class="timeline-process-row"><span class="run-summary-label">进程 </span><TruncatedId :value="row.processId" placeholder="未知" class="run-id" /><CopyableValue button-only label="进程 ID" :value="row.processId" /></small></span>
            <RouterLink v-if="links[row.type]" class="link-button" @click.capture="rememberQuery" :to="{ name: links[row.type], params: { appId, eventId: row.eventId } }">详情</RouterLink>
          </article>
        </details>
      </template>
      <p v-if="loading" role="status">正在查询…</p>
      <AppButton v-else-if="cursor" @click="load(true)">{{ notice ? '重试续页' : '加载更多' }}</AppButton>
      <AppButton v-else-if="retry" @click="load()">重新查询</AppButton>
    </section>
  </AppLayout>
</template>

<style scoped>
.ua-form,.ua-results { padding: var(--space-22); margin-bottom: var(--space-20); }
.ua-form { display:grid; grid-template-columns:repeat(2,minmax(220px,1.2fr)) minmax(135px,.8fr) minmax(170px,1fr); gap:var(--space-18) var(--space-16); align-items:start; overflow:visible }
.ua-form .device { grid-column:span 2 }
.ua-form>label { display:grid; gap:var(--space-8); min-width:0; font-size:var(--font-size-13); font-weight:500 }
.ua-form input:not([type=checkbox]),.types summary { width:100%; min-width:0; height:var(--control-lg); padding:0 var(--space-11); border:1px solid var(--line-strong); border-radius:var(--radius-sm); background-color:var(--surface); font:var(--font-size-13)/var(--leading-20px) var(--font-sans); color:var(--text-strong); box-shadow:var(--shadow-xs) }
summary { cursor:pointer }
.types { position:relative; padding-top:var(--space-25) }
.types summary { display:flex; align-items:center; justify-content:space-between; gap:var(--space-8); list-style:none; font-weight:500; transition:border-color 140ms ease, box-shadow 140ms ease }
.types summary::-webkit-details-marker { display:none }
.types summary:hover { border-color:var(--line-hover) }
.types[open] summary { border-color:var(--primary); box-shadow:var(--shadow-focus) }
.types-chevron { flex-shrink:0; color:var(--muted); transition:transform 150ms ease, color 140ms ease }
.types[open] .types-chevron { transform:rotate(180deg); color:var(--primary) }
.types-popover { position:absolute; left:0; right:0; top:calc(100% + 6px); z-index:40; padding:var(--space-6); border:1px solid var(--line); border-radius:var(--radius-md); background:var(--surface); box-shadow:var(--shadow-md); display:grid; gap:var(--space-2); font-size:var(--font-size-13) }
.types-popover label { padding:var(--space-6) var(--space-8); border-radius:var(--radius-5); cursor:pointer; transition:background-color 110ms ease }
.types-popover label:hover { background:var(--option-hover) }
.types label,footer,nav { display:flex; gap:var(--space-10); align-items:center }
footer { grid-column:1/-1; justify-content:flex-end }
nav { border-bottom:1px solid var(--line); margin-bottom:var(--space-16); gap:var(--space-24) }
nav button { font-size:var(--font-size-15); cursor:pointer; color:var(--muted-strong); background:none; border:0; border-bottom:3px solid transparent; padding:0 0 var(--space-12) }
nav button[aria-pressed=true] { color:var(--primary); border-color:currentColor; font-weight:600 }
.run-summary { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-6) var(--space-10); min-width: 0; list-style-position: outside; }
.run-summary-item { display: inline-flex; align-items: center; gap: var(--space-6); min-width: 0; max-width: min(46%, 420px); }
.run-summary-label, .run-summary-sep { flex-shrink: 0; white-space: nowrap; }
.run-id { flex: 0 1 auto; min-width: 0; font-size: var(--font-size-12); }
.timeline-summary { min-width: 0; overflow-wrap: break-word; }
.timeline-process-row { display: flex; align-items: center; gap: var(--space-6); min-width: 0; margin-top: var(--space-6); color: var(--muted); }
.timeline-process-row > .run-id { max-width: 320px; }
.ua-results :is(table,time) { font-variant-numeric:tabular-nums; }
.ua-results .subtitle { margin:var(--space-6) 0; }
table { width:100%; table-layout:fixed; border-collapse: collapse; }
td,th { overflow-wrap:break-word; white-space:normal; text-align:left; padding:var(--space-12) var(--space-8); border-bottom: 1px solid var(--line); }
th { background: var(--surface-soft); color: var(--muted-strong); font-size: var(--font-size-12); font-weight: 600; }
th:nth-child(4) { width:26% }
th:last-child { width:64px }
.run { padding:var(--space-14) 0; border-bottom:1px solid var(--line); overflow-wrap:break-word; font-size:var(--font-size-13) }
article { display:grid; grid-template-columns:200px 128px minmax(0,1fr) 56px; gap:var(--space-12); align-items: start; margin-left:var(--space-6); padding:var(--space-16) var(--space-16); border-left:2px solid var(--line); position:relative }
article:before { content:''; width:10px; height:10px; border-radius:50%; background:var(--primary); position:absolute; left:-6px; top:20px }
article.tone-danger:before { background: var(--danger); }
article.tone-warning:before { background: var(--warning); }
article.tone-memory:before { background: var(--analysis-violet); }
article.tone-success:before { background: var(--success); }
article.tone-info:before { background: var(--primary); }
.timeline-type { font-weight: 600; }
.event-type-chip {
  display: inline-flex;
  align-items: center;
  min-height: 22px;
  padding: 0 var(--space-8);
  border-radius: var(--radius-5);
  border: 1px solid var(--line);
  background: var(--surface-soft);
  color: var(--muted-strong);
  font-size: var(--font-size-11-5);
  font-weight: 600;
  white-space: nowrap;
}
.event-type-chip.tone-danger { border-color: var(--danger-border); background: var(--danger-soft); color: var(--danger); }
.event-type-chip.tone-warning { border-color: var(--warning-border); background: var(--warning-soft); color: var(--warning); }
.event-type-chip.tone-memory { border-color: var(--analysis-violet-border); background: var(--analysis-violet-bg); color: var(--analysis-violet-text); }
.event-type-chip.tone-success { border-color: var(--success-border); background: var(--success-soft); color: var(--success); }
.event-type-chip.tone-info { border-color: var(--primary-border); background: var(--primary-soft); color: var(--primary); }
small { display:block; margin-top:var(--space-6); color:var(--muted) }
.empty { text-align:center; padding:var(--space-70); color:var(--muted) }
</style>
