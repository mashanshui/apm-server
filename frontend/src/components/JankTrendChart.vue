<script setup lang="ts">
import { observationStyle, singleIndex, useTrendResize } from '../utils/trendDisplay'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { JankTrendPoint } from '../types/jank'
import { buildAxisTooltip, buildCategoryXAxis, buildValueYAxis, buildBaseChartOption, readChartTheme } from '../utils/chartTheme'
import { formatDateTime } from '../utils/format'
import AppSelect from './AppSelect.vue'

echarts.use([LineChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

/** 卡顿趋势图入参：卡顿时间桶与粒度。 */
const props = defineProps<{ points: JankTrendPoint[]; interval: string }>()
/** ECharts 挂载容器引用。 */
const element = ref<HTMLDivElement | null>(null)
/** 当前图表实例。 */
let chart: echarts.ECharts | null = null

/** 可切换的卡顿趋势指标选项。 */
const modes = ['次数', '影响设备', '耗时'] as const
/** 卡顿趋势指标类型。 */
type JankTrendMode = (typeof modes)[number]
/** 当前指标。 */
const mode = ref<JankTrendMode>('次数')
/** 下钻时间桶。 */
const emit = defineEmits<{ drill: [point: JankTrendPoint] }>()
/** 统一键盘和图表下钻的有效桶。 */
const choices = computed(() => props.points.filter(point => mode.value !== '耗时'
  || Object.values(point.stats.exactMessageDuration).some(Number.isFinite)))
/** 逐个分位判断孤立点，同桶的有效读数合并展示。 */
const readings = computed(() => {
  if (mode.value !== '耗时') {
    if (choices.value.length !== 1) return []
    /** 唯一的计数桶，允许计数为零。 */
    const point = choices.value[0]
    return [formatDateTime(point.bucketStart) + ' 本地 · ' + (mode.value === '次数'
      ? point.stats.jankEvents + ' 次' : point.stats.affectedDevices + ' 台设备')]
  }
  /** 明确分位顺序，不依赖 JSON 键顺序。 */
  const fields = ['p50Ms', 'p90Ms', 'p99Ms'] as const
  /** 同一时间桶只输出一行。 */
  const indices = new Set(fields.map(key => singleIndex(props.points.map(point => point.stats.exactMessageDuration[key]))))
  return props.points.flatMap((point, index) => indices.has(index)
    ? [formatDateTime(point.bucketStart) + ' 本地 · P50 / P90 / P99（ms） '
      + fields.map(key => point.stats.exactMessageDuration[key] ?? '—').join(' / ')] : [])
})
/** 键盘下钻时间桶选项。 */
const choiceOptions = computed(() => [
  { value: '', label: '选择时间桶查看问题' },
  ...choices.value.map((point, index) => ({ value: String(index), label: formatDateTime(point.bucketStart) })),
])
/** 切换当前趋势指标并记录日志。 */
function selectMode(next: JankTrendMode): void {
  if (mode.value === next) return
  mode.value = next
  console.debug('[JankTrendChart] 切换卡顿趋势指标', { mode: next, interval: props.interval })
}
/** 键盘明确选择后才下钻。 */
function drill(value: string | number): void {
  /** 规范化后的选项索引字符串。 */
  const raw = String(value)
  /** 仅选择列表内的有效桶。 */
  const point = choices.value[Number(raw)]
  if (raw && point) {
    console.debug('[JankTrendChart] 通过下拉选择下钻时间桶', { bucketStart: point.bucketStart, mode: mode.value })
    emit('drill', point)
  }
}
/** 各序列独立放大孤立点。 */
function style(values: (number | null)[]) {
  return { ...observationStyle(values), cursor: 'pointer' }
}
/** 切换趋势保留缺失值。 */
function render(): void {
  if (!chart) return
  /** 本轮绘制复用的主题快照。 */
  const theme = readChartTheme()
  /** 格式化后的时间桶标签。 */
  const labels = props.points.map((point) => formatDateTime(point.bucketStart))
  /** 卡顿事件序列。 */
  const events = props.points.map((point) => point.stats.jankEvents)
  /** 受影响设备序列。 */
  const devices = props.points.map((point) => point.stats.affectedDevices)
  chart.setOption(
    buildBaseChartOption({
      color: theme.jankPalette,
      animationDuration: 340,
      grid: { top: 42, right: 62, bottom: 34, left: 62 },
      legend: {
        top: 4,
        right: 16,
        itemWidth: 12,
        itemHeight: 8,
        textStyle: { color: theme.legend, fontSize: theme.legendSize },
      },
      tooltip: buildAxisTooltip(theme),
      xAxis: buildCategoryXAxis(theme, labels),
      yAxis: buildValueYAxis(theme, { minInterval: 1 }),
      series:
        mode.value === '耗时'
          ? (['p50Ms', 'p90Ms', 'p99Ms'] as const).map((key) => ({
              type: 'line',
              name: key.slice(0, 3).toUpperCase() + ' (ms)',
              ...style(props.points.map(p => p.stats.exactMessageDuration[key])),
              data: props.points.map((p) => p.stats.exactMessageDuration[key]),
            }))
          : [
              {
                type: 'line',
                name: mode.value,
                ...style(mode.value === '次数' ? events : devices),
                data: mode.value === '次数' ? events : devices,
                areaStyle: { opacity: 0.08 },
              },
            ],
    }),
    true,
  )
  console.debug('[JankTrendChart] 卡顿趋势图已渲染', { points: labels.length, interval: props.interval })
}

/** 视口变化时同步调整图表尺寸。 */
function resize(): void {
  chart?.resize()
}

useTrendResize(element, resize)

onMounted(async () => {
  await nextTick()
  if (element.value) {
    chart = echarts.init(element.value)
    chart.on('click', (event) => {
      if (props.points[event.dataIndex]) emit('drill', props.points[event.dataIndex])
    })
    render()
  }
})
watch(() => [props.points, props.interval, mode.value], render, { deep: true })
onBeforeUnmount(() => {
  chart?.dispose()
  chart = null
})
</script>

<template>
  <div class="trend-toolbar">
    <p class="subtitle trend-zone">按 UTC 分桶，横轴与提示框显示本地时间</p>
    <div class="jank-trend-controls">
      <div class="segmented-control" role="group" aria-label="卡顿趋势指标">
        <button
          v-for="item in modes"
          :key="item"
          type="button"
          :class="{ active: mode === item }"
          :aria-pressed="mode === item ? 'true' : 'false'"
          @click="selectMode(item)"
        >
          {{ item }}
        </button>
      </div>
      <div v-if="choices.length" class="jank-drill-select">
        <AppSelect model-value="" :options="choiceOptions" aria-label="下钻卡顿时间桶" size="md" @change="drill" />
      </div>
    </div>
  </div>
  <p v-if="!choices.length" class="empty-state">当前范围没有有效观测</p>
  <p v-for="line in readings" :key="line" class="trend-reading">{{ line }}</p>
  <div v-show="choices.length" class="chart-wrap">
    <div ref="element" class="chart" role="img" aria-label="卡顿事件与受影响设备趋势图" />
  </div>
</template>

<style scoped>
.trend-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-10) var(--space-14);
  padding: 0 var(--space-20) var(--space-8);
}

.trend-toolbar .trend-zone {
  margin: 0;
  padding: 0;
}

.jank-trend-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-10);
}

.jank-trend-controls .segmented-control {
  height: var(--control-md);
  align-items: center;
}

.jank-trend-controls .segmented-control button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  min-height: 0;
  white-space: nowrap;
}

.jank-drill-select {
  display: inline-flex;
  min-width: 196px;
}
</style>
