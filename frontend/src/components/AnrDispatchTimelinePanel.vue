<script setup lang="ts">
import AppBadge from './common/AppBadge.vue'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from 'vue'
import type { AnrDispatchRecord, AnrDispatchTimeline } from '../types/anr'
import { formatDateTime } from '../utils/format'

/** 调度分区与原事件的队首参考信息。 */
const props = defineProps<{
  /** 早期采样保存的快照，旧事件可能缺省。 */ timeline?: AnrDispatchTimeline | null
  /** Matrix 读取的队首消息。 */ message?: string | null
  /** 队首消息相对计划执行时间的差值。 */ messageWhenMillis?: number | null
  /** 当前分区可见时定位到现场采样点。 */ active: boolean
}>()

/** 是否仅显示已完成的长消息。 */
const longOnly = ref(false)
/** 当前查看的记录标识。 */
const selectedKey = ref('')
/** 当前显示的悬浮信息标识。 */
const popoverKey = ref('')
/** 避免多个面板的辅助说明标识发生冲突。 */
const popoverId = useId()
/** 关联时序图说明与悬停提示。 */
const explanationId = useId()
/** 悬浮信息在视口内的位置。 */
const popoverStyle = ref<Record<string, string>>({})
/** 悬浮信息位于卡片上方或下方。 */
const popoverAbove = ref(true)
/** 指针在卡片和浮层之间移动时的延迟关闭任务。 */
let closeTimer: ReturnType<typeof setTimeout> | undefined
/** 横向排列的消息卡片容器。 */
const scroller = ref<HTMLDivElement | null>(null)
/** 详情浮层，用于识别其内部的滚动与焦点。 */
const popover = ref<HTMLDivElement | null>(null)
/** 可选真实时间刻度的滚动容器。 */
const axisScroller = ref<HTMLDivElement | null>(null)
/** 历史记录及其稳定索引。 */
const history = computed(() => (props.timeline?.history ?? []).map((record, index) => ({ record, key: String(index), number: index + 1 })))
/** 卡片区域中满足筛选条件的历史记录。 */
const visibleHistory = computed(() => history.value.filter(({ record }) => !longOnly.value || record.type === 'long_message'))
/** 可选时间轴左端不早于采样前 30 秒，并至少保留一秒。 */
const spanUs = computed(() => {
  /** 每条可用记录的起点。 */
  const starts = history.value.map(({ record }) => record.startOffsetUs)
  if (props.timeline?.running) starts.push(props.timeline.running.startOffsetUs)
  return Math.max(1_000_000, Math.min(30_000_000, -Math.min(0, ...starts)))
})
/** 时间刻度画布按真实时间比例计算，长窗口支持水平回看。 */
const trackWidth = computed(() => Math.max(960, Math.ceil(spanUs.value / 1_000_000 * 220)))
/** 包含左边界和采样点的时间刻度。 */
const ticks = computed(() => {
  /** 较长窗口采用五秒刻度。 */
  const step = spanUs.value > 10_000_000 ? 5_000_000 : 1_000_000
  /** 采样点之前的有序刻度。 */
  const values: number[] = []
  for (let time = -Math.floor(spanUs.value / step) * step; time < 0; time += step) values.push(time)
  return [...values, 0]
})
/** 当前选中的历史或执行中消息。 */
const selected = computed(() => selectedKey.value === 'running'
  ? props.timeline?.running ?? null
  : history.value.find(({ key }) => key === selectedKey.value)?.record ?? null)
/** 当前快照是否有可展示的调度证据。 */
const hasRecords = computed(() => history.value.length > 0 || !!props.timeline?.running)
/** 当前筛选结果是否包含可展示的记录。 */
const hasVisibleRecords = computed(() => visibleHistory.value.length > 0 || !!props.timeline?.running)
/** 采集原因转换为用户可读说明。 */
const reasonLabels: Record<string, string> = {
  coverage_gap: '存在已知采集缺口', record_limit: '历史记录达到数量上限', size_limit: '数据超过大小上限',
  not_ready: '监听尚未就绪', printer_unavailable: '消息监听不可用', snapshot_busy: '采样时记录器正忙', interrupted: '采集被中断',
}
/** 分区状态及实际限制。 */
const statusText = computed(() => {
  if (!props.timeline) return '未采集'
  /** 服务端返回的采集状态名称。 */
  const labels = { ok: '采集成功', partial: '部分采集', unavailable: '不可用' }
  /** 可读的受控限制原因。 */
  const reasons = (props.timeline.reasons ?? []).map(reason => reasonLabels[reason] ?? '采集状态未知')
  return [labels[props.timeline.status] ?? '状态未知', ...reasons, ...(props.timeline.truncated ? ['已截断'] : [])].join(' · ')
})
/** 原进程的 SDK 现场采样时间。 */
const capturedAt = computed(() => {
  /** 事件提供的采样毫秒。 */
  const value = props.timeline?.capturedAt
  if (value == null || !Number.isFinite(value)) return '未记录'
  /** 只格式化有效日期。 */
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '未记录' : formatDateTime(date.toISOString())
})
/** 队首消息时间差的正负口径。 */
const queueTime = computed(() => {
  /** 采样时队首的计划时间差。 */
  const value = props.messageWhenMillis
  if (value == null || !Number.isFinite(value)) return '时间差未采集'
  if (value < 0) return `已逾期 ${Math.abs(value)} ms`
  if (value > 0) return `距离计划时间 ${value} ms`
  return '已到计划时间'
})

/** 将记录类型转换为卡片和图例名称。 */
function typeLabel(type: AnrDispatchRecord['type']): string {
  return { short_group: '短消息组', long_message: '长耗时消息', dispatch_gap: '无调度间隔', running: '执行中消息' }[type]
}

/** 格式化毫秒数字，保留微秒精度。 */
function millisecondValue(microseconds: number): string {
  return (microseconds / 1000).toLocaleString('zh-CN', { maximumFractionDigits: 3 })
}

/** 格式化真实执行或间隔耗时。 */
function milliseconds(microseconds: number): string {
  return `${millisecondValue(microseconds)} ms`
}

/** CPU 毫秒必须是非负安全整数，保留真实零值。 */
function cpuTime(value: number | null | undefined): string {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? String(value) : '未采集'
}

/** 格式化相对 SDK 采样点的位置。 */
function offset(microseconds: number): string {
  return microseconds === 0 ? '采样点' : `${milliseconds(Math.abs(microseconds))} 前`
}

/** 将原始时间坐标裁剪到可选的真实时间窗口。 */
function position(time: number): number {
  return (Math.max(-spanUs.value, Math.min(0, time)) + spanUs.value) / spanUs.value * trackWidth.value
}

/** 时间轴标记按真实跨度绘制，并为过短记录提供可操作热区。 */
function markerStyle(record: AnrDispatchRecord): Record<string, string> {
  /** 裁剪后的起点和终点坐标。 */
  const left = position(record.startOffsetUs)
  const right = position(record.endOffsetUs ?? 0)
  return { left: `${left}px`, width: `${Math.max(14, right - left)}px`, '--duration-width': `${Math.max(3, right - left)}px` }
}

/** 在指针或键盘选中记录时显示详情，并让浮层保持在视口内。 */
function showRecord(key: string, event: Event): void {
  /** 接收事件的卡片或时间轴标记。 */
  const target = event.currentTarget
  if (!(target instanceof HTMLElement)) return
  /** 卡片位置及当前视口能容纳的浮层尺寸。 */
  const rect = target.getBoundingClientRect()
  const width = Math.max(0, Math.min(520, window.innerWidth - 32))
  const left = Math.max(16, Math.min(rect.left + rect.width / 2 - width / 2, window.innerWidth - width - 16))
  /** 浮层边缘处仍保留指向卡片的箭头。 */
  const arrowLeft = Math.max(16, Math.min(width - 16, rect.left + rect.width / 2 - left))
  const above = rect.top >= window.innerHeight - rect.bottom
  const availableHeight = above ? rect.top - 24 : window.innerHeight - rect.bottom - 24
  keepPopover()
  popoverAbove.value = above
  popoverStyle.value = { left: `${left}px`, top: `${above ? rect.top - 10 : rect.bottom + 10}px`,
    width: `${width}px`, maxHeight: `${Math.max(100, availableHeight)}px`, '--arrow-left': `${arrowLeft}px` }
  selectedKey.value = key
  popoverKey.value = key
  console.debug('[AnrDispatchTimeline] 消息记录已选择')
}

/** 指针移开时保留仍被键盘或触摸选中的卡片。 */
function hideOnLeave(event: Event): void {
  if (document.activeElement !== event.currentTarget) {
    closeTimer = setTimeout(hidePopover, 120)
  }
}

/** 焦点进入浮层或指针正在查看浮层时保留详情。 */
function hideOnBlur(event: FocusEvent): void {
  if (event.relatedTarget instanceof Node && popover.value?.contains(event.relatedTarget)) return
  if (popover.value?.matches(':hover')) return
  hidePopover()
}

/** 收起详情浮层。 */
function hidePopover(): void {
  keepPopover()
  popoverKey.value = ''
}

/** 指针进入浮层时取消延迟关闭，以便滚动和复制长文本。 */
function keepPopover(): void {
  if (closeTimer != null) clearTimeout(closeTimer)
  closeTimer = undefined
}

/** 浮层内部允许滚动，其余页面滚动时关闭固定定位的详情。 */
function handleScroll(event: Event): void {
  if (event.target instanceof Node && popover.value?.contains(event.target)) return
  hidePopover()
}

/** 显示面板或切换事件后定位到靠近采样点的卡片，并按需同步定位真实时间刻度。 */
async function locateSample(includeAxis = true): Promise<void> {
  await nextTick()
  if (scroller.value) scroller.value.scrollLeft = scroller.value.scrollWidth
  if (includeAxis && axisScroller.value) axisScroller.value.scrollLeft = axisScroller.value.scrollWidth
}

/** 展开真实时间刻度后定位到采样点。 */
async function locateAxis(event: Event): Promise<void> {
  /** 仅在展开时滚动，关闭时保留当前卡片视图。 */
  const target = event.currentTarget
  if (!(target instanceof HTMLDetailsElement) || !target.open) return
  await nextTick()
  if (axisScroller.value) axisScroller.value.scrollLeft = axisScroller.value.scrollWidth
}

/** 按当前可视宽度回看或前进。 */
function moveWindow(direction: number): void {
  hidePopover()
  if (scroller.value) scroller.value.scrollLeft += direction * Math.max(200, scroller.value.clientWidth * 0.75)
}

/** 事件切换时重置筛选、详情和位置。 */
watch(() => props.timeline, timeline => {
  longOnly.value = false
  selectedKey.value = timeline?.running ? 'running' : timeline?.history.length ? String(timeline.history.length - 1) : ''
  hidePopover()
  if (props.active) void locateSample(true)
}, { immediate: true })

/** 筛选时收起可能已被隐藏的详情，保留时间轴坐标并回到最新可见卡片。 */
watch(longOnly, () => {
  hidePopover()
  if (props.active) void locateSample(false)
})
/** 面板打开时靠近采样点，关闭时收起浮层。 */
watch(() => props.active, active => { if (active) void locateSample(true); else hidePopover() })
/** 页面滚动时关闭固定定位的浮层，避免它偏离原记录。 */
onMounted(() => window.addEventListener('scroll', handleScroll, true))
/** 面板卸载时清理滚动监听和延迟任务。 */
onBeforeUnmount(() => { window.removeEventListener('scroll', handleScroll, true); keepPopover() })
</script>

<template>
  <section class="panel detail-card dispatch-panel" aria-label="消息调度时序图">
    <div class="panel-header dispatch-heading">
      <div><h2>消息调度时序图</h2><p>SDK 现场采样时间 {{ capturedAt }}</p></div>
      <AppBadge>{{ statusText }}</AppBadge>
    </div>

    <template v-if="timeline && timeline.status !== 'unavailable' && hasRecords">
      <div class="dispatch-controls">
        <span class="dispatch-explanation" tabindex="0" :aria-describedby="explanationId">
          时序图说明 <span aria-hidden="true">ⓘ</span>
          <span :id="explanationId" role="tooltip">卡片按采样前的调度顺序排列，Wall 为实际执行或间隔耗时。</span>
        </span>
        <label class="dispatch-filter"><input v-model="longOnly" type="checkbox">仅显示长耗时消息</label>
      </div>

      <div class="dispatch-navigation">
        <button type="button" class="dispatch-arrow" aria-label="向前回看" @click="moveWindow(-1)">‹</button>
        <div ref="scroller" class="dispatch-scroll" tabindex="0" aria-label="消息调度卡片，可水平滚动" @scroll="hidePopover">
          <div v-if="hasVisibleRecords" class="dispatch-cards">
            <button v-for="item in visibleHistory" :key="item.key" type="button" class="dispatch-card"
              :class="`type-${item.record.type}`" :data-start="item.record.startOffsetUs"
              :aria-label="`记录 ${item.number}，${typeLabel(item.record.type)}，${milliseconds(item.record.wallTimeUs)}`"
              :aria-describedby="popoverKey === item.key ? popoverId : undefined"
              @mouseenter="showRecord(item.key, $event)" @mouseleave="hideOnLeave" @focus="showRecord(item.key, $event)"
              @blur="hideOnBlur" @click="showRecord(item.key, $event)" @keydown.esc="hidePopover">
              <strong class="card-number">{{ item.number }}</strong>
              <span class="card-field"><span>Wall</span><b>{{ millisecondValue(item.record.wallTimeUs) }}</b></span>
              <span class="card-field"><span>CPU</span><b>{{ cpuTime(item.record.cpuTimeMs) }}</b></span>
              <span class="card-field"><span>Type</span><b>{{ typeLabel(item.record.type) }}</b></span>
              <span class="card-field"><span>Count</span><b>{{ item.record.count }}</b></span>
            </button>
            <button v-if="timeline.running" type="button" class="dispatch-card type-running"
              :data-start="timeline.running.startOffsetUs" :aria-label="`执行中消息，${milliseconds(timeline.running.wallTimeUs)}`"
              :aria-describedby="popoverKey === 'running' ? popoverId : undefined"
              @mouseenter="showRecord('running', $event)" @mouseleave="hideOnLeave" @focus="showRecord('running', $event)"
              @blur="hideOnBlur" @click="showRecord('running', $event)" @keydown.esc="hidePopover">
              <strong class="card-number">ANR</strong>
              <span class="card-field"><span>Wall</span><b>{{ millisecondValue(timeline.running.wallTimeUs) }}</b></span>
              <span class="card-running-label">采样时仍在执行</span>
            </button>
          </div>
          <p v-else class="dispatch-filter-empty">当前没有长耗时消息。</p>
        </div>
        <button type="button" class="dispatch-arrow" aria-label="返回采样点" @click="moveWindow(1)">›</button>
      </div>

      <div class="dispatch-legend" aria-label="消息类型图例">
        <span><i class="legend-long" />长耗时消息</span><span><i class="legend-running" />当前调度消息</span>
        <span><i class="legend-group" />短消息组</span><span><i class="legend-gap" />无调度间隔</span>
      </div>

      <div v-if="popoverKey && selected" :id="popoverId" ref="popover" role="tooltip" class="dispatch-popover"
        :class="{ 'is-above': popoverAbove }" :style="popoverStyle" @mouseenter="keepPopover" @mouseleave="hidePopover">
        <div class="popover-content"><dl>
          <div><dt>消息 Wall 时间 (ms)</dt><dd>{{ millisecondValue(selected.wallTimeUs) }}</dd></div>
          <div><dt>消息 CPU 时间 (ms)</dt><dd>{{ cpuTime(selected.cpuTimeMs) }}</dd></div>
          <div><dt>类型</dt><dd>{{ typeLabel(selected.type) }}</dd></div>
          <div><dt>消息个数</dt><dd>{{ selected.count }}</dd></div>
          <div><dt>开始</dt><dd>{{ offset(selected.startOffsetUs) }}</dd></div>
          <div><dt>结束</dt><dd>{{ selected.endOffsetUs == null ? '采样时仍在执行' : offset(selected.endOffsetUs) }}</dd></div>
          <div v-if="selected.handler" class="popover-wide"><dt>Handler</dt><dd>{{ selected.handler }}</dd></div>
          <div v-if="selected.callback" class="popover-wide"><dt>Callback</dt><dd>{{ selected.callback }}</dd></div>
        </dl></div>
      </div>

      <details class="dispatch-scale" open @toggle="locateAxis">
        <summary>查看真实时间刻度</summary>
        <p>按采样点前的真实时间比例展示；筛选不会改变剩余记录的位置。</p>
        <div ref="axisScroller" class="axis-scroll" tabindex="0" aria-label="消息调度时间轴，可水平滚动" @scroll="hidePopover">
          <div class="dispatch-track" :style="{ width: `${trackWidth}px` }">
            <div v-for="tick in ticks" :key="tick" class="dispatch-tick" :style="{ left: `${position(tick)}px` }">
              <span>{{ tick === 0 ? 'SDK 采样点' : `${tick / 1_000_000} s` }}</span>
            </div>
            <button v-for="item in history" v-show="!longOnly || item.record.type === 'long_message'" :key="item.key"
              type="button" class="dispatch-marker" :class="`type-${item.record.type}`"
              :style="markerStyle(item.record)" :data-start="item.record.startOffsetUs"
              :aria-label="`${typeLabel(item.record.type)}，${milliseconds(item.record.wallTimeUs)}`"
              :aria-describedby="popoverKey === item.key ? popoverId : undefined"
              @mouseenter="showRecord(item.key, $event)" @mouseleave="hideOnLeave" @focus="showRecord(item.key, $event)"
              @blur="hideOnBlur" @click="showRecord(item.key, $event)" @keydown.esc="hidePopover"><span /></button>
            <button v-if="timeline.running" type="button" class="dispatch-marker type-running"
              :style="markerStyle(timeline.running)" :data-start="timeline.running.startOffsetUs"
              :aria-label="`执行中消息，${milliseconds(timeline.running.wallTimeUs)}`"
              :aria-describedby="popoverKey === 'running' ? popoverId : undefined"
              @mouseenter="showRecord('running', $event)" @mouseleave="hideOnLeave" @focus="showRecord('running', $event)"
              @blur="hideOnBlur" @click="showRecord('running', $event)" @keydown.esc="hidePopover"><span /></button>
            <div class="sample-line" aria-hidden="true" />
          </div>
        </div>
      </details>
      <div class="queue-reference"><strong>队首参考</strong><span>{{ message ?? '未取得队首消息' }}</span><span>{{ queueTime }}</span></div>
    </template>
    <template v-else>
      <p class="dispatch-empty">{{ !timeline ? '该事件没有消息调度数据。' : timeline.status === 'unavailable' ? '未取得可展示的调度快照。' : '采样范围内没有观察到消息。' }}</p>
      <div class="queue-reference"><strong>队首参考</strong><span>{{ message ?? '未取得队首消息' }}</span><span>{{ queueTime }}</span></div>
    </template>
  </section>
</template>

<style scoped>
.dispatch-panel { margin-top: var(--space-20); }
.dispatch-heading { align-items: flex-start; }
.dispatch-heading p { margin: var(--space-4) 0 0; }
.dispatch-controls { display: flex; align-items: center; justify-content: space-between; gap: var(--space-16); margin: var(--space-24) 0 var(--space-18); }
.dispatch-explanation { position: relative; cursor: help; color: var(--dispatch-label); font-size: var(--font-size-13); font-weight: 650; }
.dispatch-explanation [aria-hidden] { color: var(--dispatch-muted); }
.dispatch-explanation [role="tooltip"] {
  display: none; position: absolute; z-index: 5; left: 0; bottom: 100%;
  width: min(300px, 70vw); padding: var(--space-10) var(--space-12);
  border: 1px solid var(--dispatch-divider); border-radius: var(--radius-sm);
  background: var(--surface); box-shadow: var(--shadow-dispatch); font-weight: 400; line-height: 1.6;
}
.dispatch-explanation:is(:hover, :focus-visible) [role="tooltip"] { display: block; }
.dispatch-filter { display: flex; align-items: center; gap: var(--space-8); color: var(--dispatch-text); font-size: var(--font-size-13); white-space: nowrap; }
.dispatch-filter input { width: 15px; height: 15px; margin: 0; accent-color: var(--primary); }
.dispatch-navigation { display: flex; align-items: stretch; gap: var(--space-8); }
.dispatch-arrow { flex: 0 0 24px; padding: 0; border: 0; color: var(--dispatch-tick); background: transparent; font-size: var(--font-size-27); line-height: var(--leading-1); }
.dispatch-arrow:hover { color: var(--primary); }
.dispatch-arrow:focus-visible, .dispatch-card:focus-visible, .dispatch-marker:focus-visible, .dispatch-scroll:focus-visible, .axis-scroll:focus-visible { outline: 2px solid var(--primary); outline-offset: 2px; }
.dispatch-scroll { flex: 1; min-width: 0; overflow-x: auto; padding: var(--space-2) var(--space-2) var(--space-8); scrollbar-color: var(--dispatch-separator) transparent; scrollbar-width: thin; }
.dispatch-cards { display: flex; width: max-content; min-width: 100%; gap: var(--space-12); }
.dispatch-card { display: flex; flex: 0 0 112px; min-height: 276px; flex-direction: column; align-items: stretch; padding: var(--space-15) var(--space-12); border: 1px solid var(--dispatch-line); border-radius: var(--radius-5); color: var(--dispatch-title); background: var(--dispatch-surface); text-align: left; }
.dispatch-card:hover, .dispatch-card:focus-visible { border-color: var(--dispatch-outline); }
.dispatch-card.type-long_message { border-color: var(--dispatch-long-border); background: var(--dispatch-long-bg); }
.dispatch-card.type-running { border-color: var(--dispatch-running-border); background: var(--dispatch-running-bg); }
.dispatch-card.type-dispatch_gap { border-style: dashed; color: var(--dispatch-detail); background: var(--dispatch-gap-bg); }
.card-number { display: block; margin-bottom: var(--space-18); color: var(--dispatch-strong); font-size: var(--font-size-29); font-weight: 700; letter-spacing: -.035em; line-height: var(--leading-1); }
.card-field { display: flex; min-width: 0; flex-direction: column; gap: var(--space-7); margin-top: var(--space-14); color: var(--dispatch-secondary); font-size: var(--font-size-11); line-height: var(--leading-1-2); }
.card-field b { color: var(--dispatch-heading); font-size: var(--font-size-11); font-weight: 700; overflow-wrap: anywhere; }
.card-running-label { margin-top: var(--space-24); color: var(--dispatch-error); font-size: var(--font-size-11); line-height: var(--leading-1-45); }
.dispatch-filter-empty { margin: 0; padding: var(--space-36) var(--space-12); color: var(--muted-strong); font-size: var(--font-size-13); }
.dispatch-legend { display: flex; flex-wrap: wrap; gap: var(--space-22); margin: var(--space-20) 0 0; color: var(--dispatch-caption); font-size: var(--font-size-12); font-weight: 600; }
.dispatch-legend span { display: inline-flex; align-items: center; gap: var(--space-7); }
.dispatch-legend i { width: 14px; height: 14px; border: 1px solid var(--dispatch-line); border-radius: 50%; background: var(--dispatch-surface); }
.dispatch-legend .legend-long { border-color: var(--dispatch-long-border); background: var(--dispatch-long-bg); }
.dispatch-legend .legend-running { border-color: var(--dispatch-running-border); background: var(--dispatch-running-bg); }
.dispatch-legend .legend-gap { border-style: dashed; border-color: var(--dispatch-guide); background: var(--dispatch-gap-bg); }
.dispatch-popover { position: fixed; z-index: 50; color: var(--dispatch-heading); }
.dispatch-popover.is-above { transform: translateY(-100%); }
.dispatch-popover::after { position: absolute; top: -6px; left: var(--arrow-left); width: 11px; height: 11px; border-top: 1px solid var(--dispatch-divider); border-left: 1px solid var(--dispatch-divider); background: var(--surface); content: ''; transform: translateX(-50%) rotate(45deg); }
.dispatch-popover.is-above::after { top: auto; bottom: -6px; border: 0; border-right: 1px solid var(--dispatch-divider); border-bottom: 1px solid var(--dispatch-divider); }
.popover-content { max-height: inherit; overflow: auto; padding: var(--space-16) var(--space-20); border: 1px solid var(--dispatch-divider); border-radius: var(--radius-sm); background: var(--surface); box-shadow: var(--shadow-dispatch); }
.dispatch-popover dl { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--space-10) var(--space-18); margin: 0; font-size: var(--font-size-12); }
.dispatch-popover dl div { display: grid; grid-template-columns: minmax(95px, auto) minmax(0, 1fr); gap: var(--space-8); }
.dispatch-popover dl .popover-wide { grid-column: 1 / -1; }
.dispatch-popover dt { color: var(--dispatch-secondary); }.dispatch-popover dd { margin: 0; color: var(--dispatch-heading); overflow-wrap: anywhere; }
.dispatch-scale { margin: var(--space-20) 0 0; color: var(--muted-strong); font-size: var(--font-size-12); }
.dispatch-scale summary { width: fit-content; cursor: pointer; font-weight: 650; }
.dispatch-scale p { margin: var(--space-10) 0; color: var(--muted); }
.axis-scroll { min-width: 0; overflow-x: auto; border: 1px solid var(--line); border-radius: var(--radius-sm); background: var(--surface-subtle); }
.dispatch-track { position: relative; height: 100px; margin: 0 var(--space-48) 0 var(--space-18); }
.dispatch-tick { position: absolute; top: 12px; bottom: 12px; border-left: 1px solid var(--dispatch-grid); }
.dispatch-tick span { position: absolute; top: 0; left: 5px; width: 90px; color: var(--muted-strong); font-size: var(--font-size-11); white-space: nowrap; }
.dispatch-marker { position: absolute; z-index: 1; top: 40px; height: 38px; overflow: visible; border: 0; padding: 0; background: transparent; text-align: left; }
.dispatch-marker span { display: block; width: var(--duration-width); height: 100%; border-radius: var(--radius-3); background: var(--dispatch-marker); }
.dispatch-marker.type-long_message span { background: var(--dispatch-slow); }.dispatch-marker.type-dispatch_gap span { background: var(--dispatch-gap); }.dispatch-marker.type-running span { background: var(--dispatch-running); }
.sample-line { position: absolute; z-index: 2; top: 30px; right: 0; bottom: 12px; width: 2px; background: var(--dispatch-sample); pointer-events: none; }
.queue-reference { display: flex; flex-wrap: wrap; gap: var(--space-8) var(--space-14); margin: var(--space-18) 0 0; color: var(--muted-strong); font-size: var(--font-size-12); line-height: var(--leading-1-5); overflow-wrap: anywhere; }
.queue-reference strong { color: var(--text-strong); }.queue-reference span:last-child { color: var(--muted); }
.dispatch-empty { margin: var(--space-18) 0; color: var(--muted-strong); font-size: var(--font-size-13); }
@media (max-width: 760px) { .dispatch-controls { align-items: flex-start; flex-wrap: wrap; }.dispatch-card { flex-basis: 104px; }.dispatch-popover dl { grid-template-columns: 1fr; }.dispatch-popover dl .popover-wide { grid-column: auto; } }
</style>
